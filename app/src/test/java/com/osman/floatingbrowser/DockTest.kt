package com.osman.floatingbrowser
import org.junit.Assert.*
import org.junit.Test
class DockTest {
    @Test fun mostRecentFirst(){val a=Session();val b=Session();a.lastUsed=2;b.lastUsed=5;assertEquals(listOf(b,a),orderedSessions(listOf(a,b)))}
    @Test fun dockTapRegions(){val d=DockGeometry.create(76,26,7,4,400,800);assertEquals(78,d.width);assertEquals(102,d.height);assertEquals(1,d.target(13f,10f));assertEquals(2,d.target(39f,10f));assertEquals(3,d.target(65f,10f));assertEquals(0,d.target(39f,60f))}
    @Test fun idlePollingSlows(){assertEquals(2500L,phasePollDelay(Phase.READY,Mode.MINI));assertEquals(2400L,phasePollDelay(Phase.IDLE,Mode.FLOAT));assertEquals(1500L,phasePollDelay(Phase.UNKNOWN,Mode.MINI));assertEquals(1200L,phasePollDelay(Phase.BUSY,Mode.MINI));assertEquals(4,MAX_LIVE_SESSIONS)}
    @Test fun phaseChannelRejectsStaleDocumentAndSequence(){
        val channel=PhaseChannel()
        val token=channel.token
        assertFalse(channel.accept("",1))
        assertTrue(channel.accept(token,1))
        assertTrue(channel.accept(token,3))
        assertFalse(channel.accept(token,2))
        assertTrue(channel.accept(token,3))
        channel.reset()
        assertFalse(channel.accept(token,99))
        assertTrue(channel.accept(channel.token,0))
    }
}
