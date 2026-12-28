package com.osman.floatingbrowser

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

// V2 is deliberately not wired to the legacy runtime. Only the selected owner may send.
internal enum class V2Owner { LEGACY, V2 }
internal enum class V2TaskState { EMPTY, OPENING, WORKING, WAITING, DONE, STOPPED, ERROR }
internal enum class V2Delivery { QUEUED, SENDING, UNCERTAIN, CONFIRMED, FAILED, CANCELLED }
internal enum class V2Kind { ASSIGNMENT, MESSAGE, RESULT, LOOP, READ }

internal data class V2Address(val group:String,val slot:Int,val epoch:Long,val conversation:String) {
    init { require(group.isNotBlank() && slot in 0..3 && epoch>=0 && conversation.isNotBlank()) }
    fun sameLane(other:V2Address)=group==other.group && slot==other.slot
}
internal data class V2Slot(val number:Int,val epoch:Long=0,val conversation:String="",
    val state:V2TaskState=V2TaskState.EMPTY,val task:String="",val since:Long=0,
    val assignedAt:Long=0,val note:String="",val result:String="",val lastReply:String="",
    val closeRequestedAt:Long?=null,val windowId:String="",
    val baselineUser:String="",val baselineSet:Boolean=false,val handoffs:Int=0) {
    init { require(number in 0..3 && epoch>=0) }
}
internal data class V2Group(val id:String,val project:String,val slots:List<V2Slot>) {
    init {
        require(id.isNotBlank() && project.isNotBlank())
        require(slots.map{it.number}==listOf(0,1,2,3))
        require(slots[0].conversation.isNotBlank())
        require(slots.map{it.conversation}.filter{it.isNotBlank()}.let{it.size==it.distinct().size})
    }
    companion object {
        fun create(id:String,project:String,rootConversation:String,now:Long)=V2Group(id,project,
            listOf(V2Slot(0,conversation=rootConversation,state=V2TaskState.WORKING,since=now))+
                (1..3).map{V2Slot(it,since=now)})
    }
}
internal data class V2Message(
    val id:String,val sequence:Long,val target:V2Address,val source:V2Address?,val kind:V2Kind,
    val payload:String,val state:V2Delivery=V2Delivery.QUEUED,val attempts:Int=0,
    val nextAt:Long=0,val attemptAt:Long=0,val baseline:String="",val evidence:String="",
    val uncertainUntil:Long=0,val decisionRequired:Boolean=false,val issue:String="",
    val wireText:String=""
) {
    fun sentText()=wireText.ifEmpty{payload}
    fun blocksLane()=state in setOf(V2Delivery.QUEUED,V2Delivery.SENDING,V2Delivery.UNCERTAIN) ||
        state==V2Delivery.FAILED && decisionRequired
}
internal data class V2ArchivedTask(val group:String,val slot:V2Slot)
internal data class V2TurnKey(val source:V2Address,val number:Long) {
    init { require(number>0) }
}
internal data class V2CommandReceipt(val line:Int,val accepted:Boolean,val detail:String)
internal data class V2ProcessedTurn(val key:V2TurnKey,val receipts:List<V2CommandReceipt>,val userTurnId:String="")

