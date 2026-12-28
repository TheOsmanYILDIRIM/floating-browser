package com.osman.floatingbrowser

import org.junit.Assert.*
import org.junit.Test

/** Runs the same Android runtime driver against an owned, deterministic browser surface. */
class AutomationV2RuntimeTest {
    private val project="https://chatgpt.com/g/p/project"
    private val rootUrl="https://chatgpt.com/g/p/c/root"
    private class Disk(var state:V2Snapshot=V2Snapshot()):V2Persistence{
        override fun load()=V2Codec.decode(V2Codec.encode(state))
        override fun compareAndSet(expectedRevision:Long,next:V2Snapshot):Boolean{
            if(state.revision!=expectedRevision)return false
            state=next;return true
        }
    }
    private class Tab(override val id:String,override var url:String,var now:Long):V2WebSurface{
        override var canWrite=true
        override var observation:V2ObservedPage?=null
        var sends=0
        val texts=mutableListOf<String>()
        fun page(user:String="",previous:String="",text:String="",answer:String?=null){
            observation=V2ObservedPage(url,V2PageState.READY,"",user.isNotEmpty(),user,previous,text,false,
                answer?.let{V2ObservedReply(it,user,false)},now,true)
        }
        override fun send(url:String,text:String,guard:()->Boolean,done:(Boolean)->Unit){
            assertTrue(guard())
            assertEquals(this.url,url)
            val previous=observation?.lastUserTurn.orEmpty()
            sends++;texts.add(text)
            if(this.url.endsWith("/project"))this.url=this.url.removeSuffix("/project")+"/c/"+id
            val user=id+"-u"+sends
            page(user,previous,text,"")
            done(true)
        }
        fun answer(text:String){
            val o=observation!!
            page(o.lastUserTurn,o.previousUserTurn,o.lastUserText,text)
        }
    }
    @Test fun independentLoopAndAgentResultsReachCoordinatorInFifo(){
        val disk=Disk()
        val store=V2Store(disk)
        var now=1000L
        val root=Tab("root",rootUrl,now).also{it.page("baseline")}
        val tabs=linkedMapOf(root.id to root)
        val notices=mutableListOf<String>()
        val rt=V2AndroidRuntime(store,{now},{tabs[it]},{id,url,_,_->
            tabs[id]=Tab(id,url,now).also{it.page()};true
        },{id,_->tabs.remove(id);true},{notices.add(it)},{_,m->m.payload})
        assertTrue(rt.enable(root.id,root.url,root.observation!!))
        root.page("manual-1","baseline","start","ISTEKLER\n[A1 GÖREV] task 1\n[A2 GÖREV] task 2\n[LOOP 10]\nISTEKLER SONU")
        rt.tick()
        fun advance(ms:Long=2000){
            now+=ms
            tabs.values.forEach{w->w.now=now;w.observation=w.observation?.copy(observedAt=now)}
            rt.tick()
        }
        advance();advance();advance()
        val a1=disk.state.groups.single().slots[1]
        val a2=disk.state.groups.single().slots[2]
        assertEquals(V2TaskState.WORKING,a1.state)
        assertEquals(V2TaskState.WORKING,a2.state)
        val t1=tabs.getValue(a1.windowId);val t2=tabs.getValue(a2.windowId)
        assertEquals(1,t1.sends);assertEquals(1,t2.sends)
        // Responses to assignments arrive after delivery proof. Start independent
        // loops and then report completion on later genuine user turns.
        t1.page("a1-manual",t1.observation!!.lastUserTurn,"finish","ISTEKLER\n[DURUM TAMAM] one\nISTEKLER SONU")
        t2.page("a2-manual",t2.observation!!.lastUserTurn,"finish","ISTEKLER\n[DURUM TAMAM] two\nISTEKLER SONU")
        advance();advance();advance();advance()
        assertEquals(V2TaskState.DONE,disk.state.groups.single().slots[1].state)
        assertEquals(V2TaskState.DONE,disk.state.groups.single().slots[2].state)
        val results=disk.state.messages.filter{it.kind==V2Kind.RESULT}
        assertEquals(2,results.size)
        assertTrue("result delivery states: "+results.map{it.state to it.issue},results.all{it.state==V2Delivery.CONFIRMED})
        val wake="Otomatik takip zamanı geldi. Mevcut işi kontrol et; tamamlandıysa yeni iş başlatma."
        val expectedResults=listOf("A1 tamamlandı:\none","A2 tamamlandı:\ntwo")
        assertEquals(expectedResults,results.sortedBy{it.sequence}.map{it.sentText()})
        assertEquals("exact physical FIFO sends, including first wake",expectedResults+listOf(wake),root.texts)
        assertEquals(1,disk.state.loops.single().count)
        advance(12000)
        assertEquals(2,disk.state.loops.single().count)
        assertEquals("exact physical FIFO sends, including second wake",expectedResults+listOf(wake,wake),root.texts)
        val rootRecords=disk.state.messages.filter{it.target.slot==0}.sortedBy{it.sequence}
        assertEquals(listOf(V2Kind.RESULT,V2Kind.RESULT,V2Kind.LOOP,V2Kind.LOOP),rootRecords.map{it.kind})
        assertTrue(rootRecords.all{it.state==V2Delivery.CONFIRMED})
        assertEquals(root.texts,rootRecords.map{it.sentText()})
        assertEquals(1,t1.sends);assertEquals(1,t2.sends)
    }
}
