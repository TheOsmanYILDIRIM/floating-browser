package com.osman.floatingbrowser
import org.junit.Assert.*
import org.junit.Test
class SmartLoopTest{
    private fun relay(text:String,key:String,step:Int?)=
        RelayProtocol.canonical(RelayProtocol.parse(RelayProtocol.BEGIN+"\n"+text+"\n"+RelayProtocol.END,false),key,step)
    @Test fun naturalLoopCommandsNormalizeOnlyWithCurrentContext(){
        val k="0123456789abcdef0123456789abcdef"
        val start=relay("60 saniye sonra bana tekrar yaz.",k,null)!!
        assertEquals(60L,AgentLoopProtocol.parseStart(start,k)!!.seconds)
        assertEquals("NEED_USER",AgentLoopProtocol.parse(relay("Yanıtımı bekle.",k,2)!!,k,2)!!.action)
        assertNull(relay("Döngüyü tamamla.",k,null))
        assertNull(relay("9 saniye sonra bana tekrar yaz.",k,2))
        assertNull(relay("FB HELP\nFB LOOP 60",k,2))
        assertNull(relay("FB LOOP 60",k,null))
    }
    private val url="https://chatgpt.com/c/abc"
    private fun spec(trigger:LoopTrigger=LoopTrigger.after_reply,until:String="^DONE$")=LoopSpec("Task","Continue",trigger,5000,until,60000,3)
    private fun run(spec:LoopSpec=spec())=LoopRun("token",spec,url,60000,5000)
    private fun reply(rev:Int,text:String="Working",truncated:Boolean=false)=CompletedReply(url,rev,text,truncated)
    @Test fun naturalLoopRunsTwoVerifiedWakeStepsAndEndsWithoutReplay(){
        val key="0123456789abcdef0123456789abcdef"
        fun answer(rev:Int,user:String,body:String)=CompletedReply(url,rev,body,false,userMessageId=user)
        val startBody=RelayProtocol.BEGIN+"\n\n10 saniye sonra bana tekrar yaz.\n\n"+RelayProtocol.END
        val start=RelayProtocol.canonical(RelayProtocol.parse(startBody,false),key,null)!!
        val startDelay=AgentLoopProtocol.parseStart(start,key)!!.seconds
        val initial=run().copy(agentKey=key,deadline=120000,seen=1,due=1000+startDelay*1000,
            agentWaiting=true,waitStarted=1000,agentUserId="u0")
        val startReply=answer(1,"u0",start)
        assertFalse(loopDecision(initial,10999,Phase.READY,startReply).send)
        val first=loopDecision(initial,11000,Phase.READY,startReply)
        assertTrue(first.send)
        assertFalse(loopDecision(first.run,12000,Phase.READY,startReply).send)
        val confirmed=loopSent(first.run,12000,"")
        val raw=answer(2,"u1",RelayProtocol.BEGIN+" 10 saniye sonra bana tekrar yaz. "+RelayProtocol.END)
        assertTrue(loopTeamWakeProof(confirmed,13000,key,raw,1))
        assertFalse(loopTeamWakeProof(confirmed,13000,key,raw,2))
        assertFalse(loopTeamWakeProof(confirmed,13000,key,raw.copy(userMessageId="u0"),1))
        val nextReply=raw.copy(text=RelayProtocol.canonical(RelayProtocol.parse(raw.text,false),key,confirmed.count)!!)
        val next=loopDecision(confirmed,13000,Phase.READY,nextReply)
        assertEquals(23000L,next.run.due)
        assertFalse(next.send)
        val second=loopDecision(next.run,23000,Phase.READY,nextReply)
        assertTrue(second.send)
        val sent=loopSent(second.run,24000,"")
        val end=answer(3,"u2",RelayProtocol.BEGIN+"\nDöngüyü tamamla.\n"+RelayProtocol.END)
        assertTrue(loopTeamWakeProof(sent,25000,key,end,2))
        val endReply=end.copy(text=RelayProtocol.canonical(RelayProtocol.parse(end.text,false),key,sent.count)!!)
        val finished=loopDecision(sent,25000,Phase.READY,endReply)
        assertEquals(LoopStatus.DONE,finished.run.status)
        assertEquals(2,finished.run.count)
        assertFalse(loopDecision(finished.run,60000,Phase.READY,endReply).send)
    }
    @Test fun exactSameRouteWakeCanRebaseNewDocumentWithoutReplayingOldTurn(){
        val key="0123456789abcdef0123456789abcdef"
        val loop=run().copy(agentKey=key,count=2,seen=8,sent=8,agentUserId="previous",note="Send confirmed")
        val receipt=LiveSendReceipt("attempt",url,"natural wake",key,2,"generation",before="previous",armed=true,documentEpoch=1)
        val reply=CompletedReply(url,1,"natural command",false,userMessageId="new")
        assertTrue(preserveWakeDocument(loop,receipt,url,1))
        assertFalse(preserveWakeDocument(loop,receipt,url+"2",1))
        assertFalse(preserveWakeDocument(loop.copy(note="Agent wake scheduled",agentWaiting=true),receipt,url,1))
        assertFalse(preserveWakeDocument(loop.copy(status=LoopStatus.PAUSED,note="Paused by user"),receipt,url,1))
        assertFalse(preserveWakeDocument(loop.copy(status=LoopStatus.PAUSED,note="Approval required"),receipt,url,1))
        val rebased=rebaseWakeDocument(loop,receipt,"attempt",2,1,reply,2)
        assertEquals(-1,rebased.sent);assertEquals(-1,rebased.seen)
        assertEquals(loop.count,rebased.count);assertEquals(loop.deadline,rebased.deadline)
        assertTrue(loopTeamWakeProof(rebased,1,key,reply,2))
        assertEquals(loop,rebaseWakeDocument(loop,receipt,"different",2,1,reply,2))
        assertEquals(loop,rebaseWakeDocument(loop,receipt,"attempt",1,1,reply,2))
        assertEquals(loop,rebaseWakeDocument(loop,receipt,"attempt",2,1,reply.copy(userMessageId="previous"),2))
        assertEquals(loop,rebaseWakeDocument(loop,receipt,"attempt",2,1,reply,1))
        val pending=loop.copy(count=1,pending=true,note="Sending")
        assertTrue(preserveWakeDocument(pending,receipt,url,1))
        assertEquals(pending,rebaseWakeDocument(pending,receipt,"attempt",2,1,reply,2))
    }
    @Test fun onlyCurrentConfirmedLoopWakeCanGrantExistingTeamCommand(){
        val key="0123456789abcdef0123456789abcdef"
        val loop=run().copy(agentKey=key,count=2,sent=4,agentUserId="previous")
        val answer=CompletedReply(url,5,"FB DONE result",false,userMessageId="new")
        assertTrue(loopTeamWakeProof(loop,1,key,answer,2))
        assertFalse(loopTeamWakeProof(loop,1,key,answer,1))
        assertFalse(loopTeamWakeProof(loop.copy(pending=true),1,key,answer,2))
        assertFalse(loopTeamWakeProof(loop,60000,key,answer,2))
        assertFalse(loopTeamWakeProof(loop,1,key,answer.copy(userMessageId="previous"),2))
        assertFalse(loopTeamWakeProof(loop,1,key,answer.copy(url=url+"2"),2))
        assertFalse(loopTeamWakeProof(loop.copy(status=LoopStatus.PAUSED,note="Approval required"),1,key,answer,2))
        assertFalse(loopTeamWakeProof(loop.copy(status=LoopStatus.PAUSED,note="Paused by user"),1,key,answer,2))
        val uncertain=loop.copy(status=LoopStatus.PAUSED,note="Agent send paused: no receipt")
        assertTrue(loopTeamWakeProof(uncertain,1,key,answer,2))
        assertFalse(loopTeamWakeProof(uncertain,1,key,answer,1))
    }
    @Test fun taskBadgeIsScopedToItsOwnConversation(){
        val session=Session(start=url)
        try{
            SmartLoops.runs[session.id]=run()
            assertEquals(LoopStatus.RUNNING,SmartLoops.visibleRun(session)?.status)
            SmartLoops.runs[session.id]=run().copy(status=LoopStatus.DONE)
            assertEquals(LoopStatus.DONE,SmartLoops.visibleRun(session)?.status)
            session.url="https://chatgpt.com/c/other"
            assertNull(SmartLoops.visibleRun(session))
        }finally{SmartLoops.runs.remove(session.id)}
    }
    @Test fun agentProtocolRequiresExactKeyStepAndFinalLine(){
        val k="0123456789abcdef0123456789abcdef"
        val cmd="[FB_AGENT:"+k+":0:WAKE:45]"
        assertEquals(45L,AgentLoopProtocol.parse("Build queued\n"+cmd,k,0)?.seconds)
        assertNull(AgentLoopProtocol.parse(cmd,k,1))
        assertNull(AgentLoopProtocol.parse(cmd,"ffffffffffffffffffffffffffffffff",0))
        assertNull(AgentLoopProtocol.parse(cmd+"\nextra",k,0))
        assertNull(AgentLoopProtocol.parse(">"+cmd,k,0))
        assertNull(AgentLoopProtocol.parse("\u0060\u0060\u0060\n"+cmd,k,0))
        assertNull(AgentLoopProtocol.parse(cmd+"\n"+cmd,k,0))
        assertNull(AgentLoopProtocol.parse(cmd.replace("45]","1]"),k,0))
        assertNull(AgentLoopProtocol.parse(cmd.replace("45]","3601]"),k,0))
        assertTrue(AgentLoopProtocol.compactSetupPrompt(k,3,120000).contains("2 dk"))
        assertTrue(AgentLoopProtocol.compactSetupPrompt(k,3,120000).contains("Gönderim adedi sınırlı değil"))
        assertTrue(AgentLoopProtocol.wakeMessage(k,2).startsWith("Önceki görevi kontrol et. "))
        assertEquals(AgentLoopProtocol.wakeMessage(k,2),AgentLoopProtocol.wakeMessage("f".repeat(32),3))
        assertFalse(AgentLoopProtocol.wakeMessage(k,2).contains("[FB_"))
    }
    @Test fun manualRunAndHookUseOneKeyAndStopRestoresFreshStart(){
        val cap="0123456789abcdef0123456789abcdef"
        val key="ffffffffffffffffffffffffffffffff"
        val active=run().copy(agentKey=key,note="Agent waiting for setup",deadline=120000)
        assertEquals(key,AgentLoopProtocol.commandKey(cap,active))
        val hook=AgentLoopProtocol.compactActiveHook(active,1000)!!
        assertTrue(hook.contains(AgentLoopProtocol.instruction()))
        assertFalse(hook.contains(key))
        assertFalse(hook.contains("[FB_"))
        assertTrue(hook.contains(RelayProtocol.LOOP))
        assertFalse(hook.contains(cap))
        assertFalse(hook.contains("[FB_START:"))
        assertFalse(hook.contains("[FB_TEAM:"))
        assertTrue(AgentLoopProtocol.compactSetupPrompt(key,3,120000).startsWith(AgentLoopProtocol.instruction()))
        assertFalse(AgentLoopProtocol.compactSetupPrompt(key,3,120000).contains(key))
        val wrong=reply(1,"[FB_START:"+cap+":WAKE:10]")
        assertEquals(active,loopDecision(active,1000,Phase.READY,wrong).run)
        val correct=reply(2,"[FB_AGENT:"+key+":0:WAKE:10]")
        val scheduled=loopDecision(active,1000,Phase.READY,correct).run
        assertTrue(scheduled.agentWaiting)
        assertEquals(11000L,scheduled.due)
        val stopped=scheduled.copy(status=LoopStatus.STOPPED)
        assertEquals(cap,AgentLoopProtocol.commandKey(cap,stopped))
        assertNull(AgentLoopProtocol.compactActiveHook(stopped,2000))
        assertFalse(loopDecision(stopped,11000,Phase.READY,correct).send)
        assertNull(AgentLoopProtocol.parseStart(correct.text,cap))
        assertEquals(10L,AgentLoopProtocol.parseStart("[FB_START:"+cap+":WAKE:10]",cap)?.seconds)
        val paused=active.copy(status=LoopStatus.PAUSED,note="Paused by user")
        assertFalse(AgentLoopProtocol.compactActiveHook(paused,1000)!!.contains("[FB_AGENT:"))
        val needsUser=active.copy(status=LoopStatus.PAUSED,note="Agent needs user")
        assertEquals(key,AgentLoopProtocol.commandKey(cap,needsUser))
        assertTrue(AgentLoopProtocol.compactActiveHook(needsUser,1000)!!.contains(AgentLoopProtocol.instruction()))
        assertFalse(AgentLoopProtocol.compactActiveHook(needsUser,1000)!!.contains(key))
    }
    @Test fun mixedProtocolCommandsCannotScheduleWake(){
        val k="0123456789abcdef0123456789abcdef"
        val wake="[FB_AGENT:"+k+":0:WAKE:10]"
        assertNull(AgentLoopProtocol.parse("[FB_TEAM:"+k+":WAIT:{}]\n"+wake,k,0))
        assertNull(AgentLoopProtocol.parse("[FB_START:"+k+":WAKE:10]\n"+wake,k,0))
        assertNull(AgentLoopProtocol.parseStart("[FB_TEAM:"+k+":WAIT:{}]\n[FB_START:"+k+":WAKE:10]",k))
    }
    @Test fun globalAgentOffByDefaultRejectsAutomaticStart(){
        val k="0123456789abcdef0123456789abcdef"
        val session=Session(start=url)
        assertFalse(SmartLoops.agentEnabled)
        assertFalse(SmartLoops.startFromReply(session,reply(1,"[FB_START:"+k+":WAKE:10]").copy(userMessageId="user-1"),k))
        assertNull(SmartLoops.runs[session.id])
    }
    @Test fun automaticStartRequiresOneExactFinalCommandAndValidDelay(){
        val k="0123456789abcdef0123456789abcdef"
        val start="[FB_START:"+k+":WAKE:10]"
        assertEquals(10L,AgentLoopProtocol.parseStart("Working\n"+start,k)?.seconds)
        assertNull(AgentLoopProtocol.parseStart(start,"ffffffffffffffffffffffffffffffff"))
        assertNull(AgentLoopProtocol.parseStart(start+"\nOther text",k))
        assertNull(AgentLoopProtocol.parseStart(start+"\n"+start,k))
        assertNull(AgentLoopProtocol.parseStart(start.replace("10]","9]"),k))
        assertNull(AgentLoopProtocol.parseStart("[FB_AGENT:"+k+":0:WAKE:10]",k))
        assertEquals(AgentLoopProtocol.instruction(),AgentLoopProtocol.capability(k))
        assertFalse(AgentLoopProtocol.capability(k).contains(k))
        assertFalse(AgentLoopProtocol.capability(k).contains("[FB_"))
    }
    @Test fun aiStopIsNotTaskCompletion(){
        val k="0123456789abcdef0123456789abcdef"
        val r=run().copy(agentKey=k,deadline=120000)
        val d=loopDecision(r,1000,Phase.READY,reply(1,"[FB_AGENT:"+k+":0:STOP]"))
        assertEquals(LoopStatus.STOPPED,d.run.status)
        assertFalse(d.send)
    }
    @Test fun agentWakeSchedulesOnceAndStopsOnMissingOrUserCommand(){
        val k="0123456789abcdef0123456789abcdef"
        val r=run().copy(agentKey=k,deadline=120000)
        val wake=reply(1,"[FB_AGENT:"+k+":0:WAKE:10]")
        val scheduled=loopDecision(r,1000,Phase.READY,wake)
        assertFalse(scheduled.send);assertEquals(11000L,scheduled.run.due)
        assertFalse(loopDecision(scheduled.run,10999,Phase.READY,wake).send)
        val send=loopDecision(scheduled.run,11000,Phase.READY,wake)
        assertTrue(send.send)
        assertFalse(loopDecision(send.run,12000,Phase.READY,wake).send)
        val sent=loopSent(send.run,12000,"")
        assertFalse(loopDecision(sent,22000,Phase.READY,wake).send)
        assertEquals(LoopStatus.PAUSED,loopDecision(sent,23000,Phase.READY,reply(2,"No control line")).run.status)
        assertEquals(LoopStatus.PAUSED,loopDecision(sent,23000,Phase.READY,reply(2,"[FB_AGENT:"+k+":1:NEED_USER]")).run.status)
        assertEquals(LoopStatus.DONE,loopDecision(sent,23000,Phase.READY,reply(2,"[FB_AGENT:"+k+":1:DONE]")).run.status)
        assertEquals(LoopStatus.PAUSED,loopDecision(sent,23000,Phase.ACTION,null).run.status)
    }
    @Test fun protocolPauseCanResumeOnNewUserTurnWithoutSeparateGrant(){
        val k="0123456789abcdef0123456789abcdef"
        val r=run().copy(agentKey=k,count=1,seen=1,sent=1,deadline=120000)
        val bad=reply(2,"No command").copy(userMessageId="old")
        val paused=loopDecision(r,1000,Phase.READY,bad).run
        assertTrue(paused.protocolPaused())
        assertEquals(k,AgentLoopProtocol.commandKey("other",paused))
        assertTrue(AgentLoopProtocol.compactActiveHook(paused,1000)!!.contains(RelayProtocol.LOOP))
        val wake=reply(3,"[FB_AGENT:"+k+":1:WAKE:10]").copy(userMessageId="new")
        assertEquals(LoopStatus.RUNNING,loopDecision(paused,2000,Phase.READY,wake).run.status)
        assertEquals(paused,loopDecision(paused,2000,Phase.READY,wake.copy(userMessageId="old"),true).run)
        val resumed=loopDecision(paused,2000,Phase.READY,wake,true)
        assertFalse(resumed.send);assertEquals(LoopStatus.RUNNING,resumed.run.status)
        assertEquals(1,resumed.run.count);assertEquals(120000L,resumed.run.deadline);assertEquals(12000L,resumed.run.due)
        val manual=paused.copy(note="Paused by user")
        assertEquals(manual,loopDecision(manual,2000,Phase.READY,wake,true).run)
        assertEquals(LoopStatus.STOPPED,loopDecision(paused,120000,Phase.READY,wake,true).run.status)
    }
    @Test fun automatedSendPauseCanContinueOnNewUserTurnWithoutReplayingOrResetting(){
        val k="0123456789abcdef0123456789abcdef"
        val original=run(spec().copy(maxRuns=30)).copy(agentKey=k,pending=true,seen=1,sent=1,count=2,deadline=120000,agentUserId="old")
        val paused=loopSent(original,1000,"uncertain")
        assertTrue(paused.sendPaused());assertEquals(3,paused.count)
        assertTrue(AgentLoopProtocol.compactActiveHook(paused,2000)!!.contains("Otomatik duraklama"))
        assertFalse(AgentLoopProtocol.compactActiveHook(paused,2000)!!.contains("Sürdür seçilmeden"))
        val next=reply(2,relay("30 saniye sonra bana tekrar yaz.",k,3)!!).copy(userMessageId="new")
        assertEquals(LoopStatus.RUNNING,loopDecision(paused,2000,Phase.READY,next).run.status)
        assertEquals(paused,loopDecision(paused,2000,Phase.READY,next.copy(userMessageId="old"),true).run)
        val resumed=loopDecision(paused,2000,Phase.READY,next,true)
        assertEquals(LoopStatus.RUNNING,resumed.run.status);assertFalse(resumed.send)
        assertEquals(3,resumed.run.count);assertEquals(original.deadline,resumed.run.deadline)
        assertEquals(32000L,resumed.run.due)
        val manual=paused.copy(note="Paused by user")
        assertEquals(manual,loopDecision(manual,2000,Phase.READY,next,true).run)
        assertTrue(AgentLoopProtocol.compactActiveHook(manual,2000)!!.contains("elle duraklattı"))
    }
    @Test fun expiredAndInvalidatedLoopsNeverBlockFreshStartOrReplay(){
        val k="0123456789abcdef0123456789abcdef"
        val fresh="ffffffffffffffffffffffffffffffff"
        val old=run().copy(agentKey=k,status=LoopStatus.PAUSED,note="Agent needs user",deadline=1000)
        assertFalse(old.blocksNewStart(1000));assertNull(AgentLoopProtocol.compactActiveHook(old,1000))
        assertEquals(fresh,AgentLoopProtocol.commandKey(fresh,old,1000))
        assertEquals(LoopStatus.STOPPED,loopDecision(old,1000,Phase.READY,null).run.status)
        assertTrue(old.copy(pending=true).blocksNewStart(1000))
        val route=old.copy(deadline=120000,note="Page changed; verify chat before restarting")
        assertFalse(route.blocksNewStart(2000));assertNull(AgentLoopProtocol.compactActiveHook(route,2000))
        assertTrue(route.copy(note="Approval required").blocksNewStart(2000))
        assertTrue(route.copy(note="Paused by user").blocksNewStart(2000))
        assertTrue(AgentLoopProtocol.compactSetupPrompt(k,30,120000).contains(RelayProtocol.LOOP))
    }

