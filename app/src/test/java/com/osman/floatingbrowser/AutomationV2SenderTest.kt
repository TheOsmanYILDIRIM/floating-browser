package com.osman.floatingbrowser

import org.junit.Assert.*
import org.junit.Test

class AutomationV2SenderTest {
    private class Memory(initial:V2Snapshot):V2Persistence {
        private var body=V2Codec.encode(initial)
        var failWrite=false
        override fun load()=V2Codec.decode(body)
        override fun compareAndSet(expectedRevision:Long,next:V2Snapshot):Boolean {
            if(failWrite)error("disk full")
            if(load().revision!=expectedRevision)return false
            body=V2Codec.encode(next)
            return true
        }
    }
    private class Fixture {
        var now=1000L
        val root=V2Address("g",0,0,"root")
        val a1=V2Address("g",1,1,"a1")
        val a2=V2Address("g",2,1,"a2")
        val initial=V2Group.create("g","project","root",now).let{g->g.copy(slots=g.slots.map{
            when(it.number){
                1->it.copy(epoch=1,conversation="a1",state=V2TaskState.WORKING,task="İncele")
                2->it.copy(epoch=1,conversation="a2",state=V2TaskState.WORKING)
                else->it
            }
        })}
        val disk=Memory(V2Snapshot(owner=V2Owner.V2,enabled=true,groups=listOf(initial)))
        val store=V2Store(disk)
        val probes=mutableMapOf<V2Address,V2Probe>()
        val attempts=mutableListOf<V2Attempt>()
        val guards=mutableListOf<()->Boolean>()
        val callbacks=mutableListOf<(V2SendOutcome)->Unit>()
        var proof:V2Evidence?=null
        val port=object:V2BrowserPort{
            override fun probe(target:V2Address)=probes[target]?:V2Probe(V2PageState.READY,target.conversation)
            override fun submit(attempt:V2Attempt,stillCurrent:()->Boolean,complete:(V2SendOutcome)->Unit){
                val durable=disk.load().messages.single{it.id==attempt.id}
                assertEquals(V2Delivery.SENDING,durable.state)
                assertEquals(attempt.number,durable.attempts)
                attempts.add(attempt);guards.add(stillCurrent);callbacks.add(complete)
            }
            override fun findEvidence(attempt:V2Attempt)=proof
        }
        fun sender(spacing:Long=0)=V2Sender(store,port,{now},spacing)
        fun queue(target:V2Address=a1,text:String="test",id:String="m",source:V2Address?=root)=
            store.enqueue(target,source,V2Kind.MESSAGE,text,now,id)
        fun msg(id:String="m")=store.read().messages.single{it.id==id}
        fun evidence(index:Int=0,turn:String="turn-1"):V2Evidence {
            val m=attempts[index].message
            return V2Evidence(m.target.conversation,m.baseline,turn,m.payload)
        }
        fun confirm(index:Int=0,turn:String="turn-1")=callbacks[index](V2SendOutcome.Confirmed(evidence(index,turn)))
    }

