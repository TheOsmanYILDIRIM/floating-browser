package com.osman.floatingbrowser
import org.junit.Assert.*
import org.junit.Test
class DragTest {
    @Test fun rawDisplacementDoesNotAccumulateWindowMotion(){
        assertEquals(120 to 230,clampedDrag(100,200,20f,30f,0,0,400,800,62,62))
        assertEquals(140 to 260,clampedDrag(100,200,40f,60f,0,0,400,800,62,62))
    }
    @Test fun clampToSafeArea(){
        assertEquals(10 to 20,clampedDrag(100,200,-1000f,-1000f,10,20,390,760,62,62))
        assertEquals(328 to 698,clampedDrag(100,200,1000f,1000f,10,20,390,760,62,62))
    }
}
