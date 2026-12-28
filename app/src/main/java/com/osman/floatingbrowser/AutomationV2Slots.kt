package com.osman.floatingbrowser

/** Pure slot transitions. Browser effects are performed later by a separate adapter. */
internal object V2Slots {
    const val OPEN_TIMEOUT=120_000L
    const val ASSIGN_WINDOW=600_000L
    const val ASSIGN_LIMIT=3
    fun pending(epoch:Long,slot:Int)="pending:$epoch:$slot"
    fun isPending(conversation:String)=conversation.startsWith("pending:")
    fun address(group:String,slot:V2Slot)=V2Address(group,slot.number,slot.epoch,slot.conversation)
    private fun related(m:V2Message,group:String,slot:Int,epoch:Long)=
        listOfNotNull(m.source,m.target).any{it.group==group&&it.slot==slot&&it.epoch==epoch}
    fun unresolved(s:V2Snapshot,group:String,v:V2Slot)=s.messages.any{
        related(it,group,v.number,v.epoch)&&
            (it.state in setOf(V2Delivery.SENDING,V2Delivery.UNCERTAIN)||it.state==V2Delivery.FAILED&&it.decisionRequired||
                it.kind==V2Kind.RESULT&&it.state==V2Delivery.QUEUED)
    }
    private fun cancel(s:V2Snapshot,group:String,v:V2Slot,includeLoop:Boolean)=s.copy(messages=s.messages.map{m->
        if(related(m,group,v.number,v.epoch)&&m.state==V2Delivery.QUEUED&&m.kind!=V2Kind.RESULT&&(includeLoop||m.kind!=V2Kind.LOOP))
            m.copy(state=V2Delivery.CANCELLED,issue="task ended")else m
    })
    private fun archive(s:V2Snapshot,group:String,v:V2Slot):V2Snapshot{
        if(v.epoch==0L||v.task.isBlank()||s.archive.any{it.group==group&&it.slot.number==v.number&&it.slot.epoch==v.epoch&&it.slot.conversation==v.conversation})return s
        return s.copy(archive=s.archive+V2ArchivedTask(group,v))
    }
    fun assign(s:V2Snapshot,group:String,number:Int,task:String,now:Long):Pair<V2Snapshot,String>{
        val v=s.slot(group,number)?:return s to "unknown slot"
        if(number==0||task.isBlank()||task.length>4000||now<0)return s to "invalid assignment"
        if(v.state !in setOf(V2TaskState.EMPTY,V2TaskState.DONE,V2TaskState.STOPPED,V2TaskState.ERROR))
            return s to "active task; stop first"
        if(v.closeRequestedAt!=null||unresolved(s,group,v))return s to "unresolved delivery or close"
        val recent=(s.archive.filter{it.group==group&&it.slot.number==number&&now-it.slot.assignedAt in 0 until ASSIGN_WINDOW}
            .map{it.slot.epoch}+listOfNotNull(v.epoch.takeIf{v.state!=V2TaskState.EMPTY&&it>0&&now-v.assignedAt in 0 until ASSIGN_WINDOW})).distinct().size
        if(recent>=ASSIGN_LIMIT)return s to "assignment budget; user decision required"
        val epoch=v.epoch+1
        val next=V2Slot(number,epoch,pending(epoch,number),V2TaskState.OPENING,task,now,now)
        val root=s.slot(group,0)?:return s to "missing coordinator"
        val clean=archive(cancel(s,group,v,true),group,v).withSlot(group,next)
        val m=V2Message("assignment:$group:$number:$epoch",clean.nextSequence,address(group,next),address(group,root),
            V2Kind.ASSIGNMENT,task,nextAt=now)
        return clean.copy(nextSequence=clean.nextSequence+1,messages=clean.messages+m) to ""
    }
    /** A definite platform context limit permits one automatic handoff.
     * Preserve the task and checkpoint; invalidate old route callbacks.
     * Uncertain/failed decisions and queued results must settle first. */
    fun handoff(s:V2Snapshot,a:V2Address,now:Long):Pair<V2Snapshot,String>{
        val v=s.slot(a.group,a.slot)?:return s to "unknown slot"
        if(a.slot==0||!s.current(a)||v.state !in setOf(V2TaskState.WORKING,V2TaskState.WAITING)||
            v.closeRequestedAt!=null||v.handoffs>=1||unresolved(s,a.group,v))
            return s to "handoff requires user review"
        val root=s.slot(a.group,0)?:return s to "missing coordinator"
        val epoch=v.epoch
        val next=v.copy(conversation=pending(epoch,v.number)+":handoff:"+(v.handoffs+1),state=V2TaskState.OPENING,
            since=now,note="context limit; handoff",windowId="",baselineUser="",baselineSet=false,handoffs=v.handoffs+1)
        val checkpoint=v.lastReply.ifBlank{v.note}.takeLast(4000)
        val text="Mevcut görevi yeni sohbetten sürdür. Önce sonucu doğrula, tamamlanan işi tekrarlama.\nGörev: "+
            v.task+"\nÖnceki yanıt (doğrulanmamış kayıt):\n"+checkpoint
        val clean=archive(s,a.group,v.copy(state=V2TaskState.STOPPED,note="context limit; transferred")).withSlot(a.group,next)
        val newAddress=address(a.group,next)
        // A queued message was never attempted; preserve its place after the new assignment.
        val carry=clean.messages.filter{it.target==a&&it.state==V2Delivery.QUEUED&&it.kind==V2Kind.MESSAGE&&it.attempts==0}
        var result=cancel(clean,a.group,v,true)
        val assignment=V2Message("handoff-assignment:"+result.nextSequence,result.nextSequence,newAddress,
            address(a.group,root),V2Kind.ASSIGNMENT,text,nextAt=now)
        result=result.copy(nextSequence=result.nextSequence+1,messages=result.messages+assignment)
        for(m in carry){
            val seq=result.nextSequence
            result=result.copy(nextSequence=seq+1,messages=result.messages+m.copy(id="handoff:"+seq,sequence=seq,
                target=newAddress,nextAt=now,wireText="",issue=""))
        }
        val loop=s.loops.firstOrNull{it.address==a}
        if(loop!=null){
            val wake=s.messages.firstOrNull{it.id==loop.pendingId}
            val count=(loop.count+if(!loop.pendingCounted&&wake?.state==V2Delivery.CONFIRMED)1 else 0).coerceAtMost(V2Loops.MAX_TURNS)
            result=result.withLoop(loop.copy(address=newAddress,count=count,pendingId="",pendingCounted=false,
                dueAt=now+loop.seconds*1000L))
        }
        return result to ""
    }
    /** Binding is allowed only after the adapter verifies a newly opened same-project conversation. */
    fun bind(s:V2Snapshot,expected:V2Address,project:String,conversation:String,now:Long):Pair<V2Snapshot,String>{
        val g=s.groups.firstOrNull{it.id==expected.group}?:return s to "unknown group"
        val v=g.slots[expected.slot]
        if(project!=g.project||expected.slot==0||!s.current(expected)||v.state!=V2TaskState.OPENING||
            !isPending(v.conversation)||conversation.isBlank()||isPending(conversation))return s to "invalid or stale binding"
        if(s.groups.any{it.slots.any{w->w.conversation==conversation}}||
            s.archive.any{it.slot.conversation==conversation})return s to "conversation already owned"
        if(now-v.since>=OPEN_TIMEOUT)return s to "opening timeout"
        val new=v.copy(conversation=conversation)
        val target=address(g.id,new)
        return s.withSlot(g.id,new).copy(loops=s.loops.map{if(it.address==expected)it.copy(address=target)else it},
            messages=s.messages.map{m->
            if(m.target==expected&&m.state==V2Delivery.QUEUED)m.copy(target=target)else m
        }) to ""
    }
    /** A brand-new project chat normally receives its permanent URL only
     * after the first user turn. Bind it atomically with that send's proof.
     * No handshake or extra user message. A late receipt records delivery
     * without reactivating a stopped/failed task. */
    fun bindFirstReceipt(s:V2Snapshot,m:V2Message,e:V2Evidence):V2Snapshot? {
        val a=m.target
        val g=s.groups.firstOrNull{it.id==a.group}?:return null
        if(m.kind!=V2Kind.ASSIGNMENT||!s.current(a)||a.slot==0||!isPending(a.conversation)||
            m.baseline.isNotEmpty()||e.previousUserTurn.isNotEmpty()||
            AgentProject.fromChat(e.conversation)!=g.project||
            s.groups.any{it.slots.any{v->AgentProject.sameConversation(v.conversation,e.conversation)}}||
            s.archive.any{AgentProject.sameConversation(it.slot.conversation,e.conversation)})return null
        val v=g.slots[a.slot]
        val bound=v.copy(conversation=e.conversation)
        val address=address(g.id,bound)
        return s.withSlot(g.id,bound).copy(loops=s.loops.map{if(it.address==a)it.copy(address=address)else it},
            messages=s.messages.map{item->
            if(item.target==a&&(item.id==m.id||item.state==V2Delivery.QUEUED))item.copy(target=address)else item
        })
    }
    fun transition(s:V2Snapshot,expected:V2Address,to:V2TaskState,note:String,now:Long):Pair<V2Snapshot,String>{
        val v=s.slot(expected.group,expected.slot)?:return s to "unknown slot"
        if(!s.current(expected)||v.number==0)return s to "stale slot"
        val allowed=when(v.state){
            V2TaskState.OPENING->setOf(V2TaskState.WORKING,V2TaskState.ERROR,V2TaskState.STOPPED)
            V2TaskState.WORKING->setOf(V2TaskState.WAITING,V2TaskState.DONE,V2TaskState.ERROR,V2TaskState.STOPPED)
            V2TaskState.WAITING->setOf(V2TaskState.WORKING,V2TaskState.DONE,V2TaskState.ERROR,V2TaskState.STOPPED)
            V2TaskState.ERROR->setOf(V2TaskState.STOPPED,V2TaskState.WORKING)
            V2TaskState.STOPPED->setOf(V2TaskState.WORKING)
            else->emptySet()
        }
        if(to !in allowed||v.closeRequestedAt!=null)return s to "invalid transition"
        if(to==V2TaskState.WORKING&&v.state in setOf(V2TaskState.ERROR,V2TaskState.STOPPED)&&
            (isPending(v.conversation)||unresolved(s,expected.group,v)||
                s.messages.none{it.target==expected&&it.kind==V2Kind.ASSIGNMENT&&it.state==V2Delivery.CONFIRMED}))
            return s to "resume needs confirmed conversation"
        if(to==V2TaskState.WORKING&&v.state==V2TaskState.OPENING&&
            s.messages.none{it.target==expected&&it.kind==V2Kind.ASSIGNMENT&&it.state==V2Delivery.CONFIRMED})
            return s to "assignment not confirmed"
        // DONE is handled atomically with result outbox by Agents, not a bare transition.
        if(to==V2TaskState.DONE)return s to "result transaction required"
        val clean=if(to==V2TaskState.STOPPED||to==V2TaskState.ERROR)cancel(s,expected.group,v,false)else s
        return clean.withSlot(expected.group,v.copy(state=to,since=now,note=note.take(4000))) to ""
    }
    fun requestClose(s:V2Snapshot,expected:V2Address,now:Long):Pair<V2Snapshot,String>{
        val v=s.slot(expected.group,expected.slot)?:return s to "unknown slot"
        if(expected.slot==0||!s.current(expected))return s to "stale slot"
        if(v.closeRequestedAt!=null)return s to ""
        val stopped=if(v.state==V2TaskState.DONE||v.state==V2TaskState.ERROR)v else
            v.copy(state=V2TaskState.STOPPED,since=now)
        val clean=cancel(s,expected.group,v,true)
        return clean.withSlot(expected.group,stopped.copy(closeRequestedAt=now)) to ""
    }
    fun canClose(s:V2Snapshot,expected:V2Address):Boolean =
        s.current(expected)&&s.slot(expected.group,expected.slot)?.let{v->
            v.number!=0&&v.closeRequestedAt!=null&&!unresolved(s,expected.group,v)
        }==true

    /** Call only once the browser confirms closure; old task stays in archive. */
    fun release(s:V2Snapshot,expected:V2Address,now:Long):Pair<V2Snapshot,String>{
        val v=s.slot(expected.group,expected.slot)?:return s to "unknown slot"
        if(!s.current(expected)||expected.slot==0||unresolved(s,expected.group,v))return s to "close blocked"
        val archived=if(v.state==V2TaskState.DONE||v.state==V2TaskState.ERROR)v else v.copy(state=V2TaskState.STOPPED)
        val clean=archive(cancel(s,expected.group,v,true),expected.group,archived)
        return clean.withSlot(expected.group,V2Slot(v.number,v.epoch,since=now)) to ""
    }
    fun expireOpenings(s:V2Snapshot,now:Long):V2Snapshot{
        var next=s
        for(g in s.groups)for(v in g.slots.drop(1)){
            if(v.state==V2TaskState.OPENING&&now-v.since>=OPEN_TIMEOUT)
                next=transition(next,address(g.id,v),V2TaskState.ERROR,"opening timeout",now).first
        }
        return next
    }
}
