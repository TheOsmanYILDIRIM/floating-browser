package com.osman.floatingbrowser
import org.junit.Assert.*
import org.junit.Test
class SmartAgentsTest {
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
    @Test fun deleteResultLandingNeverExpandsProjectScope(){
        val project="https://chatgpt.com/g/g-p-one/project"
        assertTrue(AgentProject.deleteLanding(project,project))
        assertTrue(AgentProject.deleteLanding(project,"https://chatgpt.com/"))
        assertTrue(AgentProject.deleteLanding(project,"https://chatgpt.com/c/new"))
        assertFalse(AgentProject.same(project,"https://chatgpt.com/"))
        assertFalse(AgentProject.deleteLanding(project,"https://chatgpt.com/c/other"))
        assertFalse(AgentProject.deleteLanding(project,"https://chatgpt.com/g/g-p-two/project"))
        assertFalse(AgentProject.deleteLanding(project,"https://chatgpt.com.evil.test/"))
        assertFalse(AgentProject.deleteLanding(project,"https://chatgpt.com@evil.test/"))
    }
    @Test fun childTabsUseSeparateSlotsEvenDuringNavigation(){
        val root=Session("root","https://chatgpt.com/g/g-p-test/c/root")
        val normal=(1..3).map{Session("normal"+it,"https://example.com/")}
        val children=(1..3).map{n->Session("agent"+n,"https://chatgpt.com/").apply{
            agentParent=root.id;agentAlias="A"+n
        }}
        assertEquals(LocalTabCapacity(4,mapOf(root.id to 3)),localTabCapacity(listOf(root)+normal+children))
        assertEquals(LocalTabCapacity(6,emptyMap()),localTabCapacity(normal+children))
        val restored=BrowserState.decode(BrowserState.encode(listOf(root)+normal+children))
        assertEquals(LocalTabCapacity(4,mapOf(root.id to 3)),localTabCapacity(restored))
        assertEquals(LocalTabCapacity(4,mapOf(root.id to 0)),localTabCapacity(listOf(root)+normal))
        assertTrue(localTabCapacity(listOf(root)+normal).canOpenAgent(root.id))
        // A capacity slot is not permission to send on an unverified route.
        assertFalse(AgentProject.same(AgentProject.fromChat(root.url)!!,children[0].url))
    }
    @Test fun eachCoordinatorHasThreeIndependentChildSlots(){
        // Includes two separate chats in the same project, and another project.
        val roots=(1..4).map{n->Session("root"+n,"https://chatgpt.com/g/g-p-"+(if(n<=2)"same" else n.toString())+"/c/root"+n)}
        val children=roots.flatMap{root->(1..3).map{n->Session(root.id+"-child"+n,"https://chatgpt.com/").apply{
            agentParent=root.id;agentAlias="A"+n
        }}}
        val open=roots+children.filter{it.agentParent==roots[0].id}
        val cap=localTabCapacity(open)
        assertFalse(cap.canOpenAgent(roots[0].id))
        assertTrue(roots.drop(1).all{cap.canOpenAgent(it.id)})
        assertFalse(cap.canOpenNormal)
        val almost=localTabCapacity(roots+children.dropLast(1))
        assertTrue(almost.canOpenAgent(roots.last().id))
        val full=localTabCapacity(roots+children)
        assertEquals(16,full.total)
        assertTrue(roots.all{full.groupAgents(it.id)==3&&!full.canOpenAgent(it.id)})
        val restored=BrowserState.decode(BrowserState.encode(roots+children))
        assertEquals(full,localTabCapacity(restored))
        val switched=(roots+children).onEach{it.mode=if(it.id==children.last().id)Mode.FLOAT else Mode.MINI}
        assertEquals(full,localTabCapacity(switched))
    }

    @Test fun savedAgentTabsKeepGroupingWithoutRestartingTasks(){
        val root=Session("root","https://chatgpt.com/g/g-p-test/c/main")
        val a=Session("a","https://chatgpt.com/g/g-p-test/project").apply{agentParent=root.id;agentAlias="A1";agentRole="Test"}
        val b=Session("b","https://chatgpt.com/g/g-p-test/c/worker").apply{agentParent=root.id;agentAlias="A2";agentRole="Research"}
        val other=Session("other","https://chatgpt.com/g/g-p-other/c/worker").apply{agentParent=root.id}
        val restored=BrowserState.decode(BrowserState.encode(listOf(root,a,b,other)))
        assertEquals(listOf("a","b"),agentGroupMembers("root",restored).map{it.id})
        assertEquals("root",agentGroupRoot(restored[1],restored))
        assertEquals("other",agentGroupRoot(restored[3],restored))
        assertEquals("a",agentGroupRoot(restored[1],restored.drop(1)))
        assertEquals("A1",restored[1].agentAlias)
        assertEquals("Test",restored[1].agentRole)
        assertEquals(Phase.UNKNOWN,restored[1].phase)
        assertFalse(BrowserState.encode(restored).contains("FB_CAP"))
    }
    @Test fun compactDockDotsAreStableAndDoNotChangeGroupBounds(){
        val root=Session("root","https://chatgpt.com/g/g-p-test/c/main")
        val a=Session("a","https://chatgpt.com/g/g-p-test/c/a").apply{agentParent=root.id;agentAlias="A1"}
        val b=Session("b","https://chatgpt.com/g/g-p-test/c/b").apply{agentParent=root.id;agentAlias="A2";lastUsed=9L}
        val c=Session("c","https://chatgpt.com/g/g-p-test/c/c").apply{agentParent=root.id;agentAlias="A3"}
        val other=Session("other","https://example.com")
        val sessions=listOf(b,other,c,root,a)
        assertEquals(listOf("a","b","c"),agentDockChildren(root.id,sessions).map{it.id})
        assertEquals(listOf("root","other"),sessions.map{agentGroupRoot(it,sessions)}.distinct())
        assertTrue(agentDockChildren(other.id,sessions).isEmpty())
        val radius=AgentDotLayout.RADIUS+AgentDotLayout.OUTLINE
        assertTrue(AgentDotLayout.X+radius<=1f)
        assertTrue(AgentDotLayout.X-radius>=AgentDotLayout.SITE_X+AgentDotLayout.SITE_SIZE/2f)
        for(i in 0..2){
            assertTrue(AgentDotLayout.y(i)-radius>=0f)
            assertTrue(AgentDotLayout.y(i)+radius<.71f)
            if(i>0)assertTrue(AgentDotLayout.y(i)-AgentDotLayout.y(i-1)>radius*2f)
        }
    }
}
