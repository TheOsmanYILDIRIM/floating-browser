package com.osman.floatingbrowser

import org.junit.Assert.*
import org.junit.Test

class SmartAgentsTest {
    private val key="0123456789abcdef0123456789abcdef"
    private fun parse(op:String,payload:String="{}")=AgentTeamProtocol.parse("[FB_TEAM:$key:$op:$payload]",key)
    private fun plan(payload:String)=parse("PLAN",payload)?.let{AgentTeamProtocol.plan(it)}
    @Test fun projectScopeNeverAcceptsDifferentOrUnverifiedHosts(){
        val project="https://chatgpt.com/g/g-p-one/project"
        assertEquals(project,AgentProject.fromChat("https://chatgpt.com/g/g-p-one/c/abc"))
        assertTrue(AgentProject.same(project,"https://chatgpt.com/g/g-p-one/project"))
        assertFalse(AgentProject.same(project,"https://chatgpt.com/g/g-p-two/c/abc"))
        assertFalse(AgentProject.same(project,"https://chatgpt.com/c/abc"))
        assertNull(AgentProject.fromChat("https://chatgpt.com.evil.test/g/g-p-one/c/abc"))
        assertNull(AgentProject.fromChat("https://chatgpt.com@evil.test/g/g-p-one/c/abc"))
        assertNull(AgentProject.fromChat("https://chatgpt.com/g/g-p-one/c/new"))
    }
    @Test fun onlyOneFinalKeyedCommandAndStrictJson(){
        assertEquals("READY",parse("READY")?.op)
        assertNull(AgentTeamProtocol.parse("[FB_TEAM:$key:READY:{}]","ffffffffffffffffffffffffffffffff"))
        assertNull(AgentTeamProtocol.parse("[FB_TEAM:$key:READY:{}]\nmore",key))
        assertNull(AgentTeamProtocol.parse("~~~\n[FB_TEAM:$key:READY:{}]",key))
        assertNull(AgentTeamProtocol.parse("[FB_TEAM:$key:READY:{}]\n[FB_TEAM:$key:DONE:{}]",key))
        assertNull(AgentTeamProtocol.parse("[FB_START:$key:WAKE:10]\n[FB_TEAM:$key:READY:{}]",key))
        assertNull(parse("READY","{}garbage"))
        assertNull(parse("UNKNOWN"))
    }
    @Test fun parallelAndSequentialDependenciesAreDistinct(){
        val assignments=plan("""{"agents":[{"id":"A1","role":"Code","task":"Change code","after":[]},{"id":"A2","role":"Research","task":"Read specs","after":[]},{"id":"A3","role":"Review","task":"Review both","after":["A1","A2"]}]}""")!!
        var team=AgentTeam("root","chat","project",1000,assignments.map{AgentWorker(it)})
        assertEquals(listOf("A1","A2"),team.ready().map{it.assignment.id})
        team=team.replace(team.worker("A1")!!.copy(state=AgentWork.DONE))
        assertEquals(listOf("A2"),team.ready().map{it.assignment.id})
        team=team.replace(team.worker("A2")!!.copy(state=AgentWork.DONE))
        assertEquals(listOf("A3"),team.ready().map{it.assignment.id})
        assertTrue(team.copy(closed=true).ready().isEmpty())
    }
    @Test fun invalidPlansRejectCyclesDuplicatesAndWrongReferences(){
        assertNull(plan("""{"agents":[{"id":"A1","role":"Code","task":"x","after":["A2"]},{"id":"A2","role":"Review","task":"y","after":["A1"]}]}"""))
        assertNull(plan("""{"agents":[{"id":"A1","role":"Code","task":"x"},{"id":"A1","role":"Review","task":"y"}]}"""))
        assertNull(plan("""{"agents":[{"id":"A1","role":"Code","task":"x","ref":"https://evil.test/a/b"}]}"""))
        assertNull(plan("""{"agents":[{"id":"A1","role":"Code","task":"x","after":["A3"]}]}"""))
    }
}