    @Test fun initialSlotsAndCodecAreStable(){
        val g=V2Group.create("g","p","root",42)
        assertEquals(listOf(0,1,2,3),g.slots.map{it.number})
        assertTrue(g.slots.drop(1).all{it.state==V2TaskState.EMPTY})
        assertFalse(V2Snapshot().maySend())
        val f=Fixture();f.queue(text="Türkçe\n🚀")
        val before=f.store.read()
        assertEquals(before,V2Codec.decode(V2Codec.encode(before)))
        assertThrows(IllegalArgumentException::class.java){V2Codec.decode(V2Codec.encode(before).replace("\"schema\":2","\"schema\":99"))}
    }
    @Test fun intentBeforeSubmitAndFifo(){
        val f=Fixture();val s=f.sender()
        f.queue();f.queue(id="second")
        s.pump(f.a1);s.pump(f.a1)
        assertEquals(1,f.attempts.size)
        assertTrue(f.guards[0]())
        f.confirm()
        assertEquals(V2Delivery.CONFIRMED,f.msg().state)
        f.probes[f.a1]=V2Probe(V2PageState.READY,"a1","turn-1")
        s.pump(f.a1)
        assertEquals("second",f.attempts.last().id)
        f.confirm(1,"turn-2")
        assertEquals(V2Delivery.CONFIRMED,f.msg("second").state)
    }
    @Test fun identicalPayloadsNeedDistinctEvidence(){
        val f=Fixture();val s=f.sender()
        f.queue();f.queue(id="second")
        s.pump(f.a1);f.confirm()
        // Simulate an erroneously stale probe. The old proof cannot confirm another send.
        s.pump(f.a1);f.confirm(1)
        assertEquals(V2Delivery.UNCERTAIN,f.msg("second").state)
        f.proof=f.evidence(1)
        s.pump(f.a1)
        assertEquals(V2Delivery.UNCERTAIN,f.msg("second").state)
    }
    @Test fun duplicateInternalIdDoesNotQueueTwice(){
        val f=Fixture();f.queue();f.queue()
        assertEquals(1,f.store.read().messages.size)
        assertThrows(IllegalArgumentException::class.java){f.queue(text="different")}
    }
    @Test fun crashAfterIntentDoesNotReplayAndHistoryCanConfirm(){
        val f=Fixture();val s=f.sender()
        f.queue();s.pump(f.a1)
        val restarted=f.sender();restarted.recoverAfterRestart()
        assertEquals(V2Delivery.UNCERTAIN,f.msg().state)
        assertFalse(f.guards[0]())
        restarted.pump(f.a1)
        assertEquals(1,f.attempts.size)
        f.proof=f.evidence()
        restarted.pump(f.a1)
        assertEquals(V2Delivery.CONFIRMED,f.msg().state)
    }
    @Test fun uncertainExpiryBlocksOnlyItsLaneAndNeverResends(){
        val f=Fixture();val s=f.sender()
        f.queue();f.queue(id="next");f.queue(f.a2,id="other")
        s.pump(f.a1)
        f.callbacks[0](V2SendOutcome.Uncertain("lost callback"))
        s.pump(f.a2);f.confirm(1,"other-turn")
        assertEquals(V2Delivery.CONFIRMED,f.msg("other").state)
        f.now+=V2Sender.RECONCILE_TIMEOUT
        s.pump(f.a1);s.pump(f.a1)
        assertEquals(V2Delivery.FAILED,f.msg().state)
        assertTrue(f.msg().decisionRequired)
        assertEquals(2,f.attempts.size)
        assertTrue(s.skip("m"))
        s.pump(f.a1)
        assertEquals("next",f.attempts.last().id)
        assertEquals(1,f.attempts.count{it.id=="m"})
    }
    @Test fun definiteFailureRetriesTwiceAndOldCallbackIsIgnored(){
        val f=Fixture();val s=f.sender()
        f.queue();s.pump(f.a1)
        f.callbacks[0](V2SendOutcome.NotSent("button absent"))
        f.now+=1999;s.pump(f.a1)
        assertEquals(1,f.attempts.size)
        f.now++;s.pump(f.a1)
        f.confirm(0)
        assertEquals(V2Delivery.SENDING,f.msg().state)
        f.callbacks[1](V2SendOutcome.NotSent("button absent"))
        f.now+=5000;s.pump(f.a1)
        f.callbacks[2](V2SendOutcome.NotSent("button absent"))
        assertEquals(V2Delivery.FAILED,f.msg().state)
        assertEquals(3,f.msg().attempts)
        f.now+=10000;s.pump(f.a1)
        assertEquals(3,f.attempts.size)
    }
    @Test fun wrongConversationAndUserDraftNeverTriggerSend(){
        val f=Fixture();val s=f.sender()
        f.queue();f.probes[f.a1]=V2Probe(V2PageState.READY,"wrong")
        s.pump(f.a1);assertEquals("WRONG_CONVERSATION",f.msg().issue)
        f.probes[f.a1]=V2Probe(V2PageState.DRAFT,"a1")
        s.pump(f.a1);assertEquals("DRAFT",f.msg().issue)
        f.now+=V2Sender.TECHNICAL_WAIT;s.pump(f.a1)
        assertEquals(V2Delivery.FAILED,f.msg().state)
        assertTrue(f.attempts.isEmpty())
    }
    @Test fun persistentWriteFailurePreventsExternalEffect(){
        val f=Fixture();val s=f.sender()
        f.queue();f.disk.failWrite=true
        assertThrows(IllegalStateException::class.java){s.pump(f.a1)}
        assertTrue(f.attempts.isEmpty())
        assertEquals(V2Delivery.QUEUED,f.msg().state)
    }
    @Test fun staleEpochCannotSendAndHaltRevokesGuard(){
        val f=Fixture();val s=f.sender()
        f.queue();s.pump(f.a1)
        f.store.halt()
        assertFalse(f.guards[0]())
        f.callbacks[0](V2SendOutcome.NotSent("halted"))
        f.store.edit{state->state.copy(halted=false,groups=state.groups.map{g->g.copy(slots=g.slots.map{
            if(it.number==1)it.copy(epoch=2,conversation="new")else it
        })}) to Unit}
        f.now+=3000;s.pump(f.a1)
        assertEquals(V2Delivery.CANCELLED,f.msg().state)
        assertEquals(1,f.attempts.size)
    }
    @Test fun timeoutAndWrongReceiptNeverAutoRetry(){
        val f=Fixture();val s=f.sender()
        f.queue();s.pump(f.a1)
        f.callbacks[0](V2SendOutcome.Confirmed(f.evidence().copy(previousUserTurn="wrong")))
        assertEquals(V2Delivery.UNCERTAIN,f.msg().state)
        s.pump(f.a1);assertEquals(1,f.attempts.size)
        val other=Fixture();val os=other.sender()
        other.queue();os.pump(other.a1)
        other.now+=V2Sender.ATTEMPT_TIMEOUT;os.pump(other.a1)
        assertEquals(V2Delivery.UNCERTAIN,other.msg().state)
    }
    @Test fun globalReservationSpacingAndOwnerAreEnforced(){
        val f=Fixture();val s=f.sender(1500)
        f.queue();f.queue(f.a2,id="other")
        s.pump(f.a1);s.pump(f.a2)
        assertEquals(1,f.attempts.size)
        f.now+=1500;s.pump(f.a2)
        assertEquals(2,f.attempts.size)
        f.store.edit{it.copy(owner=V2Owner.LEGACY) to Unit}
        assertFalse(f.guards[1]())
    }
    @Test fun firstTaskUsesFreshProjectAndBindsOnlyOnExactReceipt(){
        val f=Fixture()
        val project="https://chatgpt.com/g/project-x/project"
        val rootUrl="https://chatgpt.com/g/project-x/c/root"
        val root=V2Address("fresh",0,0,rootUrl)
        f.store.addGroup(V2Group.create("fresh",project,rootUrl,f.now))
        f.store.edit{s->V2Slots.assign(s,"fresh",1,"first task",f.now).first to Unit}
        val a=V2Slots.address("fresh",f.store.read().slot("fresh",1)!!)
        val sender=V2Sender(f.store,f.port,{f.now},0){_,m->m.payload+"\ncontext"}
        sender.pump(a)
        assertTrue(f.attempts.isEmpty())
        f.probes[a]=V2Probe(V2PageState.READY,a.conversation,freshProject=project)
        sender.pump(a)
        val attempt=f.attempts.single()
        assertEquals("first task\ncontext",attempt.message.sentText())
        val url="https://chatgpt.com/g/project-x/c/created"
        f.callbacks.single()(V2SendOutcome.Confirmed(V2Evidence(url,"","first-turn",attempt.message.sentText())))
        val state=f.store.read()
        assertEquals(url,state.slot("fresh",1)!!.conversation)
        assertEquals(V2Delivery.CONFIRMED,state.messages.single().state)
        assertEquals(url,state.messages.single().target.conversation)
        assertEquals(state,V2Codec.decode(V2Codec.encode(state)))
        assertEquals(root,state.messages.single().source)
    }
    @Test fun firstTaskWrongProjectNeverBindsOrRetries(){
        val f=Fixture()
        val project="https://chatgpt.com/g/project-x/project"
        val rootUrl="https://chatgpt.com/g/project-x/c/root"
        f.store.addGroup(V2Group.create("fresh",project,rootUrl,f.now))
        f.store.edit{s->V2Slots.assign(s,"fresh",1,"first task",f.now).first to Unit}
        val a=V2Slots.address("fresh",f.store.read().slot("fresh",1)!!)
        f.probes[a]=V2Probe(V2PageState.READY,a.conversation,freshProject=project)
        val sender=f.sender()
        sender.pump(a)
        f.callbacks.single()(V2SendOutcome.Confirmed(V2Evidence("https://chatgpt.com/g/other/c/chat","","turn","first task")))
        assertEquals(a.conversation,f.store.read().slot("fresh",1)!!.conversation)
        assertEquals(V2Delivery.UNCERTAIN,f.store.read().messages.single().state)
        sender.pump(a)
        assertEquals(1,f.attempts.size)
    }

}