    @Test fun needUserResumesSameKeyAndStepOnlyWithNewAnswer(){
        val k="0123456789abcdef0123456789abcdef"
        val r=run().copy(agentKey=k,count=1,seen=1,sent=1,deadline=120000)
        val need=reply(2,"[FB_AGENT:"+k+":1:NEED_USER]").copy(userMessageId="u1")
        val paused=loopDecision(r,1000,Phase.READY,need).run
        assertTrue(paused.waitingForUser())
        val wake=reply(3,"[FB_AGENT:"+k+":1:WAKE:10]").copy(userMessageId="u2")
        assertEquals(paused,loopDecision(paused,2000,Phase.READY,need).run)
        assertEquals(paused,loopDecision(paused,2000,Phase.READY,wake.copy(userMessageId="u1")).run)
        assertEquals(paused,loopDecision(paused,2000,Phase.READY,wake.copy(userMessageId="")).run)
        assertEquals(paused,loopDecision(paused,2000,Phase.READY,wake.copy(text="[FB_AGENT:"+k+":2:WAKE:10]")).run)
        val resumed=loopDecision(paused,2000,Phase.READY,wake)
        assertFalse(resumed.send);assertEquals(LoopStatus.RUNNING,resumed.run.status)
        assertEquals(k,resumed.run.agentKey);assertEquals(1,resumed.run.count)
        assertEquals(12000L,resumed.run.due)
        assertTrue(loopDecision(resumed.run,12000,Phase.READY,wake).send)
        val native=loopDecision(paused.copy(agentUserAnswered=true),2000,Phase.READY,wake.copy(userMessageId=""))
        assertEquals(LoopStatus.RUNNING,native.run.status)
        val approval=loopDecision(paused,2000,Phase.ACTION,null).run
        assertFalse(approval.waitingForUser())
        assertEquals(LoopStatus.PAUSED,loopDecision(approval,3000,Phase.READY,wake).run.status)
    }
    @Test fun explicitResumeDoesNotRotateNeedUserKeyOrReplayOldReply(){
        val k="0123456789abcdef0123456789abcdef"
        val need=reply(2,"[FB_AGENT:"+k+":1:NEED_USER]")
        val paused=loopDecision(run().copy(agentKey=k,count=1,seen=1,sent=1,deadline=120000),1000,Phase.READY,need).run
        val resumed=resumeAfterAgentUser(paused,2000)
        assertEquals(k,resumed.agentKey);assertEquals(1,resumed.count)
        assertTrue(resumed.awaitingAgentCommand())
        assertEquals(resumed,loopDecision(resumed,3000,Phase.READY,need).run)
        val next=loopDecision(resumed,4000,Phase.READY,reply(3,"[FB_AGENT:"+k+":1:WAKE:10]"))
        assertEquals(14000L,next.run.due);assertFalse(next.send)
        assertEquals(LoopStatus.DONE,loopDecision(resumed,4000,Phase.READY,reply(3,"[FB_AGENT:"+k+":1:DONE]")).run.status)
        assertEquals(LoopStatus.PAUSED,loopDecision(resumed,4000,Phase.READY,reply(3,"[FB_AGENT:"+k+":1:NEED_USER]")).run.status)
        assertEquals(LoopStatus.STOPPED,loopDecision(paused,120000,Phase.READY,null).run.status)
    }
    @Test fun agentBudgetDoesNotMisreportTaskCompletion(){
        val k="0123456789abcdef0123456789abcdef"
        val r=run().copy(agentKey=k,count=2,pending=true,sent=1,seen=1,deadline=120000)
        val last=loopSent(r,1000,"")
        assertEquals(3,last.count)
        assertEquals(LoopStatus.RUNNING,last.status)
        val wake=reply(2,"[FB_AGENT:"+k+":3:WAKE:10]")
        assertEquals(LoopStatus.RUNNING,loopDecision(last,2000,Phase.READY,wake).run.status)
        assertEquals(LoopStatus.DONE,loopDecision(last,2000,Phase.READY,reply(2,"[FB_AGENT:"+k+":3:DONE]")).run.status)
        assertEquals(LoopStatus.STOPPED,loopDecision(last,120000,Phase.BUSY,null).run.status)
    }
    @Test fun explicitRestartOfStoppedAgentRequiresNewSetupAndKeepsCount(){
        val key="0123456789abcdef0123456789abcdef"
        val nextKey="abcdef0123456789abcdef0123456789"
        val old=run().copy(status=LoopStatus.STOPPED,agentKey=key,count=5,seen=9,sent=8,note="Agent stopped")
        val restarted=restartStoppedAgent(old,url,100000,"new-token",nextKey)!!
        assertEquals(5,restarted.count)
        assertEquals(100000L+AI_LOOP_DURATION_MS,restarted.deadline)
        assertEquals(9,restarted.seen);assertEquals(8,restarted.sent)
        assertEquals("Agent waiting for setup",restarted.note)
        assertFalse(loopDecision(restarted,100001,Phase.READY,reply(9,"[FB_AGENT:"+key+":5:WAKE:10]")).send)
        val answer=reply(10,"[FB_AGENT:"+nextKey+":5:WAKE:10]").copy(userMessageId="new")
        val planned=loopDecision(restarted,100001,Phase.READY,answer,true).run
        assertTrue(planned.agentWaiting)
        assertFalse(loopDecision(planned,109999,Phase.READY,answer,true).send)
        assertTrue(loopDecision(planned,110001,Phase.READY,answer,true).send)
        assertNull(restartStoppedAgent(old.copy(pending=true),url,100000,"new-token",nextKey))
        assertNull(restartStoppedAgent(old,url+"other",100000,"new-token",nextKey))
        assertNull(restartStoppedAgent(old.copy(status=LoopStatus.DONE),url,100000,"new-token",nextKey))
    }
    @Test fun aiWakeCountIsNotABudgetAndExpiryExtendsWithoutReplaying(){
        val key="0123456789abcdef0123456789abcdef"
        val initial=run().copy(agentKey=key,count=1001,seen=1,sent=1,deadline=120000,agentUserId="old")
        val answer=reply(2,"[FB_AGENT:"+key+":1001:WAKE:10]").copy(userMessageId="new")
        val planned=loopDecision(initial,1000,Phase.READY,answer).run
        assertEquals(LoopStatus.RUNNING,planned.status)
        assertEquals(1001,planned.count)
        val expired=loopDecision(planned,120000,Phase.READY,answer).run
        assertEquals(LoopStatus.STOPPED,expired.status);assertEquals("Time limit",expired.note)
        val renewed=extendAgentTime(expired,expired.url,121000)!!
        assertEquals(121000L+AI_LOOP_DURATION_MS,renewed.deadline)
        assertEquals(initial.count,renewed.count);assertEquals(initial.agentKey,renewed.agentKey)
        assertEquals(planned.seen,renewed.seen);assertEquals(initial.sent,renewed.sent)
        assertFalse(loopDecision(renewed,121000,Phase.READY,answer).send)
        assertTrue(loopDecision(renewed,131000,Phase.READY,answer).send)
        assertNull(extendAgentTime(expired,expired.url+"other",121000))
        assertNull(extendAgentTime(expired.copy(note="Stopped by user",timeResumeStatus=null),expired.url,121000))
        assertNull(extendAgentTime(expired.copy(status=LoopStatus.DONE),expired.url,121000))
        assertNull(extendAgentTime(expired.copy(pending=true),expired.url,121000))
        val approval=expireAgentTime(planned.copy(status=LoopStatus.PAUSED,note="Approval required"))
        val extended=extendAgentTime(approval,approval.url,121000)!!
        assertEquals(LoopStatus.PAUSED,extended.status);assertEquals("Approval required",extended.note)
        assertFalse(loopDecision(extended,131000,Phase.ACTION,answer).send)
        val uncertain=loopSent(initial.copy(pending=true),120000,"uncertain")
        val recovered=extendAgentTime(uncertain,uncertain.url,121000)!!
        assertEquals(1002,recovered.count);assertTrue(recovered.sendPaused())
        assertFalse(loopDecision(recovered,131000,Phase.READY,answer).send)
        assertNull(extendAgentTime(run(),run().url,121000))
    }
    @Test fun haloTracksEachActualWakeInterval(){
        val k="0123456789abcdef0123456789abcdef"
        val agent=run().copy(agentKey=k,deadline=120000)
        val waiting=loopDecision(agent,1000,Phase.READY,reply(1,"[FB_AGENT:"+k+":0:WAKE:60]")).run
        assertEquals(1f,waiting.haloRemaining(Phase.READY,1000)!!,0.001f)
        assertEquals(.5f,waiting.haloRemaining(Phase.READY,31000)!!,0.001f)
        assertEquals(0f,waiting.haloRemaining(Phase.READY,61000)!!,0.001f)
        assertNull(waiting.haloRemaining(Phase.BUSY,31000))
        assertNull(waiting.copy(status=LoopStatus.PAUSED).haloRemaining(Phase.READY,31000))
        assertNull(waiting.copy(pending=true).haloRemaining(Phase.READY,31000))
        val manual=loopDecision(run(),10000,Phase.READY,reply(1)).run
        assertEquals(.5f,manual.haloRemaining(Phase.READY,12500)!!,0.001f)
        val sent=loopSent(loopDecision(manual,15000,Phase.READY,reply(1)).run,16000,"")
        assertNull(sent.haloRemaining(Phase.READY,17000))
        val next=loopDecision(sent,20000,Phase.READY,reply(2)).run
        assertEquals(1f,next.haloRemaining(Phase.READY,20000)!!,0.001f)
    }
    @Test fun haloUsesScheduledStartForIntervalAndAt(){
        for(trigger in listOf(LoopTrigger.interval,LoopTrigger.at,LoopTrigger.once)){
            val r=run(spec(trigger)).copy(waitStarted=0L,due=5000L)
            val waiting=loopDecision(r,1000,Phase.READY,reply(1)).run
            assertEquals(.5f,waiting.haloRemaining(Phase.READY,2500)!!,0.001f)
        }
    }
    @Test fun waitForConfirmedReplyAndDelay(){
        val r=run()
        assertFalse(loopDecision(r,9000,Phase.BUSY,null).send)
        val ready=loopDecision(r,10000,Phase.READY,reply(1)).run
        assertEquals(15000L,ready.due)
        assertFalse(loopDecision(ready,14999,Phase.READY,reply(1)).send)
        val send=loopDecision(ready,15000,Phase.READY,reply(1))
        assertTrue(send.send);assertTrue(send.run.pending)
        assertFalse(loopDecision(send.run,16000,Phase.READY,reply(1)).send)
        val sent=loopSent(send.run,16000,"")
        assertEquals(1,sent.count)
        assertFalse(loopDecision(sent,30000,Phase.READY,reply(1)).send)
        assertEquals(35000L,loopDecision(sent,30000,Phase.READY,reply(2)).run.due)
    }
    @Test fun conditionAndSafetyStops(){
        assertEquals(LoopStatus.DONE,loopDecision(run(),1000,Phase.READY,reply(1,"work\nDONE")).run.status)
        assertEquals(LoopStatus.PAUSED,loopDecision(run(),1000,Phase.READY,reply(1,"DONE",true)).run.status)
        assertEquals(LoopStatus.PAUSED,loopDecision(run(),1000,Phase.ACTION,null).run.status)
        assertEquals(LoopStatus.PAUSED,loopDecision(run(),1000,Phase.ERROR,null).run.status)
        assertEquals(LoopStatus.DONE,loopDecision(run(),60000,Phase.BUSY,null).run.status)
        assertEquals(LoopStatus.PAUSED,loopSent(run().copy(pending=true),1000,"uncertain").status)
    }
    @Test fun singleAndIntervalNeverCatchUpOrReuseReply(){
        val once=loopDecision(run(spec(LoopTrigger.once)),9000,Phase.READY,reply(1)).run
        assertEquals(LoopStatus.DONE,loopSent(once,10000,"").status)
        val interval=loopDecision(run(spec(LoopTrigger.interval)),9000,Phase.READY,reply(1)).run
        val sent=loopSent(interval,10000,"")
        assertEquals(15000L,sent.due)
        assertFalse(loopDecision(sent,90000,Phase.READY,reply(1)).send)
        assertFalse(loopDecision(sent,20000,Phase.READY,reply(1)).send)
        assertTrue(loopDecision(sent,20000,Phase.READY,reply(2)).send)
    }
    @Test fun versionTwoOverridesAreValidatedAndDoNotChangeTemplate(){
        val original=spec().copy(ask=listOf("delay","max_runs"))
        assertEquals(original,LoopSchema.parse(original.json().toString()))
        val run=LoopSchema.withOverrides(original,mapOf("delay" to "20s","max_runs" to "5"))
        assertEquals(20000L,run.delay);assertEquals(5,run.maxRuns)
        assertEquals(5000L,original.delay);assertEquals(3,original.maxRuns)
        assertTrue(runCatching{LoopSchema.withOverrides(original,mapOf("message" to "Other"))}.isFailure)
        assertTrue(runCatching{LoopSchema.withOverrides(original,mapOf("delay" to "1s"))}.isFailure)
        assertTrue(runCatching{LoopSchema.parse(original.json().put("ask",org.json.JSONArray(listOf("delay","delay"))).toString())}.isFailure)
        assertTrue(runCatching{LoopSchema.parse(original.json().put("ask",org.json.JSONArray(listOf("at"))).toString())}.isFailure)
        val v1=spec().json().put("version",1).apply{remove("ask")}
        assertEquals(spec(),LoopSchema.parse(v1.toString()))
    }
    @Test fun schemaRoundTripAndStrictFields(){
        val valid=spec().json().toString()
        assertEquals(spec(),LoopSchema.parse(valid))
        assertTrue(runCatching{LoopSchema.parse(spec().json().put("unexpected",true).toString())}.isFailure)
        assertTrue(runCatching{LoopSchema.parse(spec().json().put("until","(?=DONE)").toString())}.isFailure)
        assertTrue(runCatching{LoopSchema.parse(spec().json().put("max_runs",101).toString())}.isFailure)
        assertTrue(runCatching{LoopSchema.parse(spec().json().put("delay","1s").toString())}.isFailure)
    }
}
