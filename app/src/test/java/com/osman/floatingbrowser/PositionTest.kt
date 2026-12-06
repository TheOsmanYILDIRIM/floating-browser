package com.osman.floatingbrowser
import org.junit.Assert.*
import org.junit.Test
class PositionTest {
    @Test fun positionsRemainIndependent() {
        val s=Session();s.mini=Position(.8f,.3f);s.floating=Position(.2f,.7f)
        val initial=s.mini.resolve(400,800,60,60)
        s.mode=Mode.FLOAT;s.floating=Position(.7f,.4f);s.mode=Mode.MINI
        assertEquals(initial,s.mini.resolve(400,800,60,60))
    }
    @Test fun rotationAndBounds(){assertEquals(0 to 0,Position(-3f,-2f).resolve(100,100,20,20))
        assertEquals(80 to 80,Position(2f,2f).resolve(100,100,20,20))
        assertEquals(Position(.5f,.5f),Position.from(40,40,100,100,20,20))
    }
}
