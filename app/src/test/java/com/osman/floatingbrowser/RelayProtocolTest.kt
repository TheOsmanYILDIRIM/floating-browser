package com.osman.floatingbrowser

import org.junit.Assert.*
import org.junit.Test

class RelayProtocolTest {
    private fun frame(vararg requests:String)=listOf(RelayProtocol.BEGIN,*requests,RelayProtocol.END).joinToString("\n")
    @Test fun batchesPlanMessagesWaitAndLoop(){
        val batch=RelayProtocol.parse(frame("A1'e yeni sohbet aç ve şunu yapıştır: Bir","A2'ye yeni sohbet aç ve şunu yapıştır: İki","A1 ve A2 bitince cevaplarını bana ilet.","60 saniye sonra bana tekrar yaz."),false)!!
        assertEquals(listOf("PLAN","WAIT"),batch.commands.map{it.op})
        assertEquals(2,AgentTeamProtocol.plan(batch.commands.first())!!.size)
        assertEquals("WAKE:60",batch.loop)
        assertEquals("[FB_START:"+"a".repeat(32)+":WAKE:60]",RelayProtocol.canonical(batch,"a".repeat(32),null))
        val send=RelayProtocol.parse(frame("A1'e şunu yapıştır: Bir","A2'ye şunu yapıştır: İki"),false)!!
        assertEquals(listOf("A1","A2"),send.commands.map{AgentTeamProtocol.target(it)})
    }
    @Test fun passiveInventoryAndLoopUseOneSendPath(){
        val batch=RelayProtocol.parse(frame("Ajanların durumunu bildir.","10 saniye sonra bana tekrar yaz."),false)!!
        assertTrue(RelayProtocol.retainedInventoryBatch(batch,true,false,true))
        assertTrue(RelayProtocol.retainedInventoryBatch(batch,false,true,false))
        assertFalse(RelayProtocol.retainedInventoryBatch(batch,false,false,true))
        assertFalse(RelayProtocol.retainedInventoryBatch(batch,true,false,false))
        val mixed=RelayProtocol.parse(frame("A1'e şunu yapıştır: Test","Ajanların durumunu bildir.","10 saniye sonra bana tekrar yaz."),false)!!
        assertTrue(RelayProtocol.retainedInventoryBatch(mixed,true,false,true))
        val plan=RelayProtocol.parse(frame("A1'e yeni sohbet aç ve şunu yapıştır: Test","Ajanların durumunu bildir.","10 saniye sonra bana tekrar yaz."),false)!!
        assertFalse(RelayProtocol.retainedInventoryBatch(plan,true,false,true))
        val only=RelayProtocol.parse(frame("Ajanların durumunu bildir."),false)!!
        assertFalse(RelayProtocol.retainedInventoryBatch(only,true,false,true))
        assertTrue(RelayProtocol.retainedInventoryBatch(only,false,true,false))
    }
    @Test fun preservesAgentLaunchOptions(){
        val batch=RelayProtocol.parse(frame("A1'e yeni sohbet aç ve şunu yapıştır: Bir","A2'ye yeni sohbet aç, takip et ve şunu yapıştır: İki","A1'in görev başlığını belirle: Araştırmacı","A1'in kaynağını belirle: https://github.com/owner/repo","A2'nin önce bitmesini beklediği ajanlar: A1","A2'nin başlamasını geciktir: 30 saniye","A2'nin başlangıç düşünme düzeyini ayarla: high"),false)!!
        val plan=AgentTeamProtocol.plan(batch.commands.single())!!
        assertEquals("Araştırmacı",plan[0].role)
        assertEquals("https://github.com/owner/repo",plan[0].ref)
        assertEquals(setOf("A1"),plan[1].after)
        assertEquals(30,plan[1].delaySeconds)
        assertEquals("high",plan[1].reasoning)
        assertTrue(plan[1].allowLoop)
        assertNull(RelayProtocol.parse(frame("A1'e yeni sohbet aç ve şunu yapıştır: Bir","A1'in önce bitmesini beklediği ajanlar: A1"),false))
    }
    @Test fun rejectsNormalTextOldCommandsQuotesAndMalformedBatches(){
        assertNull(RelayProtocol.parse("A1'e şunu yapıştır: örnek",false))
        assertNull(RelayProtocol.parse("FB LOOP 60",false))
        assertNull(RelayProtocol.parse(frame("FB LOOP 60"),false))
        assertNull(RelayProtocol.parse(frame("A1'e şunu yapıştır: x","bilinmeyen"),false))
        assertNull(RelayProtocol.parse(frame("9 saniye sonra bana tekrar yaz."),false))
        assertNull(RelayProtocol.parse(frame("60 saniye sonra bana tekrar yaz.","Döngüyü durdur."),false))
        assertNull(RelayProtocol.parse(frame("A1'e şunu yapıştır: x"),true))
        assertNull(RelayProtocol.parse(frame("Sonucumu ana sohbete ilet: x","60 saniye sonra bana tekrar yaz."),true))
        assertNull(RelayProtocol.parse("```\n"+frame("60 saniye sonra bana tekrar yaz."),false))
    }
}
