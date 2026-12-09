package com.osman.floatingbrowser
import org.junit.Assert.*
import org.junit.Test
class LibraryPolicyTest {
    @Test fun zoomLimitsAndReset(){
        assertEquals(50,PageZoom.clamp(1));assertEquals(200,PageZoom.clamp(300))
        assertEquals(0.8f,PageZoom.scale(80),0.0001f)
        assertEquals(1f,PageZoom.scale(100),0.0001f)
        assertEquals(400,PageZoom.viewportPixels(400,100))
        assertEquals(800,PageZoom.viewportPixels(400,50))
        assertEquals(1200,PageZoom.viewportPixels(600,50))
        assertEquals(200,PageZoom.viewportPixels(400,200))
    }
    @Test fun viewportAlwaysFillsBothAxes(){
        for(p in 50..200)for(px in listOf(0,1,127,359,411,587,1920)){
            val logical=PageZoom.viewportPixels(px,p)
            val scaled=logical.toDouble()*p/100.0
            assertTrue("zoom=$p size=$px scaled=$scaled",scaled>=px)
            assertTrue(scaled-px<p/100.0+0.00001)
        }
        assertEquals(588,PageZoom.viewportPixels(411,70))
        assertEquals(839,PageZoom.viewportPixels(587,70))
    }
    @Test fun onlySafePublicNavigationRecorded(){
        assertTrue(LibraryPolicy.recordable("https://chatgpt.com/c/123"))
        assertFalse(LibraryPolicy.recordable("https://accounts.google.com/"))
        assertFalse(LibraryPolicy.recordable("https://example.com/oauth/callback?code=x"))
        assertFalse(LibraryPolicy.recordable("https://example.com/?access_token=x"))
        assertFalse(LibraryPolicy.recordable("file:///data/private"))
        assertFalse(LibraryPolicy.recordable("https://user@example.com/"))
    }
    @Test fun archivePathIdValidated(){
        assertTrue(LibraryPolicy.validId("12345678-1234-1234-1234-123456789abc"))
        assertFalse(LibraryPolicy.validId("../secret"))
    }
}