internal data class V2Snapshot(
    val revision:Long=0,val owner:V2Owner=V2Owner.LEGACY,val enabled:Boolean=false,
    val halted:Boolean=false,val nextSequence:Long=1,val nextSendAt:Long=0,
    val groups:List<V2Group> = emptyList(),val messages:List<V2Message> = emptyList(),
    val archive:List<V2ArchivedTask> = emptyList(),val processed:List<V2ProcessedTurn> = emptyList(),
    val loops:List<V2Loop> = emptyList(),val readTabs:List<V2ReadTab> = emptyList(),
    val reads:List<V2ReadRequest> = emptyList()
) {
    fun slot(group:String,number:Int)=groups.firstOrNull{it.id==group}?.slots?.getOrNull(number)
    fun withSlot(group:String,slot:V2Slot)=copy(groups=groups.map{g->if(g.id==group)
        g.copy(slots=g.slots.map{if(it.number==slot.number)slot else it}) else g})
    fun current(address:V2Address):Boolean=groups.firstOrNull{it.id==address.group}?.slots?.get(address.slot)
        ?.let{it.epoch==address.epoch && it.conversation==address.conversation && it.state!=V2TaskState.EMPTY}==true
    fun current(message:V2Message)=current(message.target) && (message.source==null || current(message.source))
    // Task and delivery states are different. A stopped task cannot receive a
    // new send, but its already recorded result may still be delivered.
    fun eligible(m:V2Message):Boolean {
        if(!current(m))return false
        val target=slot(m.target.group,m.target.slot)?:return false
        val source=m.source?.let{slot(it.group,it.slot)}
        if(target.closeRequestedAt!=null)return false
        if(m.kind==V2Kind.ASSIGNMENT)return target.state==V2TaskState.OPENING
        if(m.kind==V2Kind.LOOP)return target.state in setOf(V2TaskState.WORKING,V2TaskState.WAITING)&&
            loops.any{it.address==m.target&&it.status==V2LoopStatus.RUNNING&&it.pendingId==m.id}
        if(target.state !in setOf(V2TaskState.OPENING,V2TaskState.WORKING,V2TaskState.WAITING))return false
        return m.kind==V2Kind.RESULT||source==null||source.closeRequestedAt==null&&
            source.state !in setOf(V2TaskState.STOPPED,V2TaskState.ERROR,V2TaskState.EMPTY)
    }
    fun withLoop(loop:V2Loop)=copy(loops=loops.filterNot{it.address.sameLane(loop.address)}+loop)
    fun head(lane:V2Address)=messages.filter{it.target.sameLane(lane)&&it.blocksLane()}.minByOrNull{it.sequence}
    fun maySend()=owner==V2Owner.V2 && enabled && !halted
    fun replace(message:V2Message)=copy(messages=messages.map{if(it.id==message.id)message else it})
}

/** A single local writer; persistence must atomically reject a stale revision. */
internal interface V2Persistence {
    fun load():V2Snapshot
    fun compareAndSet(expectedRevision:Long,next:V2Snapshot):Boolean
}
internal class V2Store(private val persistence:V2Persistence) {
    fun read()=persistence.load()
    @Synchronized
    fun <T> edit(change:(V2Snapshot)->Pair<V2Snapshot,T>):T {
        repeat(4) {
            val old=persistence.load()
            val (next,result)=change(old)
            if(next==old)return result
            require(next.revision==old.revision)
            if(persistence.compareAndSet(old.revision,next.copy(revision=old.revision+1)))return result
        }
        error("V2 store revision conflict")
    }
    fun addGroup(group:V2Group)=edit { s ->
        require(s.groups.none{it.id==group.id||it.slots[0].conversation==group.slots[0].conversation})
        s.copy(groups=s.groups+group) to Unit
    }
    fun enqueue(target:V2Address,source:V2Address?,kind:V2Kind,payload:String,now:Long,
        id:String=UUID.randomUUID().toString()):String=edit { s ->
        require(payload.isNotBlank()&&payload.length<=32000&&id.isNotBlank())
        require(source==null||source.group==target.group)
        val existing=s.messages.firstOrNull{it.id==id}
        if(existing!=null){
            require(existing.target==target&&existing.source==source&&existing.kind==kind&&existing.payload==payload)
            return@edit s to id
        }
        require(s.current(target)&&(source==null||s.current(source)))
        require(s.messages.count{it.target.sameLane(target)&&it.blocksLane()}<128)
        val m=V2Message(id,s.nextSequence,target,source,kind,payload,nextAt=now)
        s.copy(nextSequence=s.nextSequence+1,messages=s.messages+m) to id
    }
    fun halt()=edit{s->s.copy(halted=true) to Unit}

