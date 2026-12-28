package com.osman.floatingbrowser

import org.junit.Assert.*
import org.junit.Test

class AutomationV2LoopsTest {
    private val root=V2Address("g",0,0,"root")
    private val a1=V2Address("g",1,1,"agent")
    private fun state():V2Snapshot {
        val g=V2Group.create("g","p","root",1000).let{g->g.copy(slots=g.slots.map{
            if(it.number==1)it.copy(epoch=1,conversation="agent",state=V2TaskState.WORKING,task="work")else it
        })}
        return V2Snapshot(owner=V2Owner.V2,enabled=true,groups=listOf(g))
    }
    private fun start(s:V2Snapshot,a:V2Address=root,now:Long=1000)=
        V2Loops.reduce(s,a,V2Command(1,V2Op.LOOP_SET,a.slot,seconds=10),now).also{assertTrue(it.second.accepted)}.first
    private fun reply(a:V2Address,number:Long,id:String)=V2AssistantTurn(V2TurnKey(a,number),true,"",id)
    private fun confirm(s:V2Snapshot,id:String,evidence:String)=
        s.replace(s.messages.single{it.id==id}.copy(state=V2Delivery.CONFIRMED,evidence=evidence))
    @Test fun delayedTickIsCoalescedAndUnrelatedReplyDoesNotAdvance(){
        val s=start(state())
        val t=V2Loops.tick(s,100_000)
        assertEquals(1,t.messages.size)
        assertEquals(t,V2Loops.tick(t,200_000))
        val m=t.messages.single()
        val sent=confirm(t,m.id,"wake-user")
        val count=V2Loops.tick(sent,200_001)
        assertEquals(1,count.loops.single().count)
        assertEquals(count,V2Loops.onReply(count,reply(root,1,"agent-report"),200_002))
        val complete=V2Loops.onReply(count,reply(root,2,"wake-user"),210_000)
        assertEquals(220_000L,complete.loops.single().dueAt)
        assertEquals(1,complete.loops.single().count)
        assertEquals(complete,V2Loops.tick(complete,219_999))
        assertEquals(2,V2Loops.tick(complete,220_000).messages.size)
    }
    @Test fun ownLoopStopDoesNotMutateTaskAndCoordinatorCanStopAgent(){
        val s=start(start(state()),a1)
        val wrong=V2Loops.reduce(s,a1,V2Command(1,V2Op.STOP_AGENT_LOOP,1),1001)
        assertFalse(wrong.second.accepted)
        val stop=V2Loops.reduce(s,root,V2Command(1,V2Op.STOP_AGENT_LOOP,1),1001).first
        assertEquals(V2LoopStatus.STOPPED,stop.loops.single{it.address==a1}.status)
        assertEquals(V2LoopStatus.RUNNING,stop.loops.single{it.address==root}.status)
        assertEquals(s.groups,stop.groups)
    }
    @Test fun inactiveTaskSkipsTickWithoutConsumingBudget(){
        val s=start(state(),a1)
        val stopped=s.withSlot("g",s.slot("g",1)!!.copy(state=V2TaskState.STOPPED))
        val t=V2Loops.tick(stopped,11_000)
        assertEquals(stopped,t)
        assertEquals(0,t.messages.size)
        assertEquals(0,t.loops.single().count)
        val resumed=t.withSlot("g",t.slot("g",1)!!.copy(state=V2TaskState.WORKING))
        assertEquals(1,V2Loops.tick(resumed,12_000).messages.size)
    }
    @Test fun staleEpochAndClosureCancelOnlyUnsentWake(){
        val s=V2Loops.tick(start(state(),a1),11_000)
        val closed=s.withSlot("g",s.slot("g",1)!!.copy(closeRequestedAt=11_001))
        val t=V2Loops.tick(closed,11_002)
        assertEquals(V2LoopStatus.STOPPED,t.loops.single().status)
        assertEquals(V2Delivery.CANCELLED,t.messages.single().state)
        assertEquals(closed.groups,t.groups)
        val sending=s.replace(s.messages.single().copy(state=V2Delivery.SENDING))
        val changed=sending.withSlot("g",sending.slot("g",1)!!.copy(epoch=2,conversation="new"))
        val u=V2Loops.tick(changed,11_002)
        assertEquals(V2Delivery.SENDING,u.messages.single().state)
        assertEquals(V2LoopStatus.STOPPED,u.loops.single().status)
    }
    @Test fun thirtyTurnsAndPersistedDueAt(){
        var s=start(state())
        var now=11_000L
        for(n in 1..30){
            s=V2Loops.tick(V2Codec.decode(V2Codec.encode(s)),now)
            val l=s.loops.single()
            s=confirm(s,l.pendingId,"turn$n")
            s=V2Loops.onReply(s,reply(root,n.toLong(),"turn$n"),now+100)
            now+=10_100
        }
        assertEquals(30,s.loops.single().count)
        assertEquals(V2LoopStatus.DONE,s.loops.single().status)
        assertEquals(30,V2Loops.tick(s,now).messages.size)
        assertFalse(V2Loops.reduce(s,root,V2Command(1,V2Op.LOOP_SET,0,seconds=10),now).second.accepted)
    }
    @Test fun durationLimitAndHalt(){
        val s=start(state())
        val halted=s.copy(halted=true)
        assertTrue(V2Loops.tick(halted,11_000).messages.isEmpty())
        assertEquals(V2LoopStatus.DONE,V2Loops.tick(s,1000+V2Loops.MAX_DURATION).loops.single().status)
    }
    @Test fun failedLoopDoesNotBlockAgentExceptUncertainSend(){
        val s=V2Loops.tick(start(state()),11_000)
        val m=s.messages.single()
        val fail=s.replace(m.copy(state=V2Delivery.FAILED,decisionRequired=true,issue="not sent"))
        val t=V2Loops.tick(fail,12_000)
        assertEquals(V2LoopStatus.ERROR,t.loops.single().status)
        assertFalse(t.messages.single().blocksLane())
        val uncertain=s.replace(m.copy(state=V2Delivery.FAILED,decisionRequired=true,uncertainUntil=99_000))
        assertTrue(V2Loops.tick(uncertain,12_000).messages.single().blocksLane())
    }
}
