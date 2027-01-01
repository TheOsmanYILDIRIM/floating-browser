package com.osman.floatingbrowser
import org.junit.Assert.*
import org.junit.Test
class AgentOutboxTest{
    private val url="https://chatgpt.com/g/g-p-test/c/child"
    private fun attempt(id:String="a")=OutboxAttempt(id,"root","child",url,"team","old",1)
    @Test fun uncertainAttemptCannotBeRequeuedOrOverwrittenByAnotherSuccess(){
        val box=AgentOutbox()
        box.begin(attempt());box.transition("a",OutboxState.SENT);box.transition("a",OutboxState.UNCERTAIN)
        box.transition("a",OutboxState.PENDING);box.transition("a",OutboxState.SENT)
        box.begin(attempt("b"));box.transition("b",OutboxState.SENT);box.transition("b",OutboxState.CONFIRMED)
        assertEquals(OutboxState.UNCERTAIN,box.find("a")!!.state)
        assertEquals(OutboxState.CONFIRMED,box.find("b")!!.state)
        box.transition("a",OutboxState.CONFIRMED)
        assertEquals(OutboxState.CONFIRMED,box.find("a")!!.state)
    }
    @Test fun rejectedRevisionMayBeCorrectedButAcceptedTurnNeverReplays(){
        val ledger=AgentCommandLedger(2)
        assertTrue(ledger.canTry("turn",1));ledger.reject("turn",1)
        assertFalse(ledger.canTry("turn",1));assertTrue(ledger.canTry("turn",2))
        ledger.accept("turn")
        assertFalse(ledger.canTry("turn",3));assertTrue(ledger.accepted("turn"))
        ledger.reject("another",1)
        assertTrue(ledger.full());assertTrue(ledger.canTry("another",2));assertFalse(ledger.canTry("third",1))
        ledger.accept("another");assertTrue(ledger.accepted("another"))
    }
    @Test fun finalReportHasReservedSlotsAndDecisionIsExplicit(){
        assertTrue(teamBudgetAllows(27,false));assertFalse(teamBudgetAllows(28,false))
        assertTrue(teamBudgetAllows(29,true));assertFalse(teamBudgetAllows(30,true))
        assertFalse(teamQueueAllows(30,false));assertTrue(teamQueueAllows(31,true));assertFalse(teamQueueAllows(32,true))
        assertEquals("ACCEPTED:team:DONE",commandDecisionLabel("team:DONE"))
        assertEquals("RETRY:team:delivery-proof-pending",commandDecisionLabel("team:delivery-proof-pending"))
        assertEquals("REJECTED:team:rejected",commandDecisionLabel("team:rejected"))
        assertEquals("INFO:no-start-command",commandDecisionLabel("no-start-command"))
    }
    @Test fun restoredAttemptsAreAuditOnlyAndFreshTurnMustBeDistinctAndBound(){
        val box=AgentOutbox();box.restore(listOf(attempt(),attempt("b").copy(state=OutboxState.SENT)))
        val a=box.find("a")!!
        assertEquals(OutboxState.UNCERTAIN,a.state)
        assertEquals(OutboxState.UNCERTAIN,box.find("b")!!.state)
        assertFalse(releaseUncertainOnFreshTurn(a,url,"old",true))
        assertFalse(releaseUncertainOnFreshTurn(a,url,"new",false))
        assertFalse(releaseUncertainOnFreshTurn(a,url+"2","new",true))
        assertTrue(releaseUncertainOnFreshTurn(a,url,"new",true))
    }
    @Test fun liveReceiptPinsFirstDestinationWithoutReplayOrForeignRoute(){
        val home="https://chatgpt.com/g/g-p-test/project"
        val proof=LiveSendReceipt("attempt",home,"natural text","private",0,"private generation")
        assertTrue(proof.accepts(url))
        val bound=proof.bind(url)!!
        assertEquals(url,bound.bound)
        assertTrue(bound.accepts(url))
        assertFalse(bound.accepts("https://chatgpt.com/g/g-p-test/c/other"))
        assertFalse(proof.accepts("https://chatgpt.com/g/g-p-other/c/child"))
        assertNull(proof.bind("https://example.com"))
    }
    @Test fun orchestratorLateFirstDeliveryUnlocksOnlyItsOwnProjectTab(){
        val home="https://chatgpt.com/g/g-p-test/project"
        val a=attempt().copy(route=home,kind="orchestrator",sourceTurn="",state=OutboxState.UNCERTAIN)
        assertTrue(releaseOrchestratorOnCompletedTurn(a,"child",url,"new",true))
        assertFalse(releaseOrchestratorOnCompletedTurn(a,"other",url,"new",true))
        assertFalse(releaseOrchestratorOnCompletedTurn(a,"child","https://chatgpt.com/g/g-p-other/c/child","new",true))
        assertFalse(releaseOrchestratorOnCompletedTurn(a,"child",url,"new",false))
        assertFalse(releaseOrchestratorOnCompletedTurn(a.copy(kind="loop"),"child",url,"new",true))
        val next=a.copy(route=url,sourceTurn="new")
        assertFalse(releaseOrchestratorOnCompletedTurn(next,"child",url,"new",true))
        assertTrue(releaseOrchestratorOnCompletedTurn(next,"child",url,"second",true))
    }
    @Test fun trackedConfirmationDoesNotEndEarlyOnTransientReadFailure(){
        val clicked=1000L
        for(elapsed in listOf(0L,3670L,7923L,25949L,44999L,89999L))
            assertTrue(trackedConfirmationWait(clicked,clicked+elapsed,true,true))
        assertFalse(trackedConfirmationWait(clicked,clicked+90000L,true,true))
        assertFalse(trackedConfirmationWait(clicked,clicked+1000L,false,true))
        assertFalse(trackedConfirmationWait(clicked,clicked+1000L,true,false))
        assertFalse(trackedConfirmationWait(0L,1000L,true,true))
    }
    @Test fun losingLocalAppendedTurnIdentityCannotUnlockAnOldMessage(){
        val raw="content:718:abcdef"
        val first="$raw:turn:1"
        val second="$raw:turn:2"
        assertTrue(freshTurnIdentity(first,raw))
        assertTrue(freshTurnIdentity(second,first))
        assertFalse(freshTurnIdentity(raw,first))
        assertFalse(freshTurnIdentity(first,first))
        assertFalse(releaseUncertainOnFreshTurn(attempt().copy(sourceTurn=first,state=OutboxState.UNCERTAIN),url,raw,true))
        assertTrue(releaseUncertainOnFreshTurn(attempt().copy(sourceTurn=first,state=OutboxState.UNCERTAIN),url,second,true))
    }
    @org.junit.Test fun relayBatchPreservesWholeMessagesAndBudget(){
        org.junit.Assert.assertEquals(3,relayBatchCount(listOf("A1","A2","A3"),10))
        org.junit.Assert.assertEquals(2,relayBatchCount(listOf("A1","A2","A3"),9))
        org.junit.Assert.assertEquals(1,relayBatchCount(listOf("a".repeat(2400),"b")))
        org.junit.Assert.assertEquals(0,relayBatchCount(emptyList()))
    }
}
