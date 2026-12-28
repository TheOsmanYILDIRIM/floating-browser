package com.osman.floatingbrowser

import java.util.UUID

/** UI-thread lifecycle driver. No legacy task or loop state is modified. */
internal class V2AndroidRuntime(
    private val store:V2Store,
    private val clock:()->Long,
    private val surface:(String)->V2WebSurface?,
    private val open:(String,String,String,Int)->Boolean,
    private val close:(String,String)->Boolean,
    private val notice:(String)->Unit,
    private val render:(V2Snapshot,V2Message)->String,
    private val catalog:()->List<V2LiveReadTab> = {emptyList()}
) {
    private var readCatalog:List<V2LiveReadTab> = emptyList()
    private val core=V2RuntimeCore(store,clock){s,a,c,now->V2Reads.reduce(s,a,c,now,readCatalog)}
    private val reading=mutableMapOf<String,Long>()
    private val sender=V2Sender(store,V2WebPort(store,surface,clock),clock,render=render)
    private val reported=mutableSetOf<String>()
    private val observations=mutableMapOf<String,String>()
    fun observationStatus(id:String)=observations[id].orEmpty()
    fun snapshot()=store.read()
    fun recover(){
        sender.recoverAfterRestart()
        if(snapshot().owner==V2Owner.V2)store.halt()
    }
    fun address(id:String):V2Address? {
        val s=snapshot()
        if(s.owner!=V2Owner.V2)return null
        for(g in s.groups)for(v in g.slots){
            if(v.windowId==id&&v.state!=V2TaskState.EMPTY)return V2Slots.address(g.id,v)
        }
        return null
    }
    fun enable(id:String,url:String,observation:V2ObservedPage):Boolean{
        val project=AgentProject.fromChat(url)?:return false
        if(observation.url!=url||observation.state!=V2PageState.READY||
            observation.hasUser&&observation.lastUserTurn.isEmpty()||
            clock()-observation.observedAt !in 0..V2WebPort.MAX_OBSERVATION_AGE)return false
        return store.edit{s->
            val existing=s.groups.firstOrNull{it.slots[0].windowId==id||
                AgentProject.sameConversation(it.slots[0].conversation,url)&&surface(it.slots[0].windowId)==null}
            if(existing!=null&&!AgentProject.sameConversation(existing.slots[0].conversation,url))
                return@edit s to false
            if(s.groups.any{it.slots.drop(1).any{v->v.windowId==id}})return@edit s to false
            if(existing==null&&s.groups.any{g->g.slots.any{AgentProject.sameConversation(it.conversation,url)}})
                return@edit s to false
            val g=existing?:V2Group.create(id,project,url,clock())
            val v=g.slots[0].copy(windowId=id,baselineSet=true,baselineUser=observation.lastUserTurn)
            val next=if(existing==null)s.copy(groups=s.groups+g)else s
            next.withSlot(g.id,v).copy(owner=V2Owner.V2,enabled=true,halted=false) to true
        }
    }
    fun halt(){store.halt()}
    fun occupiedForMigration(id:String):Boolean{
        val a=address(id)?:return false;val s=snapshot()
        return s.maySend()||s.messages.any{m->m.target.sameLane(a)&&(m.state in setOf(V2Delivery.SENDING,V2Delivery.UNCERTAIN)||m.state==V2Delivery.FAILED&&m.decisionRequired)}
    }
    fun retry(id:String)=sender.retry(id)
    fun skip(id:String)=sender.skip(id)
    fun suffix(id:String,url:String):String {
        val a=address(id)?:return ""
        val s=snapshot()
        if(!s.maySend()||!AgentProject.sameConversation(a.conversation,url))return ""
        return "\n\n"+V2Agents.context(s,a)
    }
    fun removed(id:String){
        val a=address(id)?:return
        if(a.slot==0){notice("V2: orkestratör kapandı; sonuçlar saklanıyor. Diğer ajanlar sürebilir.");return}
        store.edit{s->
            val requested=V2Slots.requestClose(s,a,clock()).first
            val v=requested.slot(a.group,a.slot)?:return@edit requested to Unit
            val cleared=requested.withSlot(a.group,v.copy(windowId=""))
            val next=if(V2Slots.canClose(cleared,a))V2Slots.release(cleared,a,clock()).first else cleared
            next to Unit
        }
    }
    fun tick(){
        val initial=snapshot()
        if(initial.owner!=V2Owner.V2)return
        fun run(label:String,action:()->Unit){
            try{action()}catch(e:Exception){warn("motor:"+label,"V2 "+label+": motor hatası; kayıt korundu.")}
        }
        run("Agents"){
            if(snapshot().maySend()){driveHealth();driveWindows();core.tickAgents()}
        }
        run("Loop"){if(snapshot().maySend())core.tickLoops()}
        val lanes=snapshot().messages.filter{it.blocksLane()}.map{it.target}.distinctBy{it.group to it.slot}
        for(a in lanes)run("Sender "+a.slot){sender.pump(a)}
        run("Yanıt"){
            val s=snapshot()
            if(s.maySend())for(g in s.groups)for(v in g.slots){
                if(v.state==V2TaskState.EMPTY||v.windowId.isBlank())continue
                val a=V2Slots.address(g.id,v)
                val w=surface(v.windowId)?:continue
                val o=w.observation?.takeIf{it.url==w.url&&clock()-it.observedAt in 0..V2WebPort.MAX_OBSERVATION_AGE}?:continue
                val current=snapshot()
                observations[v.windowId]=V2WindowBinding.rejection(current,a,o)
                val t=V2WindowBinding.reply(current,a,o)?:continue
                readCatalog=catalog()
                val receipts=core.onReply(t)
                observations[v.windowId]="reply processed: "+receipts.count{it.accepted}+" accepted, "+receipts.count{!it.accepted}+" rejected"
                if(receipts.isEmpty()&&t.text.contains("ISTEKLER",ignoreCase=true)||receipts.isEmpty()&&t.text.contains("İSTEKLER",ignoreCase=true))
                    warn("envelope:"+g.id+":"+v.number+":"+t.key.number,"V2: komut bölümü okunamadı.")
                for(rc in receipts.filter{!it.accepted})warn("reply:"+g.id+":"+v.number+":"+t.key.number+":"+rc.line,
                    "V2 A"+v.number+": "+rc.detail)
            }
        }
        run("Okuma"){if(snapshot().maySend())driveReads()}
        run("Durum"){
            for(m in snapshot().messages){
                if(m.decisionRequired||m.state==V2Delivery.QUEUED&&m.issue.isNotBlank())
                    warn("message:"+m.id+":"+m.state+":"+m.issue,"V2 "+m.target.slot+": "+m.issue.ifBlank{m.state.name})
            }
            for(g in snapshot().groups)for(v in g.slots){
                if(v.state==V2TaskState.ERROR)warn("sloterror:"+g.id+":"+v.number+":"+v.epoch+":"+v.note,
                    "V2 A"+v.number+": "+v.note)
                if(v.closeRequestedAt!=null&&clock()-v.closeRequestedAt>=120_000L)
                    warn("closewait:"+g.id+":"+v.number+":"+v.epoch,"V2 A"+v.number+": kapatma bekliyor; taslak/gönderim kontrolü gerekli.")
            }
        }
    }
    private fun driveHealth(){
        val now=clock()
        val s=snapshot()
        for(g in s.groups)for(v in g.slots){
            if(v.state !in setOf(V2TaskState.WORKING,V2TaskState.WAITING)||v.closeRequestedAt!=null)continue
            val a=V2Slots.address(g.id,v)
            val w=surface(v.windowId)
            val o=w?.observation?.takeIf{it.url==w.url&&now-it.observedAt in 0..V2WebPort.MAX_OBSERVATION_AGE}
            if(o==null||!AgentProject.sameConversation(a.conversation,o.url)){
                warn("route:"+g.id+":"+v.number+":"+v.epoch,"V2 "+v.number+": sohbet erişilemiyor; kayıtlar korunuyor.")
                continue
            }
            if(o.fault=="CONTEXT_LIMIT"){
                if(v.number!=0&&o.draftClear&&w.canWrite){
                    val transferred=store.edit{state->
                        val (next,error)=V2Slots.handoff(state,a,now)
                        next to error.isEmpty()
                    }
                    if(transferred){warn("handoff:"+g.id+":"+v.number+":"+v.epoch,"V2 A"+v.number+": sohbet sınırı; görev devrediliyor.");continue}
                }
                warn("context:"+g.id+":"+v.number+":"+v.epoch,"V2 "+v.number+": sohbet sınırı; kullanıcı kontrolü gerekiyor.")
                continue
            }
            if(o.state in setOf(V2PageState.PLATFORM_BLOCKED,V2PageState.OFFLINE,V2PageState.UI_CHANGED))
                warn("health:"+g.id+":"+v.number+":"+o.state,"V2 "+v.number+": "+o.state.name)
            if(v.state==V2TaskState.WAITING)continue
            val last=s.messages.lastOrNull{it.target==a&&it.state==V2Delivery.CONFIRMED}?:continue
            if(s.processed.any{it.key.source==a&&it.userTurnId==last.evidence})continue
            val age=now-last.attemptAt
            if(age>=15*60_000L)warn("replywait:"+last.id,"V2 "+v.number+": yanıt 15 dakikayı geçti.")
            if(age>=60*60_000L){
                if(v.number!=0)store.edit{state->V2Slots.transition(state,a,V2TaskState.ERROR,"reply timeout; delivered message retained",now).first to Unit}
                warn("replytimeout:"+last.id,"V2 "+v.number+": yanıt zaman aşımı; mesaj yeniden gönderilmedi.")
            }
        }
    }
    private fun driveReads(){
        val now=clock()
        for(q in snapshot().reads){
            if(q.result!=null)continue
            if(now-q.requestedAt>=V2Reads.READ_TIMEOUT){
                reading.remove(q.id)
                store.edit{s->V2Reads.complete(s,q.id,"Okuma zaman aşımı; hedef değiştirilmedi.") to Unit}
                continue
            }
            if(reading.containsKey(q.id))continue
            val w=surface(q.windowId)
            if(w==null||!AgentProject.sameConversation(w.url,q.url)){
                store.edit{s->V2Reads.complete(s,q.id,"Sohbet kapalı veya adres değişti; okunamadı.") to Unit}
                continue
            }
            reading[q.id]=now
            w.readHistory(q.url,q.count){history->
                reading.remove(q.id)
                val still=surface(q.windowId)?.url?.let{AgentProject.sameConversation(it,q.url)}==true
                val result=if(still&&history!=null&&AgentProject.sameConversation(history.url,q.url))
                    V2Reads.format(history,q.count) else "Güncel sohbet okunamadı; hedef değiştirilmedi."
                store.edit{s->V2Reads.complete(s,q.id,result) to Unit}
            }
        }
        store.edit{s->V2Reads.deliver(s,now) to Unit}
    }
    private fun warn(key:String,text:String){if(reported.add(key))notice(text)}
    private fun driveWindows(){
        val s=snapshot()
        for(g in s.groups)for(v in g.slots.drop(1)){
            if(v.state==V2TaskState.EMPTY)continue
            val a=V2Slots.address(g.id,v)
            if(v.closeRequestedAt!=null){
                if(V2Slots.canClose(snapshot(),a)){
                    if(v.windowId.isBlank()||surface(v.windowId)==null||close(v.windowId,v.conversation))
                        store.edit{state->V2Slots.release(state,a,clock()).first to Unit}
                }
                continue
            }
            if(v.state!=V2TaskState.OPENING||!V2Slots.isPending(v.conversation))continue
            val m=s.messages.firstOrNull{it.target==a&&it.kind==V2Kind.ASSIGNMENT}?:continue
            if(m.state!=V2Delivery.QUEUED||m.attempts!=0)continue
            if(surface(g.slots[0].windowId)==null)continue
            val old=s.archive.filter{it.group==g.id&&it.slot.number==v.number}.map{it.slot}
                .filter{it.windowId.isNotBlank()&&it.windowId!=v.windowId&&surface(it.windowId)!=null}
            if(old.any{!close(it.windowId,it.conversation)})continue
            val id=v.windowId.ifBlank{UUID.randomUUID().toString()}
            val reserved=store.edit{state->
                val next=V2WindowBinding.reserve(state,a,id)
                val bound=V2WindowBinding.baseline(next,a,"")
                bound to (bound.slot(g.id,v.number)?.windowId==id)
            }
            if(!reserved||surface(id)!=null)continue
            if(!open(id,g.project,g.slots[0].windowId,v.number)){
                store.edit{state->V2Slots.transition(state,a,V2TaskState.ERROR,"tab opening failed",clock()).first to Unit}
                warn("open:"+id,"V2 A"+v.number+": sekme açılamadı.")
            }
        }
    }
}
