package com.osman.floatingbrowser
import org.junit.Assert.*
import org.junit.Test
class DockTest {
    @org.junit.Test fun powerSavingBackoffOnlyChangesIdleMiniPolling(){
        org.junit.Assert.assertEquals(10000L,phasePollDelay(Phase.IDLE,Mode.MINI,true))
        org.junit.Assert.assertEquals(10000L,phasePollDelay(Phase.READY,Mode.MINI,true))
        org.junit.Assert.assertEquals(5000L,phasePollDelay(Phase.READY,Mode.MINI))
        org.junit.Assert.assertEquals(1200L,phasePollDelay(Phase.BUSY,Mode.MINI,true))
        org.junit.Assert.assertEquals(1200L,phasePollDelay(Phase.ACTION,Mode.MINI,true))
        org.junit.Assert.assertEquals(2400L,phasePollDelay(Phase.UNKNOWN,Mode.MINI,true))
        org.junit.Assert.assertEquals(1800L,phasePollDelay(Phase.IDLE,Mode.FLOAT,true))
    }

    @Test fun readAcknowledgementDoesNotChangeActualPhase(){
        assertEquals(Phase.READY,dockDisplayPhase(Phase.READY,2,1))
        assertEquals(Phase.IDLE,dockDisplayPhase(Phase.READY,2,2))
        assertEquals(Phase.READY,dockDisplayPhase(Phase.READY,3,2))
        assertEquals(Phase.BUSY,dockDisplayPhase(Phase.BUSY,2,2))
        assertEquals(Phase.ERROR,dockDisplayPhase(Phase.ERROR,2,2))
    }
    @Test fun loopResultAcknowledgementIsIndependentOfReply(){
        assertTrue(dockLoopVisible(LoopStatus.RUNNING,"run","run:DONE"))
        assertTrue(dockLoopVisible(LoopStatus.PAUSED,"run","run:DONE"))
        assertTrue(dockLoopVisible(LoopStatus.DONE,"run",""))
        assertFalse(dockLoopVisible(LoopStatus.DONE,"run","run:DONE"))
        assertTrue(dockLoopVisible(LoopStatus.DONE,"next","run:DONE"))
    }
    @Test fun mostRecentFirst(){val a=Session();val b=Session();a.lastUsed=2;b.lastUsed=5;assertEquals(listOf(b,a),orderedSessions(listOf(a,b)))}
    @Test fun satellitesFollowUpperArcAndUseTheirOwnTapRegions(){
        val d=DockGeometry.create(76,28,3,4,400,800)
        val a=d.icons[0];val left=d.icons[1];val top=d.icons[2];val right=d.icons[3]
        assertEquals(76,d.main)
        assertTrue(left.centerX<a.centerX&&right.centerX>a.centerX)
        assertTrue(top.centerY<left.centerY&&top.centerY<right.centerY)
        assertEquals(a.centerX,top.centerX,1f)
        assertEquals(left.centerY,right.centerY,1f)
        for((i,icon) in d.icons.withIndex())assertEquals(i,d.target(icon.centerX,icon.centerY))
    }
    @Test fun largerIconsRemainWithinDockAndKeepSeparateTapRegions(){
        for(main in listOf(52,76,120))for(count in 1..4)for((w,h) in listOf(400 to 800,96 to 100)){
            val d=DockGeometry.create(main,28,3,count,w,h)
            assertEquals(count,d.icons.size)
            assertTrue(d.width<=w&&d.height<=h)
            if(w==400)assertEquals(main,d.main)
            assertTrue(DockGeometry.MAIN_ICON_RATIO>.70f)
            if(count==1){assertEquals(d.main,d.width);assertEquals(d.main,d.height)}
            for((i,icon) in d.icons.withIndex()){
                assertTrue(icon.left>=0&&icon.top>=0&&icon.left+icon.size<=d.width&&icon.top+icon.size<=d.height)
                assertEquals(i,d.target(icon.centerX,icon.centerY))
                for(other in d.icons.take(i)){
                    val dx=icon.centerX-other.centerX;val dy=icon.centerY-other.centerY
                    assertTrue(kotlin.math.sqrt(dx*dx+dy*dy)+2f>=(icon.size+other.size)/2f)
                }
            }
        }
    }
    @Test fun attentionOnlyOnRealPhaseTransitions(){
        for(phase in Phase.entries)assertEquals(0,DockAttention.duration(phase,phase))
        assertEquals(1450,DockAttention.duration(Phase.BUSY,Phase.READY))
        assertEquals(700,DockAttention.duration(Phase.IDLE,Phase.BUSY))
        assertEquals(700,DockAttention.duration(Phase.BUSY,Phase.ERROR))
        assertEquals(0,DockAttention.duration(Phase.READY,Phase.IDLE))
    }
    @Test fun readyPulsesTwiceAndSettlesWithoutChangingGeometry(){
        assertEquals(0f,DockAttention.pulse(Phase.READY,0f),0f)
        assertTrue(DockAttention.pulse(Phase.READY,.25f)>.8f)
        assertEquals(0f,DockAttention.pulse(Phase.READY,.5f),.0001f)
        assertTrue(DockAttention.pulse(Phase.READY,.75f)>.7f)
        assertEquals(0f,DockAttention.pulse(Phase.READY,1f),0f)
        assertEquals(0f,DockAttention.pulse(Phase.IDLE,.25f),0f)
        for(phase in Phase.entries)for(i in 0..100)assertTrue(DockAttention.pulse(phase,i/100f) in 0f..1f)
    }
    @Test fun auraIsSteadyAtRestAndBrightensOnlyDuringFiniteTransitions(){
        for(phase in Phase.entries){
            val base=DockAttention.auraStrength(phase,1f)
            assertEquals(base,DockAttention.auraStrength(phase,0f),0f)
            for(i in 0..100)assertTrue(DockAttention.auraStrength(phase,i/100f) in 0f..1f)
        }
        assertTrue(DockAttention.auraStrength(Phase.READY,.25f)>DockAttention.auraStrength(Phase.READY,1f))
        assertEquals(.28f,DockAttention.auraStrength(Phase.IDLE,.25f),0f)
    }
    @Test fun initialBloomAndFlowAreFinite(){
        for(phase in Phase.entries){
            assertEquals(0f,DockAttention.flash(phase,0f),0f)
            assertEquals(0f,DockAttention.flash(phase,.5f),0f)
            assertEquals(0f,DockAttention.flow(phase,1f),0f)
            for(i in 0..100){
                assertTrue(DockAttention.flash(phase,i/100f) in 0f..1f)
                assertTrue(DockAttention.flow(phase,i/100f) in 0f..1f)
            }
        }
        assertTrue(DockAttention.flash(Phase.READY,.15f)>.5f)
        assertTrue(DockAttention.flow(Phase.READY,.5f)>.9f)
        assertEquals(0f,DockAttention.flash(Phase.IDLE,.15f),0f)
    }
    @Test fun idlePollingSlows(){assertEquals(5000L,phasePollDelay(Phase.READY,Mode.MINI));assertEquals(1200L,phasePollDelay(Phase.BUSY,Mode.MINI));assertEquals(4,MAX_LIVE_SESSIONS)}
}
