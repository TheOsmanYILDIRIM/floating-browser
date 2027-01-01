package com.osman.floatingbrowser

/** A send is an attempt, never a window-wide success/failure. No chat text or
 * capability is retained here. An uncertain click is not a replayable queue item. */
internal enum class OutboxState { PENDING, SENT, CONFIRMED, UNCERTAIN, DROPPED }
// A tracked click may be followed by a transient WebView route or missing
// JavaScript callback. Only retry the read, never the click, within its original
// confirmation budget. Explicit success is still exact receipt evidence.
internal const val TRACKED_CONFIRM_MS=90000L
internal fun trackedConfirmationWait(started:Long,now:Long,attached:Boolean,sameView:Boolean):Boolean=
    attached&&sameView&&started>0L&&now>=started&&now-started<TRACKED_CONFIRM_MS
/** In-memory only. A verified click can outlive the originating document.
 * The destination is pinned once; no private text is persisted or sent to chat. */
internal data class LiveSendReceipt(
    val id:String,val route:String,val text:String,val key:String,val step:Int,val generation:String,
    val before:String="",val armed:Boolean=false,val bound:String="",val documentEpoch:Long=-1L
){
    fun accepts(url:String)=if(bound.isNotBlank())bound==url||AgentProject.sameConversation(bound,url) else NativeChatInput.destination(route,url)
    fun bind(url:String):LiveSendReceipt?=takeIf{accepts(url)}?.let{
        if(url==route||bound.isNotBlank())it else it.copy(bound=url)
    }
}
internal data class OutboxAttempt(
    val id:String,val root:String,val tab:String,val route:String,val kind:String,
    val sourceTurn:String,val at:Long,val state:OutboxState=OutboxState.PENDING
)
internal fun reduceOutbox(entry:OutboxAttempt,next:OutboxState):OutboxAttempt {
    val allowed=when(entry.state){
        OutboxState.PENDING->next in setOf(OutboxState.SENT,OutboxState.DROPPED)
        OutboxState.SENT->next in setOf(OutboxState.CONFIRMED,OutboxState.UNCERTAIN,OutboxState.DROPPED)
        // Only exact independently verified late evidence can resolve uncertainty.
        OutboxState.UNCERTAIN->next==OutboxState.CONFIRMED
        OutboxState.CONFIRMED,OutboxState.DROPPED->false
    }
    return if(allowed)entry.copy(state=next) else entry
}
internal class AgentOutbox(private val limit:Int=256,private val changed:()->Unit={}){
    private val entries=LinkedHashMap<String,OutboxAttempt>()
    fun begin(entry:OutboxAttempt){
        if(entries.containsKey(entry.id))return
        entries[entry.id]=entry
        while(entries.size>limit)entries.remove(entries.keys.first())
        changed()
    }
    fun transition(id:String,state:OutboxState){
        val old=entries[id]?:return
        val next=reduceOutbox(old,state)
        if(next!=old){entries[id]=next;changed()}
    }
    fun find(id:String?)=entries[id]
    fun snapshot()=entries.values.toList()
    fun restore(records:List<OutboxAttempt>){
        entries.clear()
        records.takeLast(limit).forEach{entry->
            // A process restart cannot prove whether an in-flight effect ran.
            // These are audit records, not a queue to resume.
            entries[entry.id]=if(entry.state in setOf(OutboxState.PENDING,OutboxState.SENT))entry.copy(state=OutboxState.UNCERTAIN) else entry
        }
    }
}
// Content-only fallback identities can gain a private, document-local
// appended-turn suffix. Losing that suffix on rehydration is not freshness.
internal fun freshTurnIdentity(user:String,before:String):Boolean{
    if(user.isBlank()||user==before)return false
    val suffix=Regex("^(content:[0-9]+:[0-9a-f]+):turn:[0-9]+$")
    fun raw(id:String)=suffix.matchEntire(id)?.groupValues?.get(1)?:id
    return raw(user)!=raw(before)||user!=raw(user)
}
internal fun releaseUncertainOnFreshTurn(entry:OutboxAttempt?,url:String,userId:String,fresh:Boolean)=
    entry!=null&&entry.state==OutboxState.UNCERTAIN&&fresh&&freshTurnIdentity(userId,entry.sourceTurn)&&(entry.route==url||AgentProject.sameConversation(entry.route,url))

/** A first assignment can be clicked on the project landing page and
 * appear only after navigation into the bound child conversation. A late
 * completed turn may unlock that exact tab without replaying the click. */
internal fun releaseOrchestratorOnCompletedTurn(entry:OutboxAttempt?,tab:String,url:String,userId:String,fresh:Boolean)=
    entry!=null&&entry.kind=="orchestrator"&&entry.tab==tab&&entry.state==OutboxState.UNCERTAIN&&
        fresh&&freshTurnIdentity(userId,entry.sourceTurn)&&
        (AgentProject.sameConversation(entry.route,url)||NativeChatInput.destination(entry.route,url))

/** One accepted command per granted user turn; a rejected revision has no
 * command effect and can be corrected by a newer observed reply revision. */
internal class AgentCommandLedger(private val limit:Int=10000){
    private val accepted=mutableSetOf<String>()
    private val rejected=mutableMapOf<String,Int>()
    fun accepted(turn:String)=turn in accepted
    fun full()=accepted.size+rejected.size>=limit
    fun canTry(turn:String,revision:Int)=turn !in accepted&&
        (turn in rejected||!full())&&revision>(rejected[turn]?:Int.MIN_VALUE)
    fun accept(turn:String){if(turn !in accepted&&(turn in rejected||!full())){rejected.remove(turn);accepted.add(turn)}}
    fun reject(turn:String,revision:Int){if(canTry(turn,revision))rejected[turn]=revision}
    fun clear(){accepted.clear();rejected.clear()}
}
internal fun teamBudgetAllows(count:Int,completion:Boolean)=count<(if(completion)30 else 28)
internal fun teamQueueAllows(count:Int,completion:Boolean)=count<(if(completion)32 else 30)
internal fun commandDecisionLabel(code:String):String{
    val accepted=setOf("PLAN","READY","WAKE","SIGNAL","WAIT","DONE","STOP","BLOCKED","INSPECT","RECOVER","HANDOFF","CLOSE","REASON","RENAME","HELP")
    val status=when{
        code=="started"||code.startsWith("team:")&&code.substringAfter(':') in accepted->"ACCEPTED"
        code in setOf("team:delivery-proof-pending","team:loop-send-pending")->"RETRY"
        code in setOf("loop:continuation","no-start-command")->"INFO"
        else->"REJECTED"
    }
    return status+":"+code
}

/** Number of whole messages that fit in one relay payload, without truncation. */
internal fun relayBatchCount(texts:List<String>,maxChars:Int=2400):Int{
    var used=0
    var count=0
    for(text in texts){
        val next=used+text.length+if(count==0)0 else 2
        if(next>maxChars)break
        used=next;count++
    }
    return count.coerceAtLeast(if(texts.isEmpty())0 else 1)
}
