package com.osman.floatingbrowser

import org.junit.Assert.*
import org.junit.Test

class AutomationV2SlotsTest {
    private val root=V2Address("g",0,0,"root")
    private fun initial()=V2Snapshot(owner=V2Owner.V2,enabled=true,
        groups=listOf(V2Group.create("g","project","root",1000)))
    private fun assign(s:V2Snapshot=initial(),now:Long=1000)=V2Slots.assign(s,"g",1,"task",now).also{assertEquals("",it.second)}.first
    private fun bind(s:V2Snapshot,chat:String="new",now:Long=1001)=V2Slots.bind(s,
        V2Slots.address("g",s.slot("g",1)!!),"project",chat,now).also{assertEquals("",it.second)}.first
    @Test fun assignmentIsDurableBeforeBindingAndNeverReusesOldChat(){
        val a=assign()
        val v=a.slot("g",1)!!
        assertEquals(V2TaskState.OPENING,v.state)
        assertTrue(V2Slots.isPending(v.conversation))
        assertEquals(V2Kind.ASSIGNMENT,a.messages.single().kind)
        assertEquals(a,V2Codec.decode(V2Codec.encode(a)))
        val b=bind(a)
        assertEquals("new",b.messages.single().target.conversation)
        assertEquals("task",b.messages.single().payload)
        assertNotEquals("",V2Slots.bind(a,V2Slots.address("g",v),"other","wrong",1001).second)
        assertNotEquals("",V2Slots.bind(a,V2Slots.address("g",v),"project","root",1001).second)
        assertNotEquals("",V2Slots.transition(b,V2Slots.address("g",b.slot("g",1)!!),V2TaskState.WORKING,"",1001).second)
    }
    @Test fun openingTimeoutAndLateCallback(){
        val a=assign()
        val b=V2Slots.expireOpenings(a,121000)
        assertEquals(V2TaskState.ERROR,b.slot("g",1)!!.state)
        assertEquals(V2Delivery.CANCELLED,b.messages.single().state)
        assertNotEquals("",V2Slots.bind(b,V2Slots.address("g",a.slot("g",1)!!),"project","late",121001).second)
    }
    @Test fun newEpochArchivesAndCloseDoesNotErase(){
        val a=bind(assign())
        val old=V2Slots.address("g",a.slot("g",1)!!)
        val stopped=V2Slots.transition(a,old,V2TaskState.STOPPED,"stop",2000).first
        val b=assign(stopped,3000)
        assertEquals(2L,b.slot("g",1)!!.epoch)
        assertFalse(b.current(old))
        assertEquals("task",b.archive.single().slot.task)
        assertEquals(V2Delivery.CANCELLED,b.messages.first().state)
        val closed=V2Slots.release(b,V2Slots.address("g",b.slot("g",1)!!),4000).first
        assertEquals(V2TaskState.EMPTY,closed.slot("g",1)!!.state)
        assertEquals(2,closed.archive.size)
        val c=assign(closed,5000)
        assertEquals(3L,c.slot("g",1)!!.epoch)
        val stop=V2Slots.transition(c,V2Slots.address("g",c.slot("g",1)!!),V2TaskState.STOPPED,"",6000).first
        assertNotEquals("",V2Slots.assign(stop,"g",1,"fourth",7000).second)
    }
    @Test fun unresolvedIntentBlocksReuseAndClose(){
        val a=bind(assign())
        val b=a.copy(messages=a.messages.map{it.copy(state=V2Delivery.UNCERTAIN)})
        val v=V2Slots.address("g",b.slot("g",1)!!)
        assertNotEquals("",V2Slots.release(b,v,2000).second)
        val stopped=V2Slots.transition(b,v,V2TaskState.STOPPED,"",2000).first
        assertNotEquals("",V2Slots.assign(stopped,"g",1,"other",3000).second)
    }
    @Test fun parserIsRoleBoundAndInvalidLineIsIsolated(){
        val t="**İSTEKLER**\n[A1 GÖREV] task\n[A2 WHAT]\n[LOOP 30]\nİSTEKLER SONU"
        val p=V2Parser.parse(t,0)
        assertEquals(V2Op.ASSIGN,p[0].command!!.op)
        assertNull(p[1].command)
        assertEquals(V2Op.LOOP_SET,p[2].command!!.op)
        val worker=V2Parser.parse(t,1)
        assertNull(worker[0].command)
        assertEquals(1,worker[2].command!!.target)
        assertEquals(V2Op.REPORT,V2Parser.parse("ISTEKLER\n[0 MESAJ] ok\nISTEKLER SONU",2).single().command!!.op)
        assertNull(V2Parser.parse("ISTEKLER\n[OKU 4 51]\nISTEKLER SONU",0).single().command)
    }
    @Test fun examplesAndAmbiguousEnvelopesNeverExecute(){
        val cmds="İSTEKLER\n[A1 GÖREV] bad\nİSTEKLER SONU"
        for(t in listOf("~~~\n"+cmds,"~~~\n"+cmds+"\n~~~","> "+cmds.replace("\n","\n> "),
            cmds+"\n"+cmds,"İSTEKLER\n~~~\n[A1 GÖREV] bad\n~~~\nİSTEKLER SONU",
            "İSTEKLER\n    [A1 GÖREV] bad\nİSTEKLER SONU","[A1 GÖREV] bad")){
            assertTrue(t,V2Parser.parse(t,0).none{it.command!=null})
        }
    }
    @Test fun durableTurnDedupUsesOrdinalNotContent(){
        var state=initial()
        val store=V2Store(object:V2Persistence{
            override fun load()=V2Codec.decode(V2Codec.encode(state))
            override fun compareAndSet(expectedRevision:Long,next:V2Snapshot):Boolean{
                if(state.revision!=expectedRevision)return false
                state=next;return true
            }
        })
        var reductions=0
        val apply:(V2Snapshot,V2Address,V2Command)->Pair<V2Snapshot,V2CommandReceipt> = {s,_,cmd->
            reductions++;s to V2CommandReceipt(cmd.line,true,"ok")
        }
        val text="ISTEKLER\n[LOOP 30]\nISTEKLER SONU"
        val t=V2AssistantTurn(V2TurnKey(root,1),true,text)
        store.process(t,apply)
        store.process(t.copy(text="ISTEKLER\n[LOOP DUR]\nISTEKLER SONU"),apply)
        assertEquals(1,reductions)
        store.process(t.copy(key=V2TurnKey(root,2)),apply)
        assertEquals(2,reductions)
        store.process(t.copy(key=V2TurnKey(root,3),completed=false),apply)
        assertEquals(2,reductions)
        assertEquals(2,state.processed.size)
    }
}
