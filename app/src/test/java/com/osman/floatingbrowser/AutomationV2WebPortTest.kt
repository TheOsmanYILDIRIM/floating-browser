package com.osman.floatingbrowser

import org.junit.Assert.*
import org.junit.Test

class AutomationV2WebPortTest {
    private val project="https://chatgpt.com/g/p/project"
    private val chat="https://chatgpt.com/g/p/c/root"
    private val root=V2Address("g",0,0,chat)
    private fun initial()=V2Snapshot(owner=V2Owner.V2,enabled=true,groups=listOf(V2Group.create("g",project,chat,1000)))
    private class Memory(var s:V2Snapshot):V2Persistence {
        override fun load()=s
        override fun compareAndSet(expectedRevision:Long,next:V2Snapshot):Boolean{
            if(s.revision!=expectedRevision)return false
            s=next;return true
        }
    }
    private class Surface(override val id:String,override var url:String):V2WebSurface {
        override var observation:V2ObservedPage?=null
        override var canWrite=true
        var sends=0
        var guard:(()->Boolean)?=null
        var callback:((Boolean)->Unit)?=null
        override fun send(url:String,text:String,guard:()->Boolean,done:(Boolean)->Unit){
            sends++;this.guard=guard;callback=done
        }
    }
    private fun page(url:String,id:String="",previous:String="",text:String="",at:Long=1000,
        reply:V2ObservedReply?=null)=V2ObservedPage(url,V2PageState.READY,"",id.isNotEmpty(),id,previous,text,false,reply,at)
    @Test fun onlyReservedWindowAndExactRouteAreEligible(){
        val disk=Memory(V2WindowBinding.reserve(initial(),root,"w"))
        val w=Surface("w",chat)
        val port=V2WebPort(V2Store(disk),{if(it=="w")w else null},{1000})
        assertEquals(V2PageState.BUSY,port.probe(root).state)
        w.observation=page(chat,"u1")
        assertEquals("u1",port.probe(root).lastUserTurn)
        w.url="https://chatgpt.com/g/p/c/other";w.observation=page(w.url,"u2")
        assertEquals(V2PageState.WRONG_CONVERSATION,port.probe(root).state)
        w.url=chat;w.observation=page(chat,"u1",at=-20_000)
        assertEquals(V2PageState.BUSY,port.probe(root).state)
    }
    @Test fun firstTaskUsesFreshHomeThenExactUserReceipt(){
        var s=V2Slots.assign(initial(),"g",1,"task",1000).first
        val a=V2Slots.address("g",s.slot("g",1)!!)
        s=V2WindowBinding.reserve(s,a,"child")
        val disk=Memory(s);val store=V2Store(disk)
        val w=Surface("child",project);w.observation=page(project)
        val port=V2WebPort(store,{if(it=="child")w else null},{1000})
        val sender=V2Sender(store,port,{1000},0)
        sender.pump(a)
        assertEquals(1,w.sends);assertTrue(w.guard!!())
        w.url="https://chatgpt.com/g/p/c/new-chat";w.observation=page(w.url,"first","","task")
        w.callback!!(true)
        assertEquals(V2Delivery.CONFIRMED,disk.s.messages.single().state)
        assertEquals(w.url,disk.s.slot("g",1)!!.conversation)
    }
    @Test fun callbackSuccessAloneIsUncertainAndWrongTextCannotConfirm(){
        val disk=Memory(V2WindowBinding.reserve(initial(),root,"w"))
        val store=V2Store(disk);store.enqueue(root,null,V2Kind.MESSAGE,"task",1000)
        val w=Surface("w",chat);w.observation=page(chat,"u1")
        val port=V2WebPort(store,{w},{1000});val sender=V2Sender(store,port,{1000},0)
        sender.pump(root);w.callback!!(true)
        assertEquals(V2Delivery.UNCERTAIN,disk.s.messages.single().state)
        w.observation=page(chat,"u2","u1","different")
        sender.pump(root);assertEquals(V2Delivery.UNCERTAIN,disk.s.messages.single().state)
        w.observation=page(chat,"u2","u1","task")
        sender.pump(root);assertEquals(V2Delivery.CONFIRMED,disk.s.messages.single().state)
        assertEquals(1,w.sends)
    }
    @Test fun baselineAndStableUserTurnPreventReplayAcrossRestore(){
        val base=V2WindowBinding.baseline(V2WindowBinding.reserve(initial(),root,"w"),root,"old")
        assertNull(V2WindowBinding.reply(base,root,page(chat,"old",reply=V2ObservedReply("x","old",false))))
        val next=page(chat,"new",previous="old",reply=V2ObservedReply("same","new",false))
        val t=V2WindowBinding.reply(base,root,next)!!
        val disk=Memory(base);val store=V2Store(disk)
        V2RuntimeCore(store,{1000}).onReply(t)
        disk.s=V2Codec.decode(V2Codec.encode(disk.s))
        assertNull(V2WindowBinding.reply(disk.s,root,next))
        val later=page(chat,"later",previous="new",reply=V2ObservedReply("same","later",false))
        assertEquals(2L,V2WindowBinding.reply(disk.s,root,later)!!.key.number)
    }
}
