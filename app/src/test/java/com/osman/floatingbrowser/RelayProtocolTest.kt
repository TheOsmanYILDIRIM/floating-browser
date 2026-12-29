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
    @Test fun planAndOptionsAreIndependentOfOtherRequestPositions(){
        val open1="A1'e yeni sohbet aç ve şunu yapıştır: Bir"
        val open2="A2'ye yeni sohbet aç, takip et ve şunu yapıştır: İki"
        val option="A2'nin önce bitmesini beklediği ajanlar: A1"
        val wait="A1 ve A2 bitince cevaplarını bana ilet."
        val inspect="Ajanların durumunu bildir."
        val wake="60 saniye sonra bana tekrar yaz."
        val expected=RelayProtocol.parse(frame(open1,open2,option,wait,inspect,wake),false)!!
        for(requests in listOf(
            arrayOf(wait,open1,inspect,option,open2,wake),
            arrayOf(option,wake,open1,wait,open2,inspect),
            arrayOf(open1,wait,open2,option,inspect,wake))){
            val batch=RelayProtocol.parse(frame(*requests),false)!!
            assertEquals(expected.commands.map{it.op},batch.commands.map{it.op})
            assertEquals(AgentTeamProtocol.plan(expected.commands.first()),AgentTeamProtocol.plan(batch.commands.first()))
            assertEquals(expected.loop,batch.loop)
        }
        assertNull(RelayProtocol.parse(frame(wait,option),false))
        assertNull(RelayProtocol.parse(frame(wait,open1,open1),false))
        assertNull(RelayProtocol.parse(frame(wait,open1,"A1'in önce bitmesini beklediği ajanlar: A1"),false))
        assertNull(RelayProtocol.parse(frame(wait,open1),true))
    }
    @Test fun wakeBatchKeepsEligibleSiblingsWithoutGrantingSetupAuthority(){
        val send="A1'e şunu yapıştır: Test"
        val inspect="Ajanların durumunu bildir."
        for(requests in listOf(arrayOf(send,inspect),arrayOf(inspect,send))){
            val commands=RelayProtocol.parse(frame(*requests),false)!!.commands
            assertTrue(RelayProtocol.wakeBatchEligible(commands){it.op=="INSPECT"})
            assertFalse(RelayProtocol.wakeBatchEligible(commands){false})
        }
        val plan=RelayProtocol.parse(frame("A1'e yeni sohbet aç ve şunu yapıştır: Test",inspect),false)!!.commands
        assertFalse(RelayProtocol.wakeBatchEligible(plan){true})
        for(op in listOf("DELETE","READY","HELP")){
            val commands=listOf(AgentTeamProtocol.Command(op,org.json.JSONObject()),
                AgentTeamProtocol.Command("INSPECT",org.json.JSONObject()))
            assertFalse(RelayProtocol.wakeBatchEligible(commands){true})
        }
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
    @Test fun acceptsOnlyEmptyMarkdownSeparatorsInsideExactEnvelope(){
        val body=listOf("Ajanların durumunu bildir.","60 saniye sonra bana tekrar yaz.")
        val expected=RelayProtocol.parse(frame(*body.toTypedArray()),false)!!
        val formatted=listOf(RelayProtocol.BEGIN,"",body[0],"",body[1],"",RelayProtocol.END).joinToString("\n")
        val result=RelayProtocol.parse(formatted,false)!!
        assertEquals(expected.commands.map{it.op},result.commands.map{it.op})
        assertEquals(expected.loop,result.loop)
        assertNull(RelayProtocol.parse(formatted.replace("\n\n","\n \n"),false))
        assertNull(RelayProtocol.parse(formatted.replace(body[0],"    "+body[0]),false))
        assertNull(RelayProtocol.parse(formatted.replace(body[0],"\u0060\u0060\u0060\n"+body[0]),false))
        assertNull(RelayProtocol.parse(formatted.replace(body[1],body[0]),false))
    }
    @Test fun terminalWorkerMayEndButNeverRescheduleItsLoop(){
        val done="Sonucumu ana sohbete ilet: doğrulandı"
        val stopped="Ana sohbete durduğumu söyle: durduruldu"
        val blocked="Ana sohbete ilerleyemediğimi söyle: engel"
        for(status in listOf(done,stopped,blocked)){
            for(end in listOf("Döngüyü tamamla.","Döngüyü durdur.")){
                val batch=RelayProtocol.parse(frame(status,end),true)!!
                assertEquals(1,batch.commands.size)
                assertTrue(batch.loop in setOf("DONE","STOP"))
            }
            assertNull(RelayProtocol.parse(frame(status,"60 saniye sonra bana tekrar yaz."),true))
            assertNull(RelayProtocol.parse(frame(status,"Yanıtımı bekle."),true))
        }
    }
    @Test fun flattenedFixedLoopCanBeRecoveredWithoutExecutingAmbiguousText(){
        val flat=RelayProtocol.BEGIN+" 60 saniye sonra bana tekrar yaz. "+RelayProtocol.END
        assertEquals("WAKE:60",RelayProtocol.parse(flat,false)!!.loop)
        assertEquals("WAKE:60",RelayProtocol.parse("Önceki iş sürüyor.\n"+flat,true)!!.loop)
        assertNull(RelayProtocol.parse("Örnek: "+flat,false))
        assertNull(RelayProtocol.parse("~~~\n"+flat,false))
        assertNull(RelayProtocol.parse(flat.replace("60 saniye","9 saniye"),false))
        assertNull(RelayProtocol.parse(flat.replace("60 saniye sonra bana tekrar yaz.","A1'e şunu yapıştır: x"),false))
        assertNull(RelayProtocol.parse(flat.replace("60 saniye sonra bana tekrar yaz.","60 saniye sonra bana tekrar yaz. Döngüyü durdur."),false))
    }
    @Test fun passiveRejectedAgentRequestDoesNotRaceLoopStart(){
        val batch=RelayProtocol.parse(frame("A1'e şunu yapıştır: Test","10 saniye sonra bana tekrar yaz."),false)!!
        assertTrue(RelayProtocol.retainedInventoryBatch(batch,true,false,true))
        assertFalse(RelayProtocol.retainedInventoryBatch(batch,false,false,true))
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
