package com.osman.floatingbrowser

import org.junit.Assert.*
import org.junit.Test

class OrchestratorProtocolTest {
    private val root="https://chatgpt.com/g/g-p-test/c/root"
    private val project="https://chatgpt.com/g/g-p-test/project"
    private val a=OrchestratorProtocol.Assignment("A1","https://github.com/owner/repo/issues/1")
    private val b=OrchestratorProtocol.Assignment("A2","https://github.com/owner/repo/blob/main/tasks/2.md")
    private fun frame(vararg lines:String)=listOf(OrchestratorProtocol.BEGIN,*lines,OrchestratorProtocol.END).joinToString("\n\n")

    @Test fun parsesOnlyProjectReferencesInACompleteFinalFrame(){
        val plan=frame("A1'e şu görevi ver: "+a.reference,"A2'ye şu görevi ver: "+b.reference)
        assertEquals(listOf(a,b),OrchestratorProtocol.parse(plan))
        assertEquals(listOf(a),OrchestratorProtocol.parse(frame("A1'e şu görevi ver: "+a.reference).replace("\n\n"," ")))
        assertNull(OrchestratorProtocol.parse(plan+"\nprose"))
        assertNull(OrchestratorProtocol.parse("~~~\n"+plan))
        assertNull(OrchestratorProtocol.parse(frame("A1'e şu görevi ver: "+a.reference,"A1'e şu görevi ver: "+b.reference)))
        assertNull(OrchestratorProtocol.parse(frame("A1'e şu görevi ver: "+a.reference,"A2'ye şu görevi ver: "+a.reference)))
        assertNull(OrchestratorProtocol.parse(frame("A1'e şu görevi ver: "+a.reference,"A2'ye şu görevi ver: https://github.com/OWNER/Repo/issues/1")))
        assertNotNull(OrchestratorProtocol.parse(frame("A1'e şu görevi ver: https://github.com/owner/repo/blob/main/Task.md","A2'ye şu görevi ver: https://github.com/OWNER/Repo/blob/main/task.md")))
        assertNull(OrchestratorProtocol.parse(frame("A1'e şu görevi ver: https://github.com/owner/repo/issues/1","A2'ye şu görevi ver: https://github.com/owner/foreign/issues/2")))
        assertNull(OrchestratorProtocol.parse(frame("A1'e şu görevi ver: https://github.com/TheOsmanYILDIRIM/agy-vault/issues/1")))
        assertNull(OrchestratorProtocol.parse(frame("A1'e şu görevi ver: https://github.com.evil.test/owner/repo/issues/1")))
        assertNull(OrchestratorProtocol.parse(frame("A1'e şu görevi ver: https://github.com/owner/repo/issues/1?x=2")))
        assertNull(OrchestratorProtocol.parse(frame("A1'e şu görevi ver: https://github.com/owner/repo/blob/main/../task.md")))
    }

    @Test fun rolesAndMessagesAreNaturalAndReferenceOnly(){
        val msg=OrchestratorProtocol.assignmentMessage(a)
        assertTrue(msg.contains(a.reference))
        assertTrue(msg.contains(OrchestratorProtocol.RULES))
        assertFalse(msg.contains("[FB_"))
        assertEquals(1,Regex(Regex.escape(a.reference)).findAll(msg).count())
        assertEquals(1,Regex(Regex.escape(OrchestratorProtocol.RULES)).findAll(msg).count())
        assertFalse(OrchestratorProtocol.rolePrompt("0").contains("A1'e"))
        assertEquals("A1 ve A2 görevlerini tamamladı. Proje reposundaki sonuçları kontrol et.",OrchestratorProtocol.completionMessage(listOf("A1","A2")))
    }

    @Test fun deliveryIsNotAnExampleOrAProgressReport(){
        assertTrue(OrchestratorProtocol.workerDone("Kanıtlar kaydedildi.\n\nGörevimi tamamladım."))
        assertFalse(OrchestratorProtocol.workerDone("Görevimi tamamladım.\nFakat testler sürüyor."))
        assertFalse(OrchestratorProtocol.workerDone("~~~\nGörevimi tamamladım."))
        assertFalse(OrchestratorProtocol.workerDone("> Görevimi tamamladım."))
        val terminal="Görevimi tamamladım.\n\n"+RelayProtocol.BEGIN+"\nDöngüyü tamamla.\n"+RelayProtocol.END
        assertTrue(OrchestratorProtocol.workerDone(terminal))
        assertFalse(OrchestratorProtocol.workerDone(terminal.replace("Döngüyü tamamla.","10 saniye sonra bana tekrar yaz.")))
    }

