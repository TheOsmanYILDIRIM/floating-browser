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
}
