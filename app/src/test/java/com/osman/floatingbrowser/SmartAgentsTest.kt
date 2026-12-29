package com.osman.floatingbrowser

import org.junit.Assert.*
import org.junit.Test

class SmartAgentsTest {
    private val key="0123456789abcdef0123456789abcdef"
    // Build internal state-machine fixtures directly; public syntax is tested
    // through RelayProtocol, not retired wire parsers.
    private fun parse(op:String,payload:String="{}")=runCatching{
        val reader=org.json.JSONTokener(payload)
        val data=reader.nextValue() as org.json.JSONObject
        require(reader.nextClean()=='\u0000')
        AgentTeamProtocol.Command(op,data)
    }.getOrNull()
    private fun request(vararg lines:String,worker:Boolean=false)=
        RelayProtocol.parse((listOf(RelayProtocol.BEGIN)+lines.toList()+RelayProtocol.END).joinToString("\n"),worker)
    private fun command(vararg lines:String,worker:Boolean=false)=request(*lines,worker=worker)?.commands?.singleOrNull()
    private fun plan(payload:String)=parse("PLAN",payload)?.let{AgentTeamProtocol.plan(it)}
    @Test fun agentVisualStageIsDisplayOnlyAndPrioritizesActualOperations(){
        assertEquals(AgentVisualStage.VERIFY,agentVisualStage(Phase.BUSY,verifying=true))
        assertEquals(AgentVisualStage.RESPONSE,agentVisualStage(Phase.BUSY))
        assertEquals(AgentVisualStage.PREPARE,agentVisualStage(Phase.READY,sending=true))
        assertEquals(AgentVisualStage.BUTTON,agentVisualStage(Phase.READY,sending=true,sendStep="commit: WAIT_BUTTON"))
        assertEquals(AgentVisualStage.RECEIPT,agentVisualStage(Phase.READY,sending=true,sendStep="confirm: WAIT"))
        assertEquals(AgentVisualStage.UNCERTAIN,agentVisualStage(Phase.READY,uncertain=true))
        assertEquals(AgentVisualStage.HISTORY,agentVisualStage(Phase.READY,work=AgentWork.DONE,history=true))
        assertEquals(AgentVisualStage.BLOCKED,agentVisualStage(Phase.ACTION,sending=true))
        assertEquals(AgentVisualStage.QUEUED,agentVisualStage(Phase.READY,queued=true))
        assertEquals(AgentVisualStage.WORKING,agentVisualStage(Phase.READY,groupWork=AgentWork.WORKING))
        assertEquals(AgentVisualStage.DONE,agentVisualStage(Phase.READY,work=AgentWork.DONE))
        assertEquals(AgentVisualStage.IDLE,agentVisualStage(Phase.READY))
    }
    @Test fun historyChangesRequireOwnedConversationAndRetainedResults(){
        val project="https://chatgpt.com/g/g-p-test/project"
        val url=project.removeSuffix("/project")+"/c/worker"
        val root=project.removeSuffix("/project")+"/c/root"
        val a=AgentAssignment("A1","Test","Verify","",emptySet())
        val w=AgentWorker(a,"child",AgentWork.DONE,note="Result retained",boundUrl=url,ownedUrl=url)
        val t=AgentTeam("root",root,project,1000,listOf(w))
        val del=parse("DELETE","""{"id":"A1","confirm":"delete"}""")!!
        val rename=parse("RENAME","""{"id":"A1","title":"Görev adı"}""")!!
        assertTrue(t.allows("root",root,del))
        assertFalse(t.allows("child",url,del))
        assertFalse(t.replace(w.copy(ownedUrl="")).allows("root",root,del))
        assertFalse(t.replace(w.copy(boundUrl=root,ownedUrl=root)).allows("root",root,del))
        assertFalse(t.replace(w.copy(note="")).allows("root",root,del))
        assertFalse(t.replace(w.copy(state=AgentWork.WORKING)).allows("root",root,del))
        assertFalse(t.allows("root",root,parse("DELETE","""{"id":"A1"}""")!!))
        val dependent=AgentWorker(a.copy(id="A2",after=setOf("A1")),state=AgentWork.QUEUED)
        assertFalse(t.copy(workers=listOf(w,dependent)).allows("root",root,del))
        assertTrue(t.replace(w.copy(state=AgentWork.WORKING)).allows("root",root,rename))
        assertFalse(t.allows("root",root,rename))
    }
    @Test fun retainedDeletionRequiresNewGrantAndNeverReopensCompletedTeam(){
        val project="https://chatgpt.com/g/g-p-test/project"
        val root=project.removeSuffix("/project")+"/c/root"
        val url=project.removeSuffix("/project")+"/c/worker"
        val w=AgentWorker(AgentAssignment("A1","Test","Verify","",emptySet()),"child",AgentWork.DONE,
            note="Result retained",boundUrl=url,ownedUrl=url)
        val t=AgentTeam("root",root,project,1000,listOf(w),closed=true,completionQueued=true)
        val del=parse("DELETE","""{"id":"A1","confirm":"delete"}""")!!
        fun allowed(team:AgentTeam=t,sender:String="root",here:String=root,enabled:Boolean=true,fresh:Boolean=true,
                    command:AgentTeamProtocol.Command=del)=team.retainedDeleteAllowed(sender,here,command,enabled,fresh)
        assertTrue(allowed())
        assertFalse(t.active(0,true,root))
        assertFalse(t.allows("root",root,del))
        assertFalse(allowed(fresh=false))
        assertFalse(allowed(enabled=false))
        assertFalse(allowed(sender="child"))
        assertFalse(allowed(here=url))
        assertFalse(allowed(here="https://chatgpt.com/g/g-p-other/c/root"))
        assertFalse(allowed(team=t.copy(closed=false)))
        assertFalse(allowed(team=t.copy(completionQueued=false)))
        assertFalse(allowed(team=t.replace(w.copy(note=""))))
        assertFalse(allowed(team=t.replace(w.copy(ownedUrl=""))))
        assertFalse(allowed(team=t.replace(w.copy(window=null))))
        assertFalse(allowed(team=t.replace(w.copy(boundUrl=root,ownedUrl=root))))
        assertFalse(allowed(team=t.copy(workers=listOf(w,w.copy(assignment=w.assignment.copy(id="A2",after=setOf("A1")),state=AgentWork.QUEUED)))))
        assertFalse(allowed(command=parse("DELETE","""{"id":"A1"}""")!!))
        assertFalse(allowed(command=parse("DELETE","""{"id":"A2","confirm":"delete"}""")!!))
        assertFalse(allowed(command=parse("RENAME","""{"id":"A1","title":"New"}""")!!))
        assertFalse(allowed(command=parse("WAKE","""{"id":"A1"}""")!!))
    }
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
    @Test fun capacityAndInventoryAreExplicitAndBounded(){
        val fullNormal=LocalTabCapacity(MAX_LIVE_SESSIONS,mapOf("root" to 0))
        assertFalse(fullNormal.canOpenNormal)
        assertTrue(fullNormal.canOpenAgent("root"))
        assertNull(fullNormal.agentNotice("root"))
        val fullAgents=LocalTabCapacity(2,mapOf("root" to MAX_AGENT_SESSIONS,"other" to 0))
        assertTrue(fullAgents.canOpenNormal)
        assertFalse(fullAgents.canOpenAgent("root"))
        assertTrue(fullAgents.canOpenAgent("other"))
        assertTrue(fullAgents.agentNotice("root")!!.contains("no tab opened"))
        assertNull(fullAgents.agentNotice("other"))
        val full=LocalTabCapacity(MAX_LIVE_SESSIONS,mapOf("root" to 3,"other" to 3,"third" to 3,"fourth" to 2))
        assertFalse(full.canOpenAgent("root"));assertFalse(full.canOpenNormal)
        assertTrue(full.canOpenAgent("fourth"))
        assertEquals(15,full.total)
        assertFalse(full.canOpenAgent("missing"))
        assertTrue(AgentTeamProtocol.inventory(parse("INSPECT","""{"kind":"TABS"}""")!!))
        assertFalse(AgentTeamProtocol.inventory(parse("INSPECT","""{"kind":"TABS","id":"A1"}""")!!))
        assertFalse(AgentTeamProtocol.inventory(parse("DELETE","""{"kind":"TABS"}""")!!))
        val project="https://chatgpt.com/g/g-p-test/project"
        val root=project.removeSuffix("/project")+"/c/root"
        val worker=AgentWorker(AgentAssignment("A1","Test","Verify","",emptySet()))
        val t=AgentTeam("root",root,project,1000,listOf(worker))
        assertFalse(t.allows("root",root,parse("INSPECT","""{"id":"A2","kind":"STATUS"}""")!!))
        assertFalse(t.allows("other",root,parse("INSPECT","""{"kind":"TABS"}""")!!))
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

    @Test fun retiredWireCommandsNeverReachTheStateMachine(){
        assertNull(RelayProtocol.parse("[FB_TEAM:$key:READY:{}]",true))
        assertNull(RelayProtocol.parse("[FB_TEAM:$key:DONE:{}]",true))
        assertNull(RelayProtocol.parse("[FB_START:$key:WAKE:10]",false))
        assertNull(request("FB READY",worker=true))
        assertNull(request("[FB_TEAM:$key:DONE:{}]",worker=true))
        assertNull(request("FB OPEN [[\"Work\",\"Verify\"]]"))
        assertNull(request("UNKNOWN"))
        assertEquals("DONE",command("Sonucumu ana sohbete ilet: doğrulandı",worker=true)?.op)
    }
    @Test fun rootNavigationSuspendsWithoutRetiringAndCanonicalRouteStaysBound(){
        val root="https://chatgpt.com/g/g-p-test/c/root"
        val project=AgentProject.fromChat(root)!!
        val t=AgentTeam("root",root,project,1000,emptyList())
        assertTrue(t.active(1,true,root+"?x=1#view"))
        assertTrue(t.active(1,true,root+"/"))
        assertFalse(t.active(1,true,root+"-other"))
        assertFalse(t.retired(1,true,true))
        assertTrue(t.retired(1000,true,true))
        assertTrue(t.retired(1,false,true))
        assertTrue(t.retired(1,true,false))
        assertTrue(teamRouteAllowsSend(t,"root",root+"?x=1",false))
        assertFalse(teamRouteAllowsSend(t,"root",root+"-other",false))
    }
    @Test fun teamLoopOptInIsExplicitAndStrict(){
        val default=command("A1'e yeni sohbet aç ve şunu yapıştır: Verify")!!
        val opted=command("A1'e yeni sohbet aç, takip et ve şunu yapıştır: Verify")!!
        assertFalse(AgentTeamProtocol.plan(default)!!.single().allowLoop)
        assertTrue(AgentTeamProtocol.plan(opted)!!.single().allowLoop)
        assertNull(command("A1'e yeni sohbet aç, takip: true ve şunu yapıştır: Verify"))
        assertFalse(AgentTeamProtocol.hook(key,true,null,listOf("Work" to "WAITING")).contains("WAITING"))
    }
    @Test fun transientBlockCanAcceptOnlyBoundLateDoneAndDoesNotReleaseDependenciesEarly(){
        val root="https://chatgpt.com/g/g-p-test/c/root"
        val url="https://chatgpt.com/g/g-p-test/c/child"
        val w=AgentWorker(AgentAssignment("A1","Work","x","",emptySet()),"child",AgentWork.WORKING,boundUrl=url)
        val next=AgentWorker(AgentAssignment("A2","Next","y","",setOf("A1")))
        val t=AgentTeam("root",root,AgentProject.fromChat(root)!!,1000,listOf(w,next))
        val done=parse("DONE","""{"note":"verified"}""")!!
        val transient=reduceWorkerState(w,AgentWork.BLOCKED,"temporary",1,AgentBlockKind.TRANSIENT)
        val blocked=t.replace(transient)
        assertTrue(blocked.allows("child",url,done))
        assertFalse(blocked.allows("child",url+"2",done))
        assertFalse(teamRouteAllowsSend(blocked,"child",url,false))
        assertEquals("A1",blockedDependency(blocked,next)?.assignment?.id)
        assertTrue(blocked.ready(2).isEmpty())
        assertFalse(t.replace(transient.copy(blockKind=AgentBlockKind.USER_OR_PLATFORM)).allows("child",url,done))
        assertFalse(t.replace(transient.copy(blockKind=AgentBlockKind.EXPLICIT)).allows("child",url,done))
        assertEquals(listOf("A2"),t.replace(reduceWorkerState(transient,AgentWork.DONE,"verified",2)).ready(3).map{it.assignment.id})
    }
    @Test fun blockedAndMissingStatusKeepTaskUnfinishedAndBound(){
        val project="https://chatgpt.com/g/g-p-test/project"
        val url=project.removeSuffix("/project")+"/c/worker"
        val a=AgentAssignment("A2","Test","Verify","",emptySet())
        val w=AgentWorker(a,"child",AgentWork.WORKING,boundUrl=url,lastReply="checkpoint")
        val t=AgentTeam("root",project.removeSuffix("/project")+"/c/root",project,1000,listOf(w))
        val blocked=parse("BLOCKED","""{"note":"obstacle"}""")!!
        assertTrue(t.allows("child",url,blocked))
        assertFalse(t.allows("root",t.rootUrl,blocked))
        assertFalse(t.replace(w.copy(state=AgentWork.BLOCKED)).finished())
        assertTrue(teamStatusRepairAllowed(w,"nonce","nonce",url,true,false,false))
        assertFalse(teamStatusRepairAllowed(w,"nonce","old",url,true,false,false))
        assertFalse(teamStatusRepairAllowed(w,"nonce","nonce",url+"2",true,false,false))
        assertFalse(teamStatusRepairAllowed(w,"nonce","nonce",url,false,false,false))
        assertFalse(teamStatusRepairAllowed(w,"nonce","nonce",url,true,true,false))
        assertFalse(teamStatusRepairAllowed(w,"nonce","nonce",url,true,false,true))
        assertTrue(teamContextCheckpoint(w,"").contains("checkpoint"))
        assertFalse(teamReplyCheckpoint("result\n[FB_TEAM:$key:DONE:{}]").contains(key))
        assertTrue(AgentTeamProtocol.hook(key,true,a.id,emptyList()).contains("Ana sohbete ilerleyemediğimi söyle:"))
        assertTrue(AgentTeamProtocol.hook(key,true,null,emptyList()).contains("A1'e yeni sohbet aç"))
    }
    @Test fun onlyCompletedWorkerTabsCanCloseAndEffortIsStrict(){
        val project="https://chatgpt.com/g/g-p-test/project"
        val root=project.removeSuffix("/project")+"/c/root"
        val child=project.removeSuffix("/project")+"/c/child"
        val a=plan("""{"agents":[{"id":"A1","role":"Test","task":"x","reasoning":"high"}]}""")!!.single()
        assertEquals("high",a.reasoning)
        assertNull(plan("""{"agents":[{"id":"A1","role":"Test","task":"x","reasoning":"invalid"}]}"""))
        assertNull(plan("""{"agents":[{"id":"A1","role":"Test","task":"x","reasoning":3}]}"""))
        val w=AgentWorker(a,"child",AgentWork.WORKING,boundUrl=child)
        val t=AgentTeam("root",root,project,1000,listOf(w))
        val close=parse("CLOSE","""{"id":"A1"}""")!!
        val reason=parse("REASON","""{"id":"A1","level":"medium"}""")!!
        assertFalse(t.allows("root",root,close))
        assertFalse(t.allows("child",child,close))
        assertTrue(t.allows("root",root,reason))
        assertFalse(t.allows("child",child,reason))
        val done=t.replace(w.copy(state=AgentWork.DONE,note="verified"))
        assertTrue(done.allows("root",root,close))
        assertFalse(done.allows("root",root,reason))
        val closed=done.replace(done.worker("A1")!!.copy(window=null))
        assertTrue(closed.finished())
        assertTrue(closed.completionMessage()!!.contains("verified"))
        assertFalse(closed.allows("root",root,close))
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
    @Test fun onePlanCombinesParallelDependenciesAndStartDelays(){
        val assignments=plan("""{"agents":[{"id":"A1","role":"Code","task":"Implement"},{"id":"A2","role":"Research","task":"Check","delaySeconds":10},{"id":"A3","role":"Review","task":"Review","after":["A1","A2"],"delaySeconds":20}]}""")!!
        var t=AgentTeam("root","chat","project",7201000,assignments.map{AgentWorker(it)},startedAt=1000)
        assertEquals(listOf("A1"),t.ready(1000).map{it.assignment.id})
        assertEquals(listOf("A1"),t.ready(10999).map{it.assignment.id})
        assertEquals(listOf("A1","A2"),t.ready(11000).map{it.assignment.id})
        t=t.replace(t.worker("A1")!!.copy(state=AgentWork.DONE,note="commit abc"))
        assertFalse(t.ready(21000).any{it.assignment.id=="A3"})
        t=t.replace(t.worker("A2")!!.copy(state=AgentWork.DONE,note="tests passed"))
        assertTrue(t.ready(20999).isEmpty())
        assertEquals(listOf("A3"),t.ready(21000).map{it.assignment.id})
        assertTrue(t.ready(t.deadline).isEmpty())
        val message=t.beginMessage(t.worker("A3")!!)
        assertTrue(message.contains("A1: commit abc"))
        assertTrue(message.contains("A2: tests passed"))
        assertFalse(t.beginMessage(t.worker("A1")!!).contains("Diğer ajanların sonuçları"))
        assertNull(t.completionMessage())
        assertTrue(t.replace(t.worker("A2")!!.copy(state=AgentWork.STOPPED)).ready(21000).isEmpty())
    }
    @Test fun scheduleRejectsMalformedDelaysAndDependencies(){
        for(value in listOf("-1","3601","1.5","null","\"10\"","true","9999999999999")){
            assertNull(plan("""{"agents":[{"id":"A1","role":"Code","task":"x","delaySeconds":$value}]}"""))
        }
        assertNotNull(plan("""{"agents":[{"id":"A1","role":"Code","task":"x","delaySeconds":3600}]}"""))
        assertNull(plan("""{"agents":[{"id":"A1","role":"Code","task":"x","after":"A2"},{"id":"A2","role":"Test","task":"y"}]}"""))
        assertNull(plan("""{"agents":[{"id":"A1","role":"Code","task":"x","after":["A2","A2"]},{"id":"A2","role":"Test","task":"y"}]}"""))
    }
    @Test fun normalTeamProgressProducesOnlyOneCombinedResult(){
        val assignments=plan("""{"agents":[{"id":"A1","role":"Code","task":"Implement"},{"id":"A2","role":"Research","task":"Check"},{"id":"A3","role":"Review","task":"Review","after":["A1","A2"]}]}""")!!
        var t=AgentTeam("root","chat","project",1000,assignments.map{AgentWorker(it)})
        assertNull(t.completionMessage())
        t=t.replace(t.worker("A1")!!.copy(state=AgentWork.WORKING))
        assertNull(t.completionMessage())
        t=t.replace(t.worker("A1")!!.copy(state=AgentWork.DONE,note="commit abc"))
        assertNull(t.completionMessage())
        t=t.replace(t.worker("A2")!!.copy(state=AgentWork.DONE,note="tests passed"))
        assertNull(t.completionMessage())
        assertEquals(listOf("A3"),t.ready().map{it.assignment.id})
        t=t.replace(t.worker("A3")!!.copy(state=AgentWork.DONE,note="review passed"))
        val result=t.completionMessage()!!
        assertTrue(result.startsWith("Bütün görevler tamamlandı."))
        assertTrue(result.contains("A1 işini tamamladı: commit abc"))
        assertTrue(result.contains("A2 işini tamamladı: tests passed"))
        assertTrue(result.contains("A3 işini tamamladı: review passed"))
        // A full mailbox must not mark the result queued; a later tick can retry.
        assertEquals(result,t.completionMessage())
        assertNull(t.copy(completionQueued=true).completionMessage())
        assertNull(t.copy(closed=true).completionMessage())
        val stopped=t.replace(t.worker("A2")!!.copy(state=AgentWork.STOPPED,note="Stopped"))
        assertTrue(stopped.completionMessage()!!.contains("bütün görevler başarıyla tamamlanmadı"))
        assertNull(t.replace(t.worker("A2")!!.copy(state=AgentWork.BLOCKED)).completionMessage())
    }
    @Test fun coordinatorPromptTeachesActualSubtabCreationWithValidPlan(){
        val prompt=AgentTeamProtocol.hook(key,true,null,emptyList())
        assertTrue(prompt.contains("A1'e yeni sohbet aç ve şunu yapıştır:"))
        val line=RelayProtocol.BEGIN+"\nA1'e yeni sohbet aç ve şunu yapıştır: Araştır\nA2'ye yeni sohbet aç ve şunu yapıştır: Test et\n"+RelayProtocol.END
        val assignments=AgentTeamProtocol.plan(RelayProtocol.parse(line,false)!!.commands.single())!!
        assertEquals(listOf("A1","A2"),assignments.map{it.id})
        assertTrue(assignments.all{it.after.isEmpty()&&it.reasoning=="inherit"})
        val childPrompt=AgentTeamProtocol.hook(key,true,assignments.first().id,emptyList())
        assertFalse(childPrompt.contains("A1'e yeni sohbet aç"))
        assertTrue(childPrompt.contains("Başka ajan veya alt sekme açma yetkin yok"))
    }

    @Test fun relayPlanKeepsStableAliasesAndGroupBoundaries(){
        val cmd=command("A1'e yeni sohbet aç ve şunu yapıştır: implement","A2'ye yeni sohbet aç ve şunu yapıştır: check",
            "A1'in görev başlığını belirle: Code","A2'nin görev başlığını belirle: Test",
            "A2'nin önce bitmesini beklediği ajanlar: A1","A2'nin başlangıç düşünme düzeyini ayarla: high")!!
        val assignments=AgentTeamProtocol.plan(cmd)!!
        assertEquals(setOf("A1"),assignments.last().after)
        assertEquals("high",assignments.last().reasoning)
        assertEquals(listOf("Code","Test"),assignments.map{it.role})
        val root="https://chatgpt.com/g/g-p-test/c/root"
        val team=AgentTeam("root",root,AgentProject.fromChat(root)!!,1000,assignments.map{AgentWorker(it)})
        assertTrue(team.allows("root",root,command("A2'nin arayüz durumunu bana ilet.")!!))
        assertFalse(team.allows("root",root,command("A3'ün arayüz durumunu bana ilet.")!!))
        assertNull(command("A2'nin sohbetini sil."))
        assertNull(command("A1'e yeni sohbet aç ve şunu yapıştır: a","A1'e yeni sohbet aç ve şunu yapıştır: b"))
        assertNull(command("A1'e yeni sohbet aç ve şunu yapıştır: a",worker=true))
        assertNull(RelayProtocol.parse("~~~\n"+RelayProtocol.BEGIN+"\n"+RelayProtocol.HELP+"\n"+RelayProtocol.END,false))
        assertNull(request(RelayProtocol.HELP,"Ajanların durumunu bildir."))
        assertEquals("HELP",command(RelayProtocol.HELP)!!.op)
        val hook=AgentTeamProtocol.hook(key,true,null,listOf("Code" to "WORKING"))
        assertTrue(hook.contains(RelayProtocol.HELP)&&hook.contains("Code"))
        assertFalse(hook.contains("FB OPEN"));assertTrue(hook.contains("A1"))
        assertTrue(hook.length<AgentTeamProtocol.help(false,true).length)
        val active=AgentLoopProtocol.capability(key)+" Döngü etkin."
        val running=AgentTeamProtocol.hook(key,true,null,listOf("A1" to "WORKING"),active)
        assertEquals(1,Regex(Regex.escape(RelayProtocol.BEGIN)).findAll(running).count())
        assertTrue(running.contains("A1'e şunu yapıştır:"))
    }

    @Test fun loopPromptOnlyAddsAgentContextWhereRelevant(){
        val normal=AgentTeamProtocol.hook(key,false,null,emptyList())
        assertEquals(AgentLoopProtocol.capability(key),normal)
        assertFalse(normal.contains("A1"))
        assertFalse(normal.contains("Ana sohbet"))
        assertTrue(normal.contains(RelayProtocol.LOOP))
        assertEquals(1,Regex(Regex.escape(RelayProtocol.BEGIN)).findAll(normal).count())
        val project=AgentTeamProtocol.hook(key,true,null,emptyList())
        assertTrue(project.contains("A1'e yeni sohbet aç"))
        assertFalse(project.contains("Ajanların: ."))
        assertFalse(project.contains("A1'in hata kayıtlarını"))
        val active=AgentLoopProtocol.capability(key)+" Döngü etkin."
        assertEquals(active,AgentTeamProtocol.hook(key,true,null,emptyList(),active))
        val worker=AgentTeamProtocol.hook(key,true,"A2",emptyList(),active)
        assertTrue(worker.contains("Sonucumu ana sohbete ilet:"))
        assertFalse(worker.contains("A1'e yeni sohbet aç"))
        assertEquals(1,Regex(Regex.escape(RelayProtocol.BEGIN)).findAll(worker).count())
        for(prompt in listOf(normal,project,active,worker,AgentLoopProtocol.wakeMessage(key,1))){
            assertFalse(prompt.contains("[FB_START:"))
            assertFalse(prompt.contains("[FB_AGENT:"))
            assertFalse(prompt.contains("FB HELP"))
            assertFalse(prompt.contains("FB LOOP"))
        }
    }

    @Test fun naturalTeamCommandsKeepExistingPlanAndScope(){
        val plan=command("A1'e yeni sohbet aç ve şunu yapıştır: kodu incele","A2'ye yeni sohbet aç ve şunu yapıştır: doğrula",
            "A2'nin önce bitmesini beklediği ajanlar: A1")!!
        val assignments=AgentTeamProtocol.plan(plan)!!
        assertEquals(listOf("A1","A2"),assignments.map{it.role})
        assertEquals(setOf("A1"),assignments[1].after)
        val send=command("A2'ye şunu yapıştır: Sonucu kontrol et.")!!
        assertEquals("WAKE",send.op)
        assertEquals("A2",AgentTeamProtocol.target(send))
        assertEquals("Sonucu kontrol et.",AgentTeamProtocol.note(send))
        assertEquals("WAIT",command("A2 bitince cevabını bana ilet.")!!.op)
        assertEquals("CLOSE",command("A1'in sekmesini kapat.")!!.op)
        assertEquals("DONE",command("Sonucumu ana sohbete ilet: kanıt",worker=true)!!.op)
        assertEquals("WAIT",command("Ana sohbete beklediğimi söyle: dış sonuç",worker=true)!!.op)
        assertNull(command("A4'e şunu yapıştır: x"))
        assertNull(command("A1'e yeni sohbet aç ve şunu yapıştır: x",worker=true))
        assertNull(command("A1'e yeni sohbet aç ve şunu yapıştır: x","A2'ye yeni sohbet aç ve şunu yapıştır: y",
            "A1'in önce bitmesini beklediği ajanlar: A2","A2'nin önce bitmesini beklediği ajanlar: A1"))
        assertNull(command("A1'e şunu yapıştır: x",worker=true))
        assertNull(command("Sonucumu ana sohbete ilet: kanıt"))
        assertNull(RelayProtocol.parse("FB WAIT\nA1'e şunu yapıştır: y",false))
    }
    @Test fun wakeStateRequiresConfirmedDelivery(){
        assertEquals(AgentWork.WAITING,confirmedWakeState(AgentWork.WAITING,false))
        assertEquals(AgentWork.WORKING,confirmedWakeState(AgentWork.WAITING,true))
        assertEquals(AgentWork.BLOCKED,confirmedWakeState(AgentWork.BLOCKED,true))
        assertEquals(AgentWork.DONE,confirmedWakeState(AgentWork.DONE,true))
    }
    @Test fun relaySendResolvesStableAliasAfterHandoffAndRejectsForeignTarget(){
        val role="GPU optimizasyonu"
        val project="https://chatgpt.com/g/g-p-test/project"
        val rootUrl=project.removeSuffix("/project")+"/c/root"
        val oldUrl=project.removeSuffix("/project")+"/c/old"
        val newUrl=project.removeSuffix("/project")+"/c/new-worker"
        val w=AgentWorker(AgentAssignment("A2",role,"Measure GPU","",emptySet()),"worker",AgentWork.WORKING,oldUrl=oldUrl,boundUrl=newUrl)
        val cmd=command("A2'ye şunu yapıştır: Beyin kanonik görev yolu tasks/tamu-topdown-bootstrap.md. Mevcut görevi kullan.")!!
        assertEquals("WAKE",cmd.op)
        assertEquals("A2",AgentTeamProtocol.target(cmd))
        assertTrue(AgentTeamProtocol.note(cmd).startsWith("Beyin kanonik"))
        val team=AgentTeam("root",rootUrl,project,1000,listOf(w))
        assertTrue(team.allows("root",rootUrl,cmd))
        assertTrue(teamRouteAllowsSend(team,"worker",newUrl,false))
        assertFalse(teamRouteAllowsSend(team,"worker",oldUrl,false))
        assertFalse(team.allows("root",rootUrl,command("A3'e şunu yapıştır: test")!!))
        assertNull(command("GPU optimizasyonu'na şunu yapıştır: test"))
        assertFalse(team.copy(workers=listOf(w.copy(state=AgentWork.BLOCKED))).allows("root",rootUrl,cmd))
    }

    @Test fun parallelPlanAcceptsExactMarkdownGithubSelfLinksOnly(){
        val url="https://github.com/TheOsmanYILDIRIM/TAMU-Voxel"
        val assignments=plan("""{"agents":[{"id":"A1","role":"Android ve motor optimizasyonu","task":"Release APK hazırla","ref":"[$url]($url)","after":[],"delaySeconds":0,"reasoning":"high"},{"id":"A2","role":"GPU optimizasyonu","task":"GPU ölç","ref":"[$url]($url)","after":[],"delaySeconds":0,"reasoning":"high"},{"id":"A3","role":"CPU ve FPS takılma optimizasyonu","task":"CPU ölç","ref":"[$url]($url)","after":[],"delaySeconds":0,"reasoning":"high"}]}""")!!
        assertEquals(3,assignments.size)
        assertTrue(assignments.all{it.ref==url&&it.reasoning=="high"&&it.after.isEmpty()})
        for(bad in listOf("[$url](https://evil.test/a/b)","[repository]($url)","[https://evil.test/a/b](https://evil.test/a/b)","[$url]($url) extra","[$url]($url?x=1)")){
            assertNull(plan("""{"agents":[{"id":"A1","role":"Test","task":"x","ref":"$bad"}]}"""))
        }
        assertEquals(url,plan("""{"agents":[{"id":"A1","role":"Test","task":"x","ref":"$url"}]}""")!!.single().ref)
    }

    @Test fun invalidPlansRejectCyclesDuplicatesAndWrongReferences(){
        assertNull(plan("""{"agents":[{"id":"A1","role":"Code","task":"x","after":["A2"]},{"id":"A2","role":"Review","task":"y","after":["A1"]}]}"""))
        assertNull(plan("""{"agents":[{"id":"A1","role":"Code","task":"x"},{"id":"A1","role":"Review","task":"y"}]}"""))
        assertNull(plan("""{"agents":[{"id":"A1","role":"Code","task":"x","ref":"https://evil.test/a/b"}]}"""))
        assertNull(plan("""{"agents":[{"id":"A1","role":"Code","task":"x","after":["A3"]}]}"""))
    }

    @Test fun fourChatScenarioChecksLiveCommandGatesAndDependencyOrder(){
        val project="https://chatgpt.com/g/g-p-one/project"
        val chat=project.removeSuffix("/project")+"/c/"
        val assignments=plan("""{"agents":[{"id":"A1","role":"Code","task":"Implement"},{"id":"A2","role":"Research","task":"Check"},{"id":"A3","role":"Review","task":"Review","after":["A1","A2"]}]}""")!!
        var t=AgentTeam("root",chat+"root",project,1000,assignments.map{AgentWorker(it,window=it.id)})
        fun step(id:String,state:AgentWork){t=t.replace(t.worker(id)!!.copy(state=state,boundUrl=if(state==AgentWork.WORKING)chat+id else t.worker(id)!!.boundUrl))}
        fun allowed(id:String,op:String,payload:String="{}",url:String=chat+id)=t.allows(id,url,parse(op,payload)!!)
        assertEquals(listOf("A1","A2"),t.ready().map{it.assignment.id})
        assertFalse(allowed("A1","DONE"))
        assertFalse(allowed("root","RECOVER","""{"id":"A3"}"""))
        assertFalse(allowed("root","HANDOFF","""{"id":"A3"}"""))
        step("A1",AgentWork.HANDSHAKE);step("A2",AgentWork.HANDSHAKE)
        assertFalse(allowed("A1","DONE"));assertFalse(t.canDeliver("A1"))
        assertTrue(allowed("A1","READY"));assertTrue(allowed("A2","READY"))
        assertFalse(allowed("A1","READY",url="https://chatgpt.com/g/g-p-other/c/A1"))
        step("A1",AgentWork.WORKING);step("A2",AgentWork.WORKING)
        assertTrue(allowed("A1","SIGNAL","""{"id":"A2"}"""))
        assertFalse(allowed("A1","SIGNAL","""{"id":"A1"}"""))
        assertFalse(allowed("A1","INSPECT","""{"id":"A2"}"""))
        assertFalse(allowed("root","STOP","""{"id":"A9"}"""))
        assertTrue(allowed("root","INSPECT","""{"id":"A1","kind":"LOG"}"""))
        assertTrue(allowed("root","INSPECT","""{"kind":"TABS"}"""))
        assertFalse(allowed("A1","INSPECT","""{"kind":"TABS"}"""))
        assertFalse(allowed("root","INSPECT","""{"kind":"TABS"}""",url=chat+"other"))
        assertFalse(allowed("root","DONE"))
        assertTrue(allowed("A1","DONE"));step("A1",AgentWork.DONE)
        assertFalse(t.canDeliver("A1"));assertFalse(t.ready().any{it.assignment.id=="A3"})
        assertTrue(allowed("A2","DONE"));step("A2",AgentWork.DONE)
        assertEquals(listOf("A3"),t.ready().map{it.assignment.id})
        step("A3",AgentWork.HANDSHAKE);assertTrue(allowed("A3","READY"))
        step("A3",AgentWork.WORKING);assertTrue(allowed("A3","DONE"))
        step("A3",AgentWork.DONE);assertTrue(allowed("root","DONE"))
        assertFalse(t.copy(closed=true).allows("root",chat+"root",parse("WAIT")!!))
    }
    @Test fun offlineHandoffApprovalAndRetryBoundaries(){
        val project="https://chatgpt.com/g/g-p-one/project"
        val chat=project.removeSuffix("/project")+"/c/"
        val a=AgentAssignment("A1","Code","Implement","",emptySet())
        val old=AgentWorker(a,"child",AgentWork.WAITING,online=false)
        val t=AgentTeam("root",chat+"root",project,1000,listOf(old))
        assertFalse(t.canDeliver("child"));assertTrue(t.copy(workers=listOf(old.copy(online=true))).canDeliver("child"))
        assertTrue(t.active(999,true,chat+"root"))
        assertFalse(t.active(1000,true,chat+"root"));assertFalse(t.active(999,false,chat+"root"));assertFalse(t.active(999,true,chat+"elsewhere"))
        val recovering=old.copy(state=AgentWork.HANDSHAKE,online=true,oldUrl=chat+"old",attempts=1,checkpoint="commit abc")
        val resumed=t.replace(recovering)
        assertFalse(resumed.allows("child",chat+"old",parse("READY")!!))
        // A /c/new placeholder has no confirmed conversation identity.
        assertFalse(resumed.allows("child",chat+"new",parse("READY")!!))
        assertTrue(resumed.allows("child",chat+"replacement-42",parse("READY")!!))
        assertTrue(resumed.allows("root",chat+"root",parse("HANDOFF","""{"id":"A1"}""")!!))
        assertFalse(resumed.replace(recovering.copy(attempts=2)).allows("root",chat+"root",parse("RECOVER","""{"id":"A1"}""")!!))
        assertTrue(teamMayRetry(false,0));assertFalse(teamMayRetry(false,1));assertFalse(teamMayRetry(true,0))
        assertFalse(t.replace(old.copy(state=AgentWork.STOPPED)).allows("root",chat+"root",parse("DONE")!!))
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
    @Test fun currentAssignmentHasNoRetiredIdentityHandshake(){
        val reference="https://github.com/example/project/issues/1"
        val message=OrchestratorProtocol.assignmentMessage(OrchestratorProtocol.Assignment("A1",reference))
        assertTrue(message.startsWith("A1, şu görevi yürüt: "+reference))
        assertTrue(message.contains(OrchestratorProtocol.RULES))
        assertFalse(message.contains("[FB_"))
        assertFalse(message.contains(key))
        assertFalse(message.contains("Hazırım, görevimi bekliyorum."))
    }

    @Test fun identityEvidenceMatchesWebViewFormatsAndExactKey(){
        val home="https://chatgpt.com/g/g-p-test/project"
        val ticket=AgentIdentityTicket(home,home,key,"unique identity",1000L)
        assertTrue(ticket.acceptsReadyText("Hazırım, görevimi bekliyorum."))
        assertTrue(ticket.acceptsReadyText("FB READY"))
        assertTrue(ticket.acceptsReadyText("[FB_TEAM:"+key+":READY:{}]"))
        assertFalse(ticket.acceptsReadyText("[FB_TEAM:"+"f".repeat(32)+":READY:{}]"))
        assertFalse(ticket.acceptsReadyText("FB READY\nFB DONE"))
        assertFalse(ticket.acceptsReadyText("FB READY "))
        assertFalse(ticket.copy(key="invalid").acceptsReadyText("FB READY"))
    }
    @Test fun staleRecoveryCannotReloadOrBlockLaterWorkerState(){
        val assignment=AgentAssignment("A1","Code","Implement","",emptySet())
        val w=AgentWorker(assignment,"child",AgentWork.RECOVERING,attempts=1)
        assertTrue(w.matchesRecovery(1))
        assertFalse(w.matchesRecovery(2))
        assertFalse(w.copy(attempts=2).matchesRecovery(1))
        for(state in AgentWork.entries.filter{it!=AgentWork.RECOVERING}){
            assertFalse(w.copy(state=state).matchesRecovery(1))
        }
    }
    @Test fun identityTicketOnlyAcceptsEstablishedSameProjectBeforeDeadline(){
        val home="https://chatgpt.com/g/g-p-test/project"
        val ticket=AgentIdentityTicket(home,home,key,"unique identity",1000L)
        assertTrue(ticket.accepts("https://chatgpt.com/g/g-p-test/c/created",999L))
        assertFalse(ticket.accepts(home,999L))
        assertFalse(ticket.accepts("https://chatgpt.com/g/g-p-test/c/new",999L))
        assertFalse(ticket.accepts("https://chatgpt.com/g/g-p-other/c/created",999L))
        assertFalse(ticket.accepts("https://chatgpt.com/g/g-p-test/c/created",1000L))
    }

    @Test fun deliveryTicketIsBoundToExactConversationAndDeadline(){
        val project="https://chatgpt.com/g/g-p-test/project"
        val url="https://chatgpt.com/g/g-p-test/c/worker"
        val ticket=AgentDeliveryTicket(url,project,key,"header",1000L)
        assertTrue(ticket.accepts(url,999L))
        assertTrue(ticket.accepts(url+"?view=1",999L))
        assertFalse(ticket.accepts(url,1000L))
        assertFalse(ticket.accepts(url.replace("worker","other"),999L))
        assertFalse(ticket.accepts(project,999L))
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
    @Test fun compactDockStatusUsesWorkerStateNotChatPhase(){
        val a=AgentAssignment("A1","Test","Verify","",emptySet())
        val w=AgentWorker(a,"child",AgentWork.WORKING)
        assertEquals(AgentDockStatus.WORKING,agentDockStatus(w))
        assertEquals(AgentDockStatus.WAITING,agentDockStatus(w.copy(state=AgentWork.WAITING)))
        assertEquals(AgentDockStatus.BLOCKED,agentDockStatus(w.copy(state=AgentWork.BLOCKED)))
        assertEquals(AgentDockStatus.OFFLINE,agentDockStatus(w.copy(online=false)))
        assertEquals(AgentDockStatus.DONE,agentDockStatus(w.copy(state=AgentWork.DONE,online=false)))
        assertEquals(AgentDockStatus.STOPPED,agentDockStatus(null))
    }

    @Test fun routeTransitionOnlyWaitsAndNeverGrantsOutsideProject(){
        val project="https://chatgpt.com/g/g-p-one/project"
        val ticket=AgentIdentityTicket(project,project,key,"identity",120000L)
        val alias="https://chatgpt.com/g/g-p-one"
        val established=alias+"/c/abc"
        val w=AgentWorker(AgentAssignment("A1","Test","x","",emptySet()),"child",AgentWork.HANDSHAKE)
        for(url in listOf(alias,alias+"/c/new","https://chatgpt.com/","https://chatgpt.com/g/g-p-one/new","https://chatgpt.com/c/new","https://chatgpt.com/c/abc","https://chatgpt.com/g/g-p-one/project/c/new")){
            assertEquals(AgentTabRoute.WAIT,agentTabRoute(project,w,url,ticket))
            assertEquals(AgentTabRoute.WAIT,agentTabRoute(project,w.copy(state=AgentWork.OPENING),url,null))
            assertEquals(AgentTabRoute.WAIT,agentTabRoute(project,w.copy(state=AgentWork.WORKING,boundUrl=established),url,null))
            assertFalse(AgentProject.same(project,url))
            assertFalse(ticket.accepts(url,1000))
        }
        for(url in listOf("https://chatgpt.com/g/g-p-other/c/new","https://chatgpt.com/g/g-p-other","https://evil.test/c/abc","https://chatgpt.com@evil.test/c/abc","https://chat.openai.com/c/abc")){
            assertEquals(AgentTabRoute.WRONG,agentTabRoute(project,w,url,ticket))
            assertEquals(AgentTabRoute.WRONG,agentTabRoute(project,w.copy(state=AgentWork.OPENING),url,null))
            assertFalse(AgentProject.same(project,url))
        }
        assertEquals(AgentTabRoute.VERIFIED,agentTabRoute(project,w,established,ticket))
        assertEquals(AgentTabRoute.WAIT,agentTabRoute(project,w,project,ticket))
        assertFalse(ticket.accepts(established,120000))
        assertTrue(ticket.accepts(established,1000))
        assertTrue(AgentProject.sameConversation(established,established+"?view=1#bottom"))
        assertFalse(AgentProject.sameConversation(established,alias+"/c/other"))
    }

    @Test fun parallelTabsKeepSeparateReadinessAndExactConversationBinding(){
        val project="https://chatgpt.com/g/g-p-one/project"
        val aUrl=project.removeSuffix("/project")+"/c/aaa"
        val bUrl=project.removeSuffix("/project")+"/c/bbb"
        val a=AgentWorker(AgentAssignment("A1","Code","x","",emptySet()),"a",AgentWork.WORKING,boundUrl=aUrl)
        val b=AgentWorker(AgentAssignment("A2","Test","y","",emptySet()),"b",AgentWork.HANDSHAKE)
        val ticket=AgentIdentityTicket(project,project,key,"unique",120000)
        val team=AgentTeam("root",project.removeSuffix("/project")+"/c/root",project,1000000,listOf(a,b))
        val ga=AgentTabGate();val gb=AgentTabGate()
        assertFalse(ga.observe(team.deadline,1,aUrl,agentTabRoute(project,a,aUrl,null),true,1000))
        assertFalse(gb.observe(team.deadline,1,"https://chatgpt.com/",agentTabRoute(project,b,"https://chatgpt.com/",ticket),false,1000))
        assertTrue(ga.observe(team.deadline,1,aUrl,AgentTabRoute.VERIFIED,true,2000))
        assertTrue(ga.ready(team.deadline,1,aUrl));assertFalse(gb.ready(team.deadline,1,bUrl))
        assertFalse(gb.observe(team.deadline,2,bUrl,agentTabRoute(project,b,bUrl,ticket),true,3000))
        assertTrue(gb.observe(team.deadline,2,bUrl,AgentTabRoute.VERIFIED,true,4000))
        assertFalse(teamRouteAllowsSend(team,"b",bUrl,false))
        val bound=team.replace(b.copy(state=AgentWork.WORKING,boundUrl=bUrl))
        assertTrue(teamRouteAllowsSend(bound,"b",bUrl,false))
        assertFalse(teamRouteAllowsSend(bound,"b",aUrl,false))
        assertFalse(bound.allows("b",aUrl,parse("DONE")!!))
        assertTrue(bound.allows("b",bUrl,parse("DONE")!!))
        assertEquals(AgentTabRoute.WRONG,agentTabRoute(project,bound.member("b")!!,aUrl,null))
        assertFalse(gb.observe(team.deadline,3,"https://chatgpt.com/c/bbb",AgentTabRoute.WAIT,false,5000))
        assertFalse(gb.routeExpired(124999));assertTrue(gb.routeExpired(125000))
        assertFalse(gb.observe(team.deadline,4,bUrl,AgentTabRoute.VERIFIED,true,126000))
        assertTrue(gb.observe(team.deadline,4,bUrl,AgentTabRoute.VERIFIED,true,127000))
        assertFalse(gb.routeExpired(127000))
        assertFalse(gb.ready(team.deadline+1,4,bUrl))
        assertFalse(gb.ready(team.deadline,5,bUrl))
    }
}