    @Test fun freshUnrelatedTurnCannotEstablishOrDeliverAnAssignment(){
        for(state in listOf(AgentWork.OPENING,AgentWork.BLOCKED,AgentWork.WORKING,AgentWork.HANDSHAKE)){
            val w=OrchestratorWorker(a,baseline="old",baselineKnown=true,state=state)
            assertFalse(w.acceptsDelivery("unrelated",false,true))
            assertFalse(w.acceptsDelivery("old",true,true))
            assertEquals("",w.bindAssignment("unrelated",false).assignmentTurn)
            assertTrue(w.acceptsDelivery("assigned",true,true))
            val bound=w.bindAssignment("assigned",true)
            assertEquals("assigned",bound.assignmentTurn)
            assertTrue(bound.acceptsDelivery("assigned",false,false))
            assertTrue(bound.acceptsDelivery("continuation",false,true))
            assertFalse(bound.acceptsDelivery("old",false,true))
        }
    }
    @Test fun manualStartedBindsOnlyTheCurrentNewTurnWithoutCompletingOrReplaying(){
        val chat="https://chatgpt.com/g/g-p-test/c/child"
        val w=OrchestratorWorker(a,tab="tab1",boundUrl=chat,baseline="old",baselineKnown=true,state=AgentWork.BLOCKED)
        val recovered=w.manuallyStarted(chat,"new")!!
        assertEquals(AgentWork.WORKING,recovered.state)
        assertEquals("new",recovered.assignmentTurn)
        assertEquals("old",recovered.baseline)
        assertFalse(OrchestratorStage("wave",listOf(recovered)).canNotify())
        assertTrue(recovered.acceptsDelivery("new",false,false))
        assertFalse(recovered.acceptsDelivery("old",false,true))
        assertNull(w.manuallyStarted(chat,"old"))
        assertNull(w.manuallyStarted(chat,""))
        assertNull(w.manuallyStarted(project,"new"))
        assertNull(w.manuallyStarted(root,"new"))
        assertNull(w.copy(state=AgentWork.HANDSHAKE).manuallyStarted(chat,"new"))
        assertNull(w.copy(state=AgentWork.DONE).manuallyStarted(chat,"new"))
        assertNull(w.copy(state=AgentWork.STOPPED).manuallyStarted(chat,"new"))
        assertNull(w.copy(baselineKnown=false).manuallyStarted(chat,"new"))
        val completed=w.manuallyCompleted(chat,"new")!!
        assertEquals(AgentWork.DONE,completed.state)
        assertTrue(OrchestratorStage("wave",listOf(completed)).canNotify())
        assertNull(w.manuallyCompleted(chat,"old"))
        assertNull(w.manuallyCompleted(root,"new"))
        assertNull(completed.manuallyCompleted(chat,"new"))
    }
    @Test fun exceptionalStatusIsSeparateFromCompletionAndReportedOncePerEpisode(){
        val w=OrchestratorWorker(a,tab="tab1",baseline="old",baselineKnown=true,state=AgentWork.WORKING,assignmentTurn="new")
        val stage=OrchestratorStage("wave",listOf(w))
        val stopped=mapOf("A1" to WorkerAlert.STOPPED)
        assertEquals(stopped,stage.nextAlerts(stopped))
        val claimed=stage.claimAlerts(stopped)
        assertFalse(claimed.delivered());assertFalse(claimed.canNotify())
        assertTrue(claimed.nextAlerts(stopped).isEmpty())
        assertFalse(claimed.alertNotice!!.message().contains("görevini tamamladı"))
        val observed=stage.claimAlerts(mapOf("A1" to WorkerAlert.UNVERIFIED_REPLY),mapOf("A1" to "son yanıt"))
        assertTrue(observed.alertNotice!!.message().contains("teyitsiz"))
        assertTrue(observed.alertNotice.message().contains("son yanıt"))
        assertFalse(observed.delivered())
        val sent=claimed.copy(alertNotice=claimed.alertNotice.copy(state=OutboxState.CONFIRMED))
        assertTrue(sent.nextAlerts(stopped).isEmpty())
        val later=sent.replace(w.copy(observedReply="Yeni gözlenen yanıt"))
        assertEquals(stopped,later.nextAlerts(stopped))
        assertTrue(later.claimAlerts(stopped).nextAlerts(stopped).isEmpty())
        val excerpt=orchestratorReplyExcerpt("Başlangıç"+"x".repeat(1200)+"Bitiş")
        assertTrue(excerpt.startsWith("Başlangıç"));assertTrue(excerpt.endsWith("Bitiş"))
        assertTrue(excerpt.contains("kısaltıldı"))
        assertNull(sent.alertRecovery(stopped))
        val failed=sent.copy(alertNotice=sent.alertNotice!!.copy(state=OutboxState.UNCERTAIN))
        assertNotNull(failed.alertRecovery(stopped));assertTrue(failed.nextAlerts(stopped).isEmpty())
        val recovered=sent.observeAlerts(emptyMap())
        assertEquals(stopped,recovered.nextAlerts(stopped))
        val done=sent.replace(w.copy(state=AgentWork.DONE))
        assertTrue(done.canNotify());assertTrue(done.nextAlerts(stopped).isEmpty())
        assertNull(workerAlert(w,null));assertEquals(WorkerAlert.APPROVAL,workerAlert(w,null,"Approval required"))
        assertEquals(WorkerAlert.BLOCKED,workerAlert(w.copy(state=AgentWork.BLOCKED),null))
        assertEquals(WorkerAlert.WAITING,workerAlert(w.copy(replyAlert=WorkerAlert.WAITING),null))
        assertNull(workerAlert(w.copy(state=AgentWork.DONE,replyAlert=WorkerAlert.WAITING),null))
        assertNull(workerAlert(w.copy(assignmentTurn=""),null,"Approval required"))
        val two=stage.copy(workers=listOf(w,OrchestratorWorker(b,state=AgentWork.BLOCKED)))
        val mixed=mapOf("A1" to WorkerAlert.STOPPED,"A2" to WorkerAlert.BLOCKED)
        assertEquals(mixed,two.nextAlerts(mixed))
        val multi=two.claimAlerts(mixed).alertNotice!!.message()
        assertTrue(multi.contains("A1 görevi tamamlanmadan"))
        assertTrue(multi.contains("A2 görevinde engelle karşılaştı"))
        assertFalse(two.claimAlerts(mixed).delivered())
    }
    @Test fun onlyExplicitFinalStatusOrValidLoopEnvelopeIsAnAlert(){
        assertEquals(WorkerAlert.BLOCKED,OrchestratorProtocol.workerAlert("Kayıt güncellendi.\n\nGörevim engellendi.",true))
        assertEquals(WorkerAlert.WAITING,OrchestratorProtocol.workerAlert("Kullanıcı yanıtı bekliyorum.",true))
        assertEquals(WorkerAlert.STOPPED,OrchestratorProtocol.workerAlert("Görevimi durdurdum.",true))
        assertNull(OrchestratorProtocol.workerAlert("> Görevim engellendi.",true))
        assertNull(OrchestratorProtocol.workerAlert("~~~\nGörevim engellendi.",true))
        assertNull(OrchestratorProtocol.workerAlert("Görevim engellendi.\nGöreve devam ediyorum.",true))
        val stop=RelayProtocol.BEGIN+"\nDöngüyü durdur.\n"+RelayProtocol.END
        assertEquals(WorkerAlert.STOPPED,OrchestratorProtocol.workerAlert(stop,true))
        assertEquals(WorkerAlert.WAITING,OrchestratorProtocol.workerAlert(stop.replace("Döngüyü durdur.","Yanıtımı bekle."),true))
        assertEquals(WorkerAlert.LOOP_ENDED,OrchestratorProtocol.workerAlert(stop.replace("Döngüyü durdur.","Döngüyü tamamla."),true))
        assertNull(OrchestratorProtocol.workerAlert(stop,false))
    }
    @Test fun stagesDoNotWakeCoordinatorUntilAllDeliverAndNeverReplayNotice(){
        val first=OrchestratorWorker(a,tab="tab1",baseline="old",baselineKnown=true,state=AgentWork.WORKING)
        val second=OrchestratorWorker(b,tab="tab2",baselineKnown=true,state=AgentWork.BLOCKED)
        val stage=OrchestratorStage("wave1",listOf(first,second))
        val session=OrchestratorSession(root,project,"generation",stage,setOf("user1"))
        assertTrue(session.active(root));assertFalse(session.active("https://chatgpt.com/g/g-p-test/c/other"))
        assertFalse(session.canStart("user2"));assertFalse(stage.canNotify())
        assertFalse(first.freshTurn("old"));assertTrue(first.freshTurn("new"))
        val partial=stage.replace(first.copy(state=AgentWork.DONE))
        assertFalse(partial.canNotify())
        val finished=partial.replace(second.copy(state=AgentWork.DONE))
        assertTrue(finished.canNotify())
        for(state in OutboxState.values())assertFalse(finished.copy(notice=state).canNotify())
        assertTrue(session.copy(stage=finished).canStart("user2"))
        assertFalse(session.copy(stage=finished).canStart("user1"))
        assertFalse(session.copy(stage=finished).canStart(""))
        assertFalse(OrchestratorWorker(a).freshTurn("new"))
    }
}
