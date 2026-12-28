package com.osman.floatingbrowser
import org.junit.Assert.*
import org.junit.Test

class AgentRuntimeCodecTest {
    @Test fun restartDoesNotRestoreAuthorityOrReplayWork(){
        val url="https://chatgpt.com/g/p/c/root"
        val a=AgentAssignment("A1","Worker","Task","",emptySet(),allowLoop=true)
        val team=AgentTeam("root",url,AgentProject.fromChat(url)!!,1000,listOf(AgentWorker(a,"child",AgentWork.WORKING,note="checkpoint")),completionDelivery=OutboxState.SENT)
        val send=OutboxAttempt("attempt","root","child",url,"assignment","private-turn",1,OutboxState.SENT)
        val raw=AgentRuntimeCodec.encode(listOf(team),listOf(send),listOf(ArchivedLoop("root",url,3,"RUNNING")))
        assertFalse(raw.contains("private-turn"))
        val restored=AgentRuntimeCodec.decode(raw)
        val t=restored.teams.single()
        assertTrue(t.restoredPaused)
        assertTrue(t.closed)
        assertFalse(t.active(0,true,url))
        assertTrue(t.ready(0).isEmpty())
        assertEquals(AgentWork.STOPPED,t.workers.single().state)
        assertTrue(t.workers.single().note.contains("checkpoint"))
        assertFalse(t.workers.single().assignment.allowLoop)
        assertEquals(OutboxState.UNCERTAIN,t.completionDelivery)
        assertEquals(OutboxState.UNCERTAIN,restored.outbox.single().state)
        assertEquals("PAUSED",restored.loops.single().state)
        assertEquals(3,restored.loops.single().count)
    }
}
