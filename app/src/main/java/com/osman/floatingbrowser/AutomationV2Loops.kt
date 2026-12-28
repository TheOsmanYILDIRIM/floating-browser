package com.osman.floatingbrowser

internal enum class V2LoopStatus { RUNNING, DONE, STOPPED, ERROR }
internal data class V2Loop(val address:V2Address,val seconds:Int,val startedAt:Long,val dueAt:Long,
    val count:Int=0,val status:V2LoopStatus=V2LoopStatus.RUNNING,val pendingId:String="",
    val pendingCounted:Boolean=false,val issue:String="") {
    init { require(seconds in 10..3600&&startedAt>=0&&dueAt>=0&&count in 0..30) }
}

/** No browser calls, no task mutations. All wake effects are ordinary outbox intents. */
internal object V2Loops {
    const val MAX_TURNS=30
    const val MAX_DURATION=7_200_000L
    val operations=setOf(V2Op.LOOP_SET,V2Op.LOOP_DONE,V2Op.LOOP_STOP,V2Op.STOP_AGENT_LOOP)
    private fun activeTask(s:V2Snapshot,a:V2Address)=s.current(a)&&
        s.slot(a.group,a.slot)?.let{it.closeRequestedAt==null&&it.state in setOf(V2TaskState.WORKING,V2TaskState.WAITING)}==true
    private fun stop(s:V2Snapshot,l:V2Loop,status:V2LoopStatus,reason:String):V2Snapshot{
        // A send already attempted must be reconciled by Sender, never erased here.
        val messages=s.messages.map{m->if(m.id==l.pendingId&&m.state==V2Delivery.QUEUED)
            m.copy(state=V2Delivery.CANCELLED,issue=reason)else m}
        return s.withLoop(l.copy(status=status,issue=reason)).copy(messages=messages)
    }
    fun reduce(s:V2Snapshot,source:V2Address,c:V2Command,now:Long):Pair<V2Snapshot,V2CommandReceipt>{
        fun reject(reason:String)=s to V2CommandReceipt(c.line,false,reason)
        fun accept(next:V2Snapshot)=next to V2CommandReceipt(c.line,true,"ok")
        if(!s.maySend()||!s.current(source)||c.op !in operations)return reject("inactive loop source")
        val target=c.target?:return reject("missing loop target")
        if(c.op==V2Op.STOP_AGENT_LOOP){
            if(source.slot!=0||target !in 1..3)return reject("invalid loop target")
        }else if(target!=source.slot)return reject("only own loop")
        val old=s.loops.firstOrNull{it.address.group==source.group&&it.address.slot==target}
        if(c.op!=V2Op.LOOP_SET){
            if(old==null||old.status!=V2LoopStatus.RUNNING)return accept(s)
            val status=if(c.op==V2Op.LOOP_DONE)V2LoopStatus.DONE else V2LoopStatus.STOPPED
            return accept(stop(s,old,status,"explicit loop control"))
        }
        if(c.seconds !in 10..3600||!activeTask(s,source))return reject("invalid interval or inactive slot")
        if(old!=null&&old.address==source){
            if(old.count>=MAX_TURNS||now-old.startedAt>=MAX_DURATION)return reject("loop budget exhausted; user action required")
            if(old.status==V2LoopStatus.RUNNING){
                // Only an explicit LOOP command changes its interval. The active
                // wake's own completed reply will set the next dueAt separately.
                return accept(s.withLoop(old.copy(seconds=c.seconds,
                    dueAt=if(old.pendingId.isEmpty())now+c.seconds*1000L else old.dueAt)))
            }
            val pending=s.messages.firstOrNull{it.id==old.pendingId}
            if(pending?.blocksLane()==true)return reject("previous loop send unresolved")
            // Restart within the same epoch retains the original budget.
            return accept(s.withLoop(old.copy(seconds=c.seconds,status=V2LoopStatus.RUNNING,
                dueAt=now+c.seconds*1000L,pendingId="",pendingCounted=false,issue="")))
        }
        return accept(s.withLoop(V2Loop(source,c.seconds,now,now+c.seconds*1000L)))
    }

