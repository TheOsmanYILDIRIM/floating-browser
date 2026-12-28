package com.osman.floatingbrowser

import org.json.JSONObject

internal data class V2ObservedReply(val text:String,val userTurn:String,val truncated:Boolean)
internal data class V2ObservedPage(
    val url:String,val state:V2PageState,val fault:String,val hasUser:Boolean,
    val lastUserTurn:String,val previousUserTurn:String,val lastUserText:String,
    val userTextTruncated:Boolean,val reply:V2ObservedReply?,val observedAt:Long,
    val draftClear:Boolean=false
) {
    companion object {
        fun decode(raw:String,now:Long):V2ObservedPage {
            val o=JSONObject(raw)
            val reply=o.optJSONObject("reply")?.let{
                V2ObservedReply(it.getString("text"),it.getString("userTurn"),it.getBoolean("truncated"))
            }
            return V2ObservedPage(o.getString("url"),V2PageState.valueOf(o.getString("state")),
                o.getString("fault"),o.getBoolean("hasUser"),o.getString("lastUserTurn"),
                o.getString("previousUserTurn"),o.getString("lastUserText"),o.getBoolean("userTextTruncated"),reply,now,o.optBoolean("draftClear"))
        }
    }
}

/** All calls and observations belong to the same Android UI thread.
 * The surface is an already owned window, never a search of all browser tabs. */
internal interface V2WebSurface {
    val id:String
    val url:String
    val observation:V2ObservedPage?
    val canWrite:Boolean
    /** Reuses the existing composer verification. Must invoke guard before insertion and click. */
    fun send(url:String,text:String,guard:()->Boolean,done:(Boolean)->Unit)
    fun readHistory(url:String,count:Int,done:(V2History?)->Unit){done(null)}
}

/** A failed/late WebView callback is not proof that a message was never sent. */
internal class V2WebPort(private val store:V2Store,private val surface:(String)->V2WebSurface?,
    private val clock:()->Long):V2BrowserPort {
    companion object { const val MAX_OBSERVATION_AGE=10_000L }
    private fun window(a:V2Address):Pair<V2Slot,V2WebSurface>? {
        val s=store.read()
        if(!s.current(a))return null
        val slot=s.slot(a.group,a.slot)?:return null
        if(slot.windowId.isBlank())return null
        val w=surface(slot.windowId)?:return null
        if(w.id!=slot.windowId)return null
        return slot to w
    }
    private fun observed(w:V2WebSurface)=w.observation?.takeIf{
        it.url==w.url&&clock()-it.observedAt in 0..MAX_OBSERVATION_AGE
    }
    private fun project(a:V2Address)=store.read().groups.firstOrNull{it.id==a.group}?.project
    private fun destination(a:V2Address,url:String):Boolean =
        if(V2Slots.isPending(a.conversation))AgentProject.fromHome(url)==project(a)
        else AgentProject.sameConversation(a.conversation,url)
    override fun probe(target:V2Address):V2Probe{
        val (_,w)=window(target)?:return V2Probe(V2PageState.BUSY,target.conversation)
        val o=observed(w)?:return V2Probe(V2PageState.BUSY,target.conversation)
        if(!destination(target,o.url))return V2Probe(V2PageState.WRONG_CONVERSATION,o.url)
        if(!w.canWrite)return V2Probe(V2PageState.DRAFT,target.conversation)
        if(o.state!=V2PageState.READY)return V2Probe(o.state,target.conversation)
        // Consume the preceding completed answer before another automated send.
        // Otherwise two queued reports can hide the first answer from the reducer.
        val s=store.read()
        val v=s.slot(target.group,target.slot)
        if(v?.baselineSet==true&&o.lastUserTurn.isNotEmpty()&&o.lastUserTurn!=v.baselineUser&&
            s.processed.none{it.key.source==target&&it.userTurnId==o.lastUserTurn})
            return V2Probe(V2PageState.BUSY,target.conversation)
        if(o.hasUser&&o.lastUserTurn.isEmpty())return V2Probe(V2PageState.UI_CHANGED,target.conversation)
        if(V2Slots.isPending(target.conversation)){
            if(o.hasUser)return V2Probe(V2PageState.WRONG_CONVERSATION,o.url)
            return V2Probe(V2PageState.READY,target.conversation,"",project(target).orEmpty())
        }
        return V2Probe(V2PageState.READY,target.conversation,o.lastUserTurn)
    }
    override fun submit(attempt:V2Attempt,stillCurrent:()->Boolean,complete:(V2SendOutcome)->Unit){
        val m=attempt.message
        val (_,w)=window(m.target)?:run{complete(V2SendOutcome.NotSent("window absent"));return}
        val o=observed(w)
        if(o==null||!w.canWrite||!destination(m.target,o.url)||o.lastUserTurn!=m.baseline||
            o.state!=V2PageState.READY||!stillCurrent()){
            complete(V2SendOutcome.NotSent("route or composer changed before insertion"));return
        }
        val startUrl=o.url
        val guard={
            // The native composer also checks the exact page URL and editor
            // contents synchronously at the actual click.
            stillCurrent()&&window(m.target)?.second?.let{it.id==w.id&&it.url==startUrl}==true
        }
        try {
            w.send(startUrl,m.sentText(),guard){
                val proof=findEvidence(attempt)
                if(proof!=null)complete(V2SendOutcome.Confirmed(proof))
                else complete(V2SendOutcome.Uncertain("awaiting exact user turn in history"))
            }
        }catch(e:Exception){complete(V2SendOutcome.Uncertain("WebView send interrupted"))}
    }
    override fun findEvidence(attempt:V2Attempt):V2Evidence?{
        val m=attempt.message
        val (_,w)=window(m.target)?:return null
        val o=observed(w)?:return null
        val route=if(V2Slots.isPending(m.target.conversation))
            AgentProject.fromChat(o.url)==project(m.target) else AgentProject.sameConversation(m.target.conversation,o.url)
        if(!route||o.userTextTruncated||o.lastUserTurn.isBlank()||o.lastUserTurn==m.baseline||
            o.previousUserTurn!=m.baseline||o.lastUserText!=m.sentText())return null
        return V2Evidence(if(V2Slots.isPending(m.target.conversation))o.url else m.target.conversation,
            o.previousUserTurn,o.lastUserTurn,o.lastUserText)
    }
}

