package com.osman.floatingbrowser

import org.junit.Assert.*
import org.junit.Test

class AutomationV2AgentsTest {
    private val root=V2Address("g",0,0,"root")
    private fun state()=V2Snapshot(owner=V2Owner.V2,enabled=true,groups=listOf(V2Group.create("g","p","root",1000)))
    private fun cmd(s:V2Snapshot,source:V2Address,op:V2Op,n:Int?,text:String="",now:Long=1000):Pair<V2Snapshot,V2CommandReceipt> =
        V2Agents.reduce(s,source,V2Command(1,op,n,text),now)
    private fun ready(s:V2Snapshot,n:Int):V2Snapshot {
        val assigned=cmd(s,root,V2Op.ASSIGN,n,"task $n").first
        val a=V2Slots.address("g",assigned.slot("g",n)!!)
        val bound=V2Slots.bind(assigned,a,"p","chat$n",1001).first
        return V2Agents.reconcileAssignments(bound.copy(messages=bound.messages.map{m->
            if(m.target.slot==n&&m.kind==V2Kind.ASSIGNMENT)m.copy(state=V2Delivery.CONFIRMED)else m
        }),1002)
    }
    @Test fun resultAndOutboxAreAtomicAndClosePreservesResult(){
        val s=ready(state(),1)
        val a=V2Slots.address("g",s.slot("g",1)!!)
        val (done,r)=cmd(s,a,V2Op.DONE,1,"result")
        assertTrue(r.accepted)
        assertEquals("result",done.slot("g",1)!!.result)
        assertEquals(V2TaskState.DONE,done.slot("g",1)!!.state)
        val result=done.messages.last()
        assertEquals(V2Kind.RESULT,result.kind)
        assertTrue(done.eligible(result))
        val close=cmd(done,root,V2Op.CLOSE,1).first
        assertFalse(V2Slots.canClose(close,a))
        assertEquals(V2Delivery.QUEUED,close.messages.last().state)
        val sent=close.replace(result.copy(state=V2Delivery.CONFIRMED))
        assertTrue(V2Slots.canClose(sent,a))
        val released=V2Slots.release(sent,a,2000).first
        assertEquals(V2TaskState.EMPTY,released.slot("g",1)!!.state)
        assertEquals("result",released.archive.single().slot.result)
        assertEquals(V2TaskState.DONE,released.archive.single().slot.state)
    }
    @Test fun assignAndMessageUseOneFifoBeforeBinding(){
        val s=cmd(state(),root,V2Op.ASSIGN,1,"first").first
        val m=cmd(s,root,V2Op.MESSAGE,1,"second").first
        val a=V2Slots.address("g",m.slot("g",1)!!)
        val b=V2Slots.bind(m,a,"p","chat1",1001).first
        assertEquals(listOf(V2Kind.ASSIGNMENT,V2Kind.MESSAGE),b.messages.map{it.kind})
        assertTrue(b.messages.all{it.target.conversation=="chat1"})
        assertEquals(V2Kind.ASSIGNMENT,b.head(b.messages.last().target)!!.kind)
    }
    @Test fun failedResultQueueDoesNotFalselyFinish(){
        val s=ready(state(),1)
        val a=V2Slots.address("g",s.slot("g",1)!!)
        val full=s.copy(messages=s.messages+(1..128).map{V2Message("fill$it",it+100L,root,a,V2Kind.MESSAGE,"x")},nextSequence=300)
        val (next,r)=cmd(full,a,V2Op.DONE,1,"result")
        assertFalse(r.accepted)
        assertEquals(full,next)
    }
    @Test fun waitThenMessageResumesAndStopRevokesPendingTaskSends(){
        val s=ready(state(),1)
        val a=V2Slots.address("g",s.slot("g",1)!!)
        val w=cmd(s,a,V2Op.WAIT,1,"waiting").first
        assertEquals(V2TaskState.WAITING,w.slot("g",1)!!.state)
        val resumed=cmd(w,root,V2Op.MESSAGE,1,"continue").first
        assertEquals(V2TaskState.WORKING,resumed.slot("g",1)!!.state)
        val stop=cmd(resumed,root,V2Op.STOP_TASK,1).first
        assertEquals(V2TaskState.STOPPED,stop.slot("g",1)!!.state)
        assertEquals(V2Delivery.CANCELLED,stop.messages.last().state)
        assertFalse(cmd(stop,a,V2Op.DONE,1,"late").second.accepted)
    }
    @Test fun agentCannotAssignAndContextContainsAllFourSlots(){
        val s=ready(state(),1)
        val a=V2Slots.address("g",s.slot("g",1)!!)
        assertFalse(cmd(s,a,V2Op.ASSIGN,2,"bad").second.accepted)
        val context=V2Agents.context(s,a)
        assertTrue(context.contains("A1: ÇALIŞIYOR"))
        assertTrue(context.contains("A2: BOŞ"))
        assertTrue(context.contains("A3: BOŞ"))
        assertFalse(context.contains("chat1"))
    }
}
