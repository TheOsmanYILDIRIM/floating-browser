package com.osman.floatingbrowser
import org.junit.Assert.*
import org.junit.Test
class BubbleGestureTest {
    @Test fun swipeIsDirectionalAndRequiresDistance(){
        assertEquals(0,sessionSwipeDirection(20f,0f,48f))
        assertEquals(0,sessionSwipeDirection(70f,80f,48f))
        assertEquals(1,sessionSwipeDirection(-80f,12f,48f))
        assertEquals(-1,sessionSwipeDirection(80f,12f,48f))
    }
    @Test fun switchingWrapsInStableOrder(){
        val ids=listOf("a","b","c","d")
        assertEquals("b",adjacentSessionId(ids,"a",1))
        assertEquals("d",adjacentSessionId(ids,"a",-1))
        assertEquals("a",adjacentSessionId(ids,"d",1))
        assertNull(adjacentSessionId(listOf("a"),"a",1))
        assertNull(adjacentSessionId(ids,"missing",1))
    }
    @Test fun doubleTapRequiresTimeAndSpace(){
        assertTrue(isMiniDoubleTap(180,3f,5f,300,20f))
        assertFalse(isMiniDoubleTap(301,0f,0f,300,20f))
        assertFalse(isMiniDoubleTap(100,15f,15f,300,20f))
        assertFalse(isMiniDoubleTap(-1,0f,0f,300,20f))
    }
}
