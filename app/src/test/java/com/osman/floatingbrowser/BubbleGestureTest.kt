package com.osman.floatingbrowser
import org.junit.Assert.*
import org.junit.Test
class BubbleGestureTest {
    @Test fun miniTapOpensOnReleaseWithoutDoubleTapWait(){
        assertTrue(shouldOpenMiniOnRelease(false,false,true))
        assertFalse(shouldOpenMiniOnRelease(true,false,true))
        assertFalse(shouldOpenMiniOnRelease(false,true,true))
        assertFalse(shouldOpenMiniOnRelease(false,false,false))
    }
    @Test fun newTabHistoryPreservesRecentOrderAndFilters(){
        val a=LibraryEntry("a","https://chatgpt.com/c/a","TAMU",3)
        val b=LibraryEntry("b","https://github.com/osman","Code",2)
        val c=LibraryEntry("c","https://chatgpt.com/c/c","TAMU 2",1)
        val sensitive=LibraryEntry("d","https://chatgpt.com/auth","Login",4)
        val entries=listOf(sensitive,a,b,a,c)
        assertEquals(listOf(a,b,c),newTabHistory(entries,""))
        assertEquals(listOf(a,c),newTabHistory(entries,"tamu"))
        assertEquals(listOf(b),newTabHistory(entries,"github"))
        assertEquals(listOf(a),newTabHistory(entries,"",1))
        assertTrue(newTabHistory(entries,"nothing").isEmpty())
    }
}
