package com.osman.floatingbrowser
import org.junit.Assert.*
import org.junit.Test
import androidx.compose.ui.geometry.Rect
class DragTest {
    @Test fun rawDisplacementDoesNotAccumulateWindowMotion(){
        assertEquals(120 to 230,clampedDrag(100,200,20f,30f,0,0,400,800,62,62))
        assertEquals(140 to 260,clampedDrag(100,200,40f,60f,0,0,400,800,62,62))
    }
    @Test fun clampToSafeArea(){
        assertEquals(10 to 20,clampedDrag(100,200,-1000f,-1000f,10,20,390,760,62,62))
        assertEquals(328 to 698,clampedDrag(100,200,1000f,1000f,10,20,390,760,62,62))
    }
    @Test fun agentStripKeepsTouchesForHorizontalScrollInsteadOfWindowDrag(){
        val strip=Rect(0f,2f,320f,50f)
        for(x in listOf(0f,120f,319f)){
            assertFalse(toolbarOwnsDrag(x,25f,320,98,strip))
            assertTrue(toolbarOwnsDrag(x,75f,320,98,strip))
        }
        assertTrue(toolbarOwnsDrag(120f,25f,320,98,null))
        assertFalse(toolbarOwnsDrag(320f,25f,320,98,strip))
        assertFalse(toolbarOwnsDrag(120f,98f,320,98,strip))
    }
}
