package com.osman.floatingbrowser
import org.junit.Assert.*
import org.junit.Test
class DockTest {
    @Test fun mostRecentFirst(){val a=Session();val b=Session();a.lastUsed=2;b.lastUsed=5;assertEquals(listOf(b,a),orderedSessions(listOf(a,b)))}
    @Test fun dockTapRegions(){val d=DockGeometry.create(76,28,3,4,400,800);assertEquals(87,d.width);assertEquals(105,d.height);assertEquals(1,d.target(14f,10f));assertEquals(2,d.target(43f,10f));assertEquals(3,d.target(72f,10f));assertEquals(0,d.target(43f,60f))}
    @Test fun largerIconsRemainWithinDockAndKeepSeparateTapRegions(){
        for(main in listOf(52,76,120))for(count in 1..4){
            val d=DockGeometry.create(main,28,3,count,400,800)
            assertEquals(main,d.main)
            assertTrue(DockGeometry.MAIN_ICON_RATIO>.70f)
            if(count==1){assertEquals(0,d.strip);assertEquals(main,d.height);continue}
            assertTrue(d.slot>=kotlin.math.ceil(main*DockGeometry.SECONDARY_RATIO).toInt())
            assertTrue(d.strip>=kotlin.math.ceil(main*DockGeometry.SECONDARY_RATIO).toInt())
            val start=(d.width-(count-1)*d.slot)/2f
            for(i in 1 until count)assertEquals(i,d.target(start+(i-.5f)*d.slot,d.strip-.5f))
            assertEquals(0,d.target(d.width/2f,d.strip.toFloat()))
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
