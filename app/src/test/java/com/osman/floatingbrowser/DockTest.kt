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
    @Test fun idlePollingSlows(){assertEquals(5000L,phasePollDelay(Phase.READY,Mode.MINI));assertEquals(1200L,phasePollDelay(Phase.BUSY,Mode.MINI));assertEquals(4,MAX_LIVE_SESSIONS)}
}
