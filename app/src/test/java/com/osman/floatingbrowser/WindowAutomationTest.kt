package com.osman.floatingbrowser
import org.junit.Assert.*
import org.junit.Test
class WindowAutomationTest {
    @Test fun outsideTapRespectsSettingAndMenu(){
        val a=WindowAutomation()
        assertEquals(Mode.MINI,a.outside(Mode.FLOAT,false))
        assertNull(a.outside(Mode.MINI,false))
        assertNull(a.outside(Mode.FLOAT,true))
        assertNull(a.copy(minimizeOutside=false).outside(Mode.FLOAT,false))
    }
    @Test fun completionRestoresPreviousMode(){
        val a=WindowAutomation()
        assertEquals(Mode.FLOAT,a.completion(Phase.BUSY,Phase.READY,Mode.MINI,Mode.FLOAT,false))
        assertEquals(Mode.FULL,a.completion(Phase.BUSY,Phase.READY,Mode.MINI,Mode.FULL,false))
        assertNull(a.completion(Phase.READY,Phase.READY,Mode.MINI,Mode.FLOAT,false))
        assertNull(a.completion(Phase.BUSY,Phase.READY,Mode.FLOAT,Mode.FLOAT,false))
        assertNull(a.completion(Phase.BUSY,Phase.READY,Mode.MINI,Mode.FLOAT,true))
        assertNull(a.copy(expandOnReady=false).completion(Phase.BUSY,Phase.READY,Mode.MINI,Mode.FLOAT,false))
    }
    @Test fun unfinishedStatesNeverExpand(){
        val a=WindowAutomation()
        for(p in Phase.entries.filter{it!=Phase.READY})
            assertNull(a.completion(Phase.BUSY,p,Mode.MINI,Mode.FLOAT,false))
    }
    @Test fun repeatedCycleKeepsMiniCoordinates(){
        val s=Session();s.mini=Position(.7f,.8f);s.mode=Mode.FLOAT
        val a=WindowAutomation();val pos=s.mini
        s.mode=a.outside(s.mode,false)!!
        s.mode=a.completion(Phase.BUSY,Phase.READY,s.mode,s.restoreMode,false)!!
        s.mode=a.outside(s.mode,false)!!
        assertEquals(pos,s.mini)
    }
}
