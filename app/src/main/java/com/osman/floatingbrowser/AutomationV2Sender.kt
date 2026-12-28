package com.osman.floatingbrowser

internal enum class V2PageState { READY, BUSY, DRAFT, OFFLINE, PLATFORM_BLOCKED, UI_CHANGED, WRONG_CONVERSATION }
internal data class V2Probe(val state:V2PageState,val conversation:String,val lastUserTurn:String="",val freshProject:String="")
internal data class V2Evidence(val conversation:String,val previousUserTurn:String,val userTurn:String,val text:String)
internal data class V2Attempt(val message:V2Message) {
    val id get()=message.id
    val number get()=message.attempts
}
internal sealed interface V2SendOutcome {
    data class Confirmed(val evidence:V2Evidence):V2SendOutcome
    /** The adapter must prove no click/send was attempted. */
    data class NotSent(val reason:String):V2SendOutcome
    data class Uncertain(val reason:String):V2SendOutcome
}

/**
 * A passive probe never writes/navigates. submit must check stillCurrent immediately
 * before composer insertion AND click on the owning UI thread. A rejected guard is
 * NotSent only when no click occurred. Unknown outcomes are never auto-replayed.
 */
internal interface V2BrowserPort {
    fun probe(target:V2Address):V2Probe
    fun submit(attempt:V2Attempt,stillCurrent:()->Boolean,complete:(V2SendOutcome)->Unit)
    fun findEvidence(attempt:V2Attempt):V2Evidence?
}
internal class V2Sender(private val store:V2Store,private val browser:V2BrowserPort,
    private val clock:()->Long,private val globalSpacingMs:Long=1500,
    private val render:(V2Snapshot,V2Message)->String={_,m->m.payload}) {
    init { require(globalSpacingMs>=0) }
    companion object {
        const val ATTEMPT_TIMEOUT=30_000L
        const val RECONCILE_TIMEOUT=300_000L
        const val MAX_ATTEMPTS=3
        const val TECHNICAL_WAIT=120_000L
    }
    private fun evidenceMatches(m:V2Message,e:V2Evidence)=
        e.previousUserTurn==m.baseline&&e.userTurn.isNotBlank()&&e.userTurn!=m.baseline&&e.text==m.sentText()
    private fun confirm(s:V2Snapshot,m:V2Message,e:V2Evidence):V2Snapshot? {
        if(!evidenceMatches(m,e)||!unusedEvidence(s,m,e))return null
        val bound=if(V2Slots.isPending(m.target.conversation))V2Slots.bindFirstReceipt(s,m,e)?:return null
            else if(e.conversation==m.target.conversation)s else return null
        val current=bound.messages.first{it.id==m.id}
        return bound.replace(current.copy(state=V2Delivery.CONFIRMED,evidence=e.userTurn,issue="",decisionRequired=false))
    }
    private fun unusedEvidence(s:V2Snapshot,m:V2Message,e:V2Evidence)=
        s.messages.none{it.id!=m.id&&it.state==V2Delivery.CONFIRMED&&
            it.target.conversation==e.conversation&&it.evidence==e.userTurn}
    private fun uncertain(m:V2Message,now:Long,reason:String)=m.copy(
        state=V2Delivery.UNCERTAIN,uncertainUntil=now+RECONCILE_TIMEOUT,issue=reason,decisionRequired=true)
    private fun waiting(m:V2Message,now:Long,reason:String):V2Message {
        // nextAt is the first eligible time, not reset by repeated observations.
        val limit=if(reason=="BUSY")60*60_000L else TECHNICAL_WAIT
        return if(now-m.nextAt>=limit)m.copy(state=V2Delivery.FAILED,issue=reason,decisionRequired=true)
        else m.copy(issue=reason)
    }

    /** Pump one lane. No global lock is held across browser callbacks. */
    fun pump(lane:V2Address) {
        val now=clock()
        val start=store.read()
        val head=start.head(lane)?:return
        when(head.state){
            V2Delivery.SENDING->{
                if(now-head.attemptAt>=ATTEMPT_TIMEOUT)finish(V2Attempt(head),V2SendOutcome.Uncertain("send callback timeout"))
                return
            }
            V2Delivery.UNCERTAIN->{reconcile(head,now);return}
            V2Delivery.QUEUED->Unit
            else->return
        }
        if(!start.maySend()||now<head.nextAt||now<start.nextSendAt)return
        if(!start.eligible(head)){
            store.edit{s->val m=s.head(lane)
                if(m==head)s.replace(head.copy(state=V2Delivery.CANCELLED,issue="stale or inactive task/route")) to Unit else s to Unit}
            return
        }
        val pending=V2Slots.isPending(head.target.conversation)
        val probe=try{browser.probe(head.target)}catch(e:Exception){
            V2Probe(V2PageState.UI_CHANGED,"")
        }
        val project=start.groups.firstOrNull{it.id==head.target.group}?.project
        val routeReady=probe.conversation==head.target.conversation&&
            (!pending||head.kind==V2Kind.ASSIGNMENT&&project!=null&&probe.freshProject==project&&probe.lastUserTurn.isEmpty())
        if(probe.state!=V2PageState.READY||!routeReady){
            val reason=if(probe.state==V2PageState.READY)"WRONG_CONVERSATION" else probe.state.name
            store.edit{s->if(s.head(lane)==head&&s.maySend())s.replace(waiting(head,now,reason)) to Unit else s to Unit}
            return
        }
        val reserved=store.edit<V2Attempt?>{s->
            val m=s.head(lane)
            if(m!=head||!s.maySend()||!s.eligible(head)||now<s.nextSendAt||now<head.nextAt||
                s.messages.any{it.target.sameLane(lane)&&it.state==V2Delivery.SENDING})return@edit s to null
            val wire=if(head.wireText.isNotEmpty())head.wireText else render(s,head).trim()
            if(wire.isBlank()||wire.length>32000)return@edit s.replace(head.copy(state=V2Delivery.FAILED,
                decisionRequired=true,issue="message/context length limit")) to null
            val next=head.copy(state=V2Delivery.SENDING,attempts=head.attempts+1,attemptAt=now,
                baseline=probe.lastUserTurn,issue="",decisionRequired=false,wireText=wire)
            s.replace(next).copy(nextSendAt=now+globalSpacingMs) to V2Attempt(next)
        }?:return
        // Intent is now committed. If the app dies before submit, recovery errs on the side of uncertainty.
        try {
            browser.submit(reserved,{canSubmit(reserved)},{outcome->finish(reserved,outcome)})
        }catch(e:Exception){
            finish(reserved,V2SendOutcome.Uncertain("adapter exception"))
        }
    }
    fun canSubmit(a:V2Attempt):Boolean {
        val s=store.read()
        val m=s.messages.firstOrNull{it.id==a.id}?:return false
        return s.maySend()&&s.eligible(m)&&m.state==V2Delivery.SENDING&&m.attempts==a.number&&
            clock()-m.attemptAt<ATTEMPT_TIMEOUT
    }
    fun finish(a:V2Attempt,outcome:V2SendOutcome) {
        val now=clock()
        store.edit{s->
            val m=s.messages.firstOrNull{it.id==a.id}
            if(m==null||m.attempts!=a.number||m.state!=V2Delivery.SENDING)return@edit s to Unit
            if(outcome is V2SendOutcome.Confirmed){
                val confirmed=confirm(s,m,outcome.evidence)
                return@edit (confirmed?:s.replace(uncertain(m,now,"receipt mismatch"))) to Unit
            }
            val next=when(outcome){
                is V2SendOutcome.Confirmed->error("handled above")
                is V2SendOutcome.Uncertain->uncertain(m,now,outcome.reason.take(160))
                is V2SendOutcome.NotSent->when{
                    !s.eligible(m)->m.copy(state=V2Delivery.CANCELLED,issue="stale target; no send")
                    m.attempts<MAX_ATTEMPTS->m.copy(state=V2Delivery.QUEUED,nextAt=now+if(m.attempts==1)2000 else 5000,issue=outcome.reason.take(160))
                    else->m.copy(state=V2Delivery.FAILED,issue=outcome.reason.take(160),decisionRequired=true)
                }
            }
            s.replace(next) to Unit
        }
    }
    private fun reconcile(m:V2Message,now:Long) {
        val e=try{browser.findEvidence(V2Attempt(m))}catch(ex:Exception){null}
        store.edit{s->
            val current=s.messages.firstOrNull{it.id==m.id}
            if(current!=m)return@edit s to Unit
            val confirmed=e?.let{confirm(s,m,it)}
            if(confirmed!=null)return@edit confirmed to Unit
            val next=if(now>=m.uncertainUntil)m.copy(state=V2Delivery.FAILED,
                issue="unresolved send; user decision required",decisionRequired=true)else m
            s.replace(next) to Unit
        }
    }
    /** Invoke before starting any pumps after process recreation. */
    fun recoverAfterRestart()=store.edit{s->
        val now=clock()
        s.copy(messages=s.messages.map{m->if(m.state==V2Delivery.SENDING)
            uncertain(m,now,"interrupted send; verify history") else m}) to Unit
    }
    /** Explicit retry only for a proven no-send outcome. Never replay uncertainty. */
    fun retry(id:String)=store.edit{s->
        val m=s.messages.firstOrNull{it.id==id}?:return@edit s to false
        if(m.state!=V2Delivery.FAILED||!m.decisionRequired||m.uncertainUntil!=0L||!s.current(m))
            return@edit s to false
        val v=s.slot(m.target.group,m.target.slot)?:return@edit s to false
        val next=if(m.kind==V2Kind.ASSIGNMENT&&v.state==V2TaskState.ERROR&&v.closeRequestedAt==null)
            s.withSlot(m.target.group,v.copy(state=V2TaskState.OPENING,since=clock(),note="explicit retry")) else s
        if(!next.eligible(m))return@edit s to false
        next.replace(m.copy(state=V2Delivery.QUEUED,attempts=0,nextAt=clock(),decisionRequired=false,issue="",wireText="")) to true
    }
    /** Explicit user action; never claims an unresolved send was not delivered. */
    fun skip(id:String)=store.edit{s->
        val m=s.messages.firstOrNull{it.id==id}?:return@edit s to false
        if(m.state!=V2Delivery.FAILED||!m.decisionRequired)return@edit s to false
        s.replace(m.copy(decisionRequired=false,issue=m.issue+"; user skipped")) to true
    }
}
