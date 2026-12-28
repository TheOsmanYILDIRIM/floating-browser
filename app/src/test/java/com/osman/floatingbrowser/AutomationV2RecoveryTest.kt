package com.osman.floatingbrowser

import org.junit.Assert.*
import org.junit.Test

class AutomationV2RecoveryTest {
    private val root=V2Address("g",0,0,"root")
    private val a=V2Address("g",1,1,"chat")
    private fun state():V2Snapshot {
        val g=V2Group.create("g","p","root",1000).let{g->g.copy(slots=g.slots.map{
            if(it.number==1)it.copy(epoch=1,conversation="chat",state=V2TaskState.WORKING,
                task="original",lastReply="checkpoint",windowId="old",assignedAt=1000)else it
        })}
        return V2Snapshot(owner=V2Owner.V2,enabled=true,groups=listOf(g))
    }
    @Test fun handoffPreservesTaskAndUnsentMessagesWithNewRoute(){
        val s=state().copy(nextSequence=2,messages=listOf(V2Message("m",1,a,root,V2Kind.MESSAGE,"next")))
        val (t,error)=V2Slots.handoff(s,a,2000)
        assertEquals("",error)
        assertEquals("original",t.slot("g",1)!!.task)
        assertEquals(2L,t.slot("g",1)!!.epoch)
        assertFalse(t.current(a))
        assertEquals("checkpoint",t.archive.single().slot.lastReply)
        assertEquals(V2Delivery.CANCELLED,t.messages.first().state)
        assertEquals(V2Kind.ASSIGNMENT,t.messages[1].kind)
        assertTrue(t.messages[1].payload.contains("checkpoint"))
        assertEquals("next",t.messages[2].payload)
        assertEquals(t,V2Codec.decode(V2Codec.encode(t)))
    }
    @Test fun unresolvedSendAndRepeatedHandoffAreRejected(){
        val s=state()
        val uncertain=s.copy(nextSequence=2,messages=listOf(V2Message("m",1,a,root,V2Kind.MESSAGE,"next",V2Delivery.UNCERTAIN)))
        assertNotEquals("",V2Slots.handoff(uncertain,a,2000).second)
        val used=s.withSlot("g",s.slot("g",1)!!.copy(handoffs=1))
        assertNotEquals("",V2Slots.handoff(used,a,2000).second)
    }
}
