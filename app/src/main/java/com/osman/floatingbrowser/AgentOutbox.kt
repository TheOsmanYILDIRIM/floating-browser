package com.osman.floatingbrowser

/** A send is an attempt, never a window-wide success/failure. No chat text or
 * capability is retained here. An uncertain click is not a replayable queue item. */
internal enum class OutboxState { PENDING, SENT, CONFIRMED, UNCERTAIN, DROPPED }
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
internal fun releaseUncertainOnFreshTurn(entry:OutboxAttempt?,url:String,userId:String,fresh:Boolean)=
    entry!=null&&entry.state==OutboxState.UNCERTAIN&&fresh&&userId.isNotBlank()&&
        userId!=entry.sourceTurn&&(entry.route==url||AgentProject.sameConversation(entry.route,url))