    /** Adapter supplies a stable, completed assistant turn ordinal, not a text hash.
     * Reducers must be pure: effects are durable intents only, never browser calls.
     * A regenerated answer for the same turn cannot execute new commands. */
    fun process(turn:V2AssistantTurn,reduce:(V2Snapshot,V2Address,V2Command)->Pair<V2Snapshot,V2CommandReceipt>):List<V2CommandReceipt> =
        process(turn,reduce,{s,_->s})
    fun process(turn:V2AssistantTurn,reduce:(V2Snapshot,V2Address,V2Command)->Pair<V2Snapshot,V2CommandReceipt>,
        completed:(V2Snapshot,V2AssistantTurn)->V2Snapshot):List<V2CommandReceipt> = edit{s->
        if(!s.maySend()||!turn.completed||!s.current(turn.key.source))return@edit s to emptyList()
        val prior=s.processed.firstOrNull{it.key==turn.key||
            turn.userTurnId.isNotBlank()&&it.key.source==turn.key.source&&it.userTurnId==turn.userTurnId}
        if(prior!=null)return@edit s to prior.receipts
        val parsed=V2Parser.parse(turn.text,turn.key.source.slot)
        var next=s
        val receipts=parsed.map{line->
            val cmd=line.command
            if(cmd==null)V2CommandReceipt(line.number,false,line.error)
            else {
                val (updated,receipt)=reduce(next,turn.key.source,cmd)
                require(updated.revision==next.revision&&receipt.line==cmd.line)
                require(receipt.accepted||updated==next)
                next=updated
                receipt
            }
        }
        val updatedSlot=next.slot(turn.key.source.group,turn.key.source.slot)
        if(updatedSlot!=null&&next.current(turn.key.source))
            next=next.withSlot(turn.key.source.group,updatedSlot.copy(lastReply=turn.text.takeLast(4000)))
        val finished=completed(next,turn)
        require(finished.revision==s.revision)
        finished.copy(processed=finished.processed+V2ProcessedTurn(turn.key,receipts,turn.userTurnId)) to receipts
    }
}

