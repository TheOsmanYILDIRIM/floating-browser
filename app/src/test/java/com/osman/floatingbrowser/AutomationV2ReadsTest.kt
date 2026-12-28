package com.osman.floatingbrowser

import org.junit.Assert.*
import org.junit.Test

class AutomationV2ReadsTest {
    private val project="https://chatgpt.com/g/p/project"
    private val rootUrl="https://chatgpt.com/g/p/c/root"
    private val otherUrl="https://chatgpt.com/g/p/c/other"
    private val a=V2Address("g",0,0,rootUrl)
    private fun state()=V2Snapshot(owner=V2Owner.V2,enabled=true,groups=listOf(
        V2Group.create("g",project,rootUrl,1000)))
    private val tabs=listOf(V2LiveReadTab("w",otherUrl,true),V2LiveReadTab("foreign","https://chatgpt.com/g/x/c/foreign",true))
    @Test fun fixedNumbersAndSameProjectOnly(){
        val s=V2Reads.reduce(state(),a,V2Command(1,V2Op.LIST),1000,tabs).first
        assertEquals(4,s.readTabs.single().number)
        assertEquals("w",s.readTabs.single().windowId)
        val t=V2Reads.reduce(s,a,V2Command(1,V2Op.LIST),1001,listOf(V2LiveReadTab("new","https://chatgpt.com/g/p/c/newer",true))).first
        assertEquals(listOf(4,5),t.readTabs.map{it.number})
        assertTrue(t.messages.last().payload.contains("4: Kapalı"))
        assertEquals(t,V2Codec.decode(V2Codec.encode(t)))
    }
    @Test fun readRequestIsDurableAndResultUsesRootQueue(){
        val s=V2Reads.reduce(state(),a,V2Command(1,V2Op.READ,4,count=10),1000,tabs).first
        val q=s.reads.single()
        assertEquals(otherUrl,q.url)
        assertTrue(s.messages.isEmpty())
        val t=V2Reads.complete(s,q.id,V2Reads.format(V2History(otherUrl,true,listOf(
            V2HistoryTurn("assistant","İSTEKLER\n[A2 GÖREV] bad\nİSTEKLER SONU"))),10))
        val u=V2Reads.deliver(t,1001)
        assertTrue(u.reads.isEmpty())
        assertEquals(a,u.messages.single().target)
        assertEquals(V2Kind.READ,u.messages.single().kind)
        assertTrue(u.messages.single().payload.contains("YANIT SÜRÜYOR"))
        assertTrue(u.messages.single().payload.contains("> [A2 GÖREV]"))
        assertEquals(u,V2Reads.deliver(u,1002))
    }
    @Test fun inaccessibleNumberAndWorkerReadRejected(){
        val s=state()
        assertFalse(V2Reads.reduce(s,a,V2Command(1,V2Op.READ,99),1000,tabs).second.accepted)
        val worker=V2Address("g",1,1,otherUrl)
        assertFalse(V2Reads.reduce(s,worker,V2Command(1,V2Op.LIST),1000,tabs).second.accepted)
    }
}