    /** Called periodically, including after restore. No catch-up bursts. */
    fun tick(s:V2Snapshot,now:Long):V2Snapshot {
        var next=s
        for(l in s.loops){
            if(l.status!=V2LoopStatus.RUNNING)continue
            val v=next.slot(l.address.group,l.address.slot)
            if(!next.current(l.address)||v?.closeRequestedAt!=null){
                next=stop(next,l,V2LoopStatus.STOPPED,"tab closed or replaced");continue
            }
            if(now-l.startedAt>=MAX_DURATION){
                next=stop(next,l,V2LoopStatus.DONE,"loop time limit");continue
            }
            if(l.pendingId.isNotEmpty()){
                val m=next.messages.firstOrNull{it.id==l.pendingId}
                when(m?.state){
                    V2Delivery.CONFIRMED->{
                        if(!l.pendingCounted)next=next.withLoop(l.copy(count=(l.count+1).coerceAtMost(MAX_TURNS),pendingCounted=true))
                        // Wait for the assistant reply to this exact user turn.
                    }
                    V2Delivery.CANCELLED->next=next.withLoop(l.copy(pendingId="",pendingCounted=false,dueAt=now+l.seconds*1000L))
                    V2Delivery.FAILED->{
                        next=stop(next,l,V2LoopStatus.ERROR,m.issue.ifBlank{"loop delivery failed"})
                        // A definite failure is local to Loop. Unknown clicks
                        // still block that shared lane until explicit resolution.
                        if(m.uncertainUntil==0L&&m.decisionRequired)next=next.replace(m.copy(decisionRequired=false))
                    }
                    null->next=stop(next,l,V2LoopStatus.ERROR,"missing loop outbox record")
                    else->Unit
                }
                continue
            }
            if(l.count>=MAX_TURNS){next=stop(next,l,V2LoopStatus.DONE,"loop turn limit");continue}
            if(!next.maySend()||now<l.dueAt||!activeTask(next,l.address))continue
            if(next.messages.count{it.target.sameLane(l.address)&&it.blocksLane()}>=128)continue
            val seq=next.nextSequence
            val id="loop:$seq"
            val wake=V2Message(id,seq,l.address,null,V2Kind.LOOP,
                "Otomatik takip zamanı geldi. Mevcut işi kontrol et; tamamlandıysa yeni iş başlatma.",nextAt=now)
            next=next.withLoop(l.copy(pendingId=id,pendingCounted=false,issue=""))
                .copy(nextSequence=seq+1,messages=next.messages+wake)
        }
        return next
    }

    /** Only the completed reply to the confirmed wake starts its next interval.
     * A normal agent report, or regeneration, cannot advance a loop. */
    fun onReply(s:V2Snapshot,turn:V2AssistantTurn,now:Long):V2Snapshot{
        if(!turn.completed||turn.userTurnId.isBlank())return s
        val l=s.loops.firstOrNull{it.address==turn.key.source&&it.status==V2LoopStatus.RUNNING}?:return s
        val m=s.messages.firstOrNull{it.id==l.pendingId&&it.state==V2Delivery.CONFIRMED}?:return s
        if(m.evidence!=turn.userTurnId)return s
        val count=(l.count+if(l.pendingCounted)0 else 1).coerceAtMost(MAX_TURNS)
        val next=l.copy(count=count,pendingId="",pendingCounted=false,dueAt=now+l.seconds*1000L)
        return if(count>=MAX_TURNS||now-l.startedAt>=MAX_DURATION)
            s.withLoop(next.copy(status=V2LoopStatus.DONE,issue="loop budget reached"))
        else s.withLoop(next)
    }
}

/** Dispatcher composes pure reducers. No engine invokes the other engine. */
internal class V2RuntimeCore(private val store:V2Store,private val clock:()->Long,
    private val readReducer:((V2Snapshot,V2Address,V2Command,Long)->Pair<V2Snapshot,V2CommandReceipt>)?=null) {
    fun onReply(turn:V2AssistantTurn):List<V2CommandReceipt>{
        val now=clock()
        return store.process(turn,{s,source,c->
            when(c.op){
                in V2Agents.operations->V2Agents.reduce(s,source,c,now)
                in V2Loops.operations->V2Loops.reduce(s,source,c,now)
                else->readReducer?.invoke(s,source,c,now)?: (s to V2CommandReceipt(c.line,false,"read adapter not connected"))
            }
        },{s,t->V2Loops.onReply(s,t,now)})
    }
    fun tickAgents(){val now=clock();store.edit{s->V2Agents.reconcileAssignments(s,now) to Unit}}
    fun tickLoops(){val now=clock();store.edit{s->V2Loops.tick(s,now) to Unit}}
}