/** Explicit versioned codec. Malformed/unknown persisted state fails closed, never resets. */
internal object V2Codec {
    private fun array(values:Iterable<JSONObject>)=JSONArray().also{a->values.forEach{a.put(it)}}
    private fun <T> list(a:JSONArray,read:(JSONObject)->T)=(0 until a.length()).map{read(a.getJSONObject(it))}
    private fun address(a:V2Address)=JSONObject().put("group",a.group).put("slot",a.slot)
        .put("epoch",a.epoch).put("conversation",a.conversation)
    private fun address(o:JSONObject)=V2Address(o.getString("group"),o.getInt("slot"),o.getLong("epoch"),o.getString("conversation"))
    private fun slot(v:V2Slot)=JSONObject().put("number",v.number).put("epoch",v.epoch)
        .put("conversation",v.conversation).put("state",v.state.name).put("task",v.task).put("since",v.since)
        .put("assignedAt",v.assignedAt).put("note",v.note).put("result",v.result).put("lastReply",v.lastReply)
        .put("closeRequestedAt",v.closeRequestedAt?:JSONObject.NULL)
        .put("windowId",v.windowId).put("baselineUser",v.baselineUser).put("baselineSet",v.baselineSet).put("handoffs",v.handoffs)
    private fun slot(v:JSONObject)=V2Slot(v.getInt("number"),v.getLong("epoch"),v.getString("conversation"),
        V2TaskState.valueOf(v.getString("state")),v.getString("task"),v.getLong("since"),
        v.getLong("assignedAt"),v.getString("note"),v.getString("result"),v.getString("lastReply"),
        if(v.isNull("closeRequestedAt"))null else v.getLong("closeRequestedAt"),
        v.optString("windowId"),v.optString("baselineUser"),v.optBoolean("baselineSet"),v.optInt("handoffs"))
    fun encode(s:V2Snapshot):String=JSONObject().put("schema",2).put("revision",s.revision)
        .put("owner",s.owner.name).put("enabled",s.enabled).put("halted",s.halted)
        .put("nextSequence",s.nextSequence).put("nextSendAt",s.nextSendAt)
        .put("groups",array(s.groups.map{g->JSONObject().put("id",g.id).put("project",g.project)
            .put("slots",array(g.slots.map{slot(it)}))}))
        .put("archive",array(s.archive.map{a->JSONObject().put("group",a.group).put("slot",slot(a.slot))}))
        .put("processed",array(s.processed.map{p->JSONObject().put("source",address(p.key.source))
            .put("number",p.key.number).put("userTurnId",p.userTurnId).put("receipts",array(p.receipts.map{v->JSONObject().put("line",v.line)
                .put("accepted",v.accepted).put("detail",v.detail)}))}))
        .put("readTabs",array(s.readTabs.map{v->JSONObject().put("group",v.group).put("number",v.number)
            .put("windowId",v.windowId).put("url",v.url)}))
        .put("reads",array(s.reads.map{v->JSONObject().put("id",v.id).put("source",address(v.source))
            .put("windowId",v.windowId).put("url",v.url).put("number",v.number).put("count",v.count)
            .put("requestedAt",v.requestedAt).put("result",v.result?:JSONObject.NULL)}))
        .put("loops",array(s.loops.map{v->JSONObject().put("address",address(v.address))
            .put("seconds",v.seconds).put("startedAt",v.startedAt).put("dueAt",v.dueAt)
            .put("count",v.count).put("status",v.status.name).put("pendingId",v.pendingId)
            .put("pendingCounted",v.pendingCounted).put("issue",v.issue)}))
        .put("messages",array(s.messages.map{m->JSONObject().put("id",m.id).put("sequence",m.sequence)
            .put("target",address(m.target)).put("source",m.source?.let{address(it)}?:JSONObject.NULL)
            .put("kind",m.kind.name).put("payload",m.payload).put("state",m.state.name)
            .put("attempts",m.attempts).put("nextAt",m.nextAt).put("attemptAt",m.attemptAt)
            .put("baseline",m.baseline).put("evidence",m.evidence).put("uncertainUntil",m.uncertainUntil)
            .put("decisionRequired",m.decisionRequired).put("issue",m.issue).put("wireText",m.wireText)})).toString()
    fun decode(raw:String):V2Snapshot {
        val o=JSONObject(raw)
        require(o.getInt("schema")==2)
        val groups=list(o.getJSONArray("groups")){g->V2Group(g.getString("id"),g.getString("project"),
            list(g.getJSONArray("slots")){v->slot(v)})}
        val messages=list(o.getJSONArray("messages")){m->V2Message(m.getString("id"),m.getLong("sequence"),
            address(m.getJSONObject("target")),if(m.isNull("source"))null else address(m.getJSONObject("source")),
            V2Kind.valueOf(m.getString("kind")),m.getString("payload"),V2Delivery.valueOf(m.getString("state")),
            m.getInt("attempts"),m.getLong("nextAt"),m.getLong("attemptAt"),m.getString("baseline"),
            m.getString("evidence"),m.getLong("uncertainUntil"),m.getBoolean("decisionRequired"),m.getString("issue"),m.optString("wireText"))}
        val s=V2Snapshot(o.getLong("revision"),V2Owner.valueOf(o.getString("owner")),o.getBoolean("enabled"),
            o.getBoolean("halted"),o.getLong("nextSequence"),o.getLong("nextSendAt"),groups,messages,
            list(o.getJSONArray("archive")){a->V2ArchivedTask(a.getString("group"),slot(a.getJSONObject("slot")))},
            list(o.getJSONArray("processed")){p->V2ProcessedTurn(V2TurnKey(address(p.getJSONObject("source")),p.getLong("number")),
                list(p.getJSONArray("receipts")){v->V2CommandReceipt(v.getInt("line"),v.getBoolean("accepted"),v.getString("detail"))},p.optString("userTurnId"))},
            list(o.optJSONArray("loops")?:JSONArray()){v->V2Loop(address(v.getJSONObject("address")),v.getInt("seconds"),
                v.getLong("startedAt"),v.getLong("dueAt"),v.getInt("count"),V2LoopStatus.valueOf(v.getString("status")),
                v.getString("pendingId"),v.getBoolean("pendingCounted"),v.getString("issue"))},
            list(o.optJSONArray("readTabs")?:JSONArray()){v->V2ReadTab(v.getString("group"),v.getInt("number"),v.getString("windowId"),v.getString("url"))},
            list(o.optJSONArray("reads")?:JSONArray()){v->V2ReadRequest(v.getString("id"),address(v.getJSONObject("source")),
                v.getString("windowId"),v.getString("url"),v.getInt("number"),v.getInt("count"),v.getLong("requestedAt"),
                if(v.isNull("result"))null else v.getString("result"))})
        require(s.revision>=0&&s.nextSequence>0&&s.nextSendAt>=0)
        require(groups.map{it.id}.distinct().size==groups.size)
        require(s.readTabs.map{it.group to it.number}.distinct().size==s.readTabs.size)
        require(s.readTabs.all{it.number>=4})
        require(s.reads.map{it.id}.distinct().size==s.reads.size)
        require(s.loops.map{it.address.group to it.address.slot}.distinct().size==s.loops.size)
        require(s.processed.map{it.key}.distinct().size==s.processed.size)
        require(s.archive.map{listOf(it.group,it.slot.number.toString(),it.slot.epoch.toString(),it.slot.conversation)}.distinct().size==s.archive.size)
        require(messages.map{it.id}.distinct().size==messages.size&&messages.map{it.sequence}.distinct().size==messages.size)
        require(messages.all{it.sequence in 1 until s.nextSequence&&it.attempts in 0..3&&it.payload.isNotBlank()&&it.payload.length<=32000&&it.wireText.length<=32000})
        return s
    }
}