/** Local, persistent window/epoch binding and reply identity. No visible tokens. */
internal object V2WindowBinding {
    fun reserve(s:V2Snapshot,a:V2Address,id:String):V2Snapshot {
        val v=s.slot(a.group,a.slot)?:return s
        if(!s.current(a)||id.isBlank()||v.closeRequestedAt!=null||
            s.groups.any{g->g.slots.any{it.windowId==id&&(g.id!=a.group||it.number!=a.slot)}}||
            v.windowId.isNotBlank()&&v.windowId!=id)return s
        return s.withSlot(a.group,v.copy(windowId=id))
    }
    fun baseline(s:V2Snapshot,a:V2Address,userId:String):V2Snapshot{
        val v=s.slot(a.group,a.slot)?:return s
        if(!s.current(a)||v.baselineSet)return s
        return s.withSlot(a.group,v.copy(baselineSet=true,baselineUser=userId))
    }
    fun rejection(s:V2Snapshot,a:V2Address,o:V2ObservedPage):String {
        val v=s.slot(a.group,a.slot)?:return "slot missing"
        if(!s.maySend())return "automation halted"
        if(!s.current(a)||!AgentProject.sameConversation(a.conversation,o.url))return "route mismatch"
        if(!v.baselineSet)return "baseline missing"
        if(o.lastUserTurn.isBlank())return "user turn ID missing"
        if(o.lastUserTurn==v.baselineUser)return "waiting for new user turn"
        if(s.processed.any{it.key.source==a&&it.userTurnId==o.lastUserTurn})return "already processed"
        if(o.reply==null)return "waiting for stable assistant reply: "+o.state.name
        if(o.reply.truncated)return "reply too large"
        if(s.messages.any{it.target==a&&it.state in setOf(V2Delivery.SENDING,V2Delivery.UNCERTAIN)})return "delivery proof pending"
        return if(reply(s,a,o)==null)"reply pairing or task state rejected" else "reply ready"
    }
    fun reply(s:V2Snapshot,a:V2Address,o:V2ObservedPage):V2AssistantTurn?{
        val v=s.slot(a.group,a.slot)?:return null
        val reply=o.reply?:return null
        if(!s.maySend()||!s.current(a)||!v.baselineSet||reply.truncated||
            !AgentProject.sameConversation(a.conversation,o.url)||
            reply.userTurn.isBlank()||reply.userTurn==v.baselineUser||reply.userTurn!=o.lastUserTurn||
            v.closeRequestedAt!=null||v.state !in setOf(V2TaskState.WORKING,V2TaskState.WAITING))return null
        val records=s.processed.filter{it.key.source==a}
        if(records.any{it.userTurnId==reply.userTurn})return null
        if(s.messages.any{it.target==a&&it.state in setOf(V2Delivery.SENDING,V2Delivery.UNCERTAIN)})return null
        val knownPrevious=records.maxByOrNull{it.key.number}?.userTurnId?:v.baselineUser
        if(o.previousUserTurn!=knownPrevious&&o.previousUserTurn!=v.baselineUser&&
            s.messages.none{it.target==a&&it.state==V2Delivery.CONFIRMED&&it.evidence==reply.userTurn})return null
        // A worker's first accepted turn must follow a confirmed assignment or
        // a later known user turn, not an unrelated historical answer.
        if(a.slot!=0&&s.messages.none{it.target==a&&it.kind==V2Kind.ASSIGNMENT&&it.state==V2Delivery.CONFIRMED})return null
        val number=(records.maxOfOrNull{it.key.number}?:0L)+1
        return V2AssistantTurn(V2TurnKey(a,number),true,reply.text,reply.userTurn)
    }
}
