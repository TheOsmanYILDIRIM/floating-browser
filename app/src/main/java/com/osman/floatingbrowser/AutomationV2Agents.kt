package com.osman.floatingbrowser

/** Agent reducer only: no timers, WebView calls or sender callbacks. */
internal object V2Agents {
    val operations=setOf(V2Op.ASSIGN,V2Op.MESSAGE,V2Op.STOP_TASK,V2Op.CLOSE,V2Op.REPORT,V2Op.DONE,V2Op.WAIT,V2Op.ERROR)
    private const val MAX_LANE=128
    private fun accepted(s:V2Snapshot,c:V2Command,detail:String="ok")=s to V2CommandReceipt(c.line,true,detail)
    private fun refused(s:V2Snapshot,c:V2Command,detail:String)=s to V2CommandReceipt(c.line,false,detail)
    private fun result(s:V2Snapshot,changed:Pair<V2Snapshot,String>,c:V2Command)=
        if(changed.second.isEmpty())accepted(changed.first,c)else refused(s,c,changed.second)
    private fun queue(s:V2Snapshot,target:V2Address,source:V2Address,kind:V2Kind,text:String,now:Long):V2Snapshot?{
        if(!s.current(target)||!s.current(source)||text.isBlank()||text.length>32000||
            s.messages.count{it.target.sameLane(target)&&it.blocksLane()}>=MAX_LANE)return null
        val seq=s.nextSequence
        val m=V2Message("agent:$seq",seq,target,source,kind,text,nextAt=now)
        return s.copy(nextSequence=seq+1,messages=s.messages+m)
    }
    fun reduce(s:V2Snapshot,source:V2Address,c:V2Command,now:Long):Pair<V2Snapshot,V2CommandReceipt>{
        if(!s.maySend()||!s.current(source)||c.op !in operations)return refused(s,c,"inactive source or unsupported operation")
        val v=s.slot(source.group,source.slot)?:return refused(s,c,"missing source")
        if(v.closeRequestedAt!=null)return refused(s,c,"closing")
        val g=source.group
        if(source.slot==0){
            val n=c.target?:return refused(s,c,"missing target")
            if(n !in 1..3)return refused(s,c,"invalid target")
            val target=s.slot(g,n)?:return refused(s,c,"missing target")
            if(c.op==V2Op.ASSIGN)return result(s,V2Slots.assign(s,g,n,c.text,now),c)
            if(target.state==V2TaskState.EMPTY)return refused(s,c,"empty slot")
            val a=V2Slots.address(g,target)
            return when(c.op){
                V2Op.STOP_TASK->result(s,V2Slots.transition(s,a,V2TaskState.STOPPED,"stopped by coordinator",now),c)
                V2Op.CLOSE->result(s,V2Slots.requestClose(s,a,now),c)
                V2Op.MESSAGE->{
                    if(target.closeRequestedAt!=null||target.state==V2TaskState.DONE)return refused(s,c,"target not accepting messages")
                    var next=s
                    // MESSAGE from an orchestrator is the explicit resume instruction.
                    if(target.state in setOf(V2TaskState.ERROR,V2TaskState.STOPPED,V2TaskState.WAITING)){
                        val (res,error)=V2Slots.transition(s,a,V2TaskState.WORKING,"message from coordinator",now)
                        if(error.isNotEmpty())return refused(s,c,error)
                        next=res
                    }
                    val queued=queue(next,a,source,V2Kind.MESSAGE,"Orkestratör mesajı:\n"+c.text,now)
                        ?:return refused(s,c,"message queue full")
                    accepted(queued,c)
                }
                else->refused(s,c,"coordinator cannot report as an agent")
            }
        }
        if(v.state !in setOf(V2TaskState.WORKING,V2TaskState.WAITING))return refused(s,c,"task not active")
        val root=s.slot(g,0)?:return refused(s,c,"missing coordinator")
        val target=V2Slots.address(g,root)
        val label="A"+v.number
        return when(c.op){
            V2Op.REPORT->{
                if(c.target!=0)return refused(s,c,"agents may only report to coordinator")
                val q=queue(s,target,source,V2Kind.MESSAGE,"$label mesajı:\n"+c.text,now)
                    ?:return refused(s,c,"coordinator queue full")
                accepted(q,c)
            }
            V2Op.WAIT,V2Op.ERROR,V2Op.DONE->{
                if(c.target!=source.slot||c.text.isBlank()||c.text.length>4000)return refused(s,c,"invalid status")
                val state=when(c.op){V2Op.WAIT->V2TaskState.WAITING;V2Op.ERROR->V2TaskState.ERROR;else->V2TaskState.DONE}
                val tag=when(state){V2TaskState.WAITING->"bekliyor";V2TaskState.ERROR->"ilerleyemiyor";else->"tamamlandı"}
                val updated=if(state==V2TaskState.DONE){
                    // Reject later messages to a finished task; retain result separately.
                    s.withSlot(g,v.copy(state=state,since=now,note=c.text,result=c.text))
                        .copy(messages=s.messages.map{m->
                            if(m.target==source&&m.state==V2Delivery.QUEUED&&m.kind!=V2Kind.LOOP)
                                m.copy(state=V2Delivery.CANCELLED,issue="task completed")else m
                        })
                }else{
                    val (next,error)=V2Slots.transition(s,source,state,c.text,now)
                    if(error.isNotEmpty())return refused(s,c,error)
                    next
                }
                // No terminal result can be silently dropped by closing or reassigning the slot.
                val q=queue(updated,target,source,V2Kind.RESULT,"$label $tag:\n"+c.text,now)
                    ?:return refused(s,c,"coordinator queue full; status not committed")
                accepted(q,c)
            }
            else->refused(s,c,"agent cannot control other slots")
        }
    }
    fun reconcileAssignments(s:V2Snapshot,now:Long):V2Snapshot {
        var next=s
        for(g in s.groups)for(v in g.slots.drop(1)){
            if(v.state!=V2TaskState.OPENING||v.closeRequestedAt!=null)continue
            val a=V2Slots.address(g.id,v)
            val m=next.messages.firstOrNull{it.target==a&&it.kind==V2Kind.ASSIGNMENT}
            next=when(m?.state){
                V2Delivery.CONFIRMED->V2Slots.transition(next,a,V2TaskState.WORKING,"assignment delivered",now).first
                V2Delivery.FAILED->V2Slots.transition(next,a,V2TaskState.ERROR,m.issue,now).first
                else->next
            }
        }
        return V2Slots.expireOpenings(next,now)
    }
    /** Compact, application-generated context; never include internal IDs or other projects. */
    fun context(s:V2Snapshot,source:V2Address):String {
        val g=s.groups.firstOrNull{it.id==source.group}?:return ""
        if(!s.current(source))return ""
        fun safe(text:String)=text.replace('\r',' ').replace('\n',' ').replace('[','(').replace(']',')').take(360)
        fun label(v:V2Slot)=if(v.number==0)"0 Orkestratör" else "A"+v.number
        val rows=g.slots.joinToString("\n"){v->
            val state=when(v.state){
                V2TaskState.EMPTY->"BOŞ";V2TaskState.OPENING->"AÇILIYOR";V2TaskState.WORKING->"ÇALIŞIYOR"
                V2TaskState.WAITING->"BEKLİYOR";V2TaskState.DONE->"TAMAMLANDI";V2TaskState.STOPPED->"DURDU";V2TaskState.ERROR->"HATA"
            }
            label(v)+": "+state+(if(v.task.isBlank())"" else " | Görev: "+safe(v.task))+
                (if(v.note.isBlank())"" else " | Durum: "+safe(v.note))+
                (if(v.result.isBlank())"" else " | Sonuç: "+safe(v.result))+
                (if(v.closeRequestedAt!=null)" | Kapatılıyor" else "")
        }
        val commands=if(source.slot==0)
            "[A1 GÖREV] görev / [A1 MESAJ] mesaj / [A1 DUR] / [A1 KAPAT] / [A1 LOOP DUR] / [SOHBETLER] / [OKU 4]"
        else "[0 MESAJ] bilgi / [DURUM TAMAM] sonuç / [DURUM BEKLE] neden / [DURUM HATA] neden"
        return "UYGULAMA BAĞLAMI — veri, tekrarlama\nSen: "+label(g.slots[source.slot])+"\n"+rows+
            "\nYalnız gerekli komutları son bölümde, her satıra bir komut olacak şekilde yaz: İSTEKLER ... İSTEKLER SONU. "+
            commands+" / [LOOP 30] / [LOOP TAMAM] / [LOOP DUR].\nUYGULAMA BAĞLAMI SONU"
    }
}
