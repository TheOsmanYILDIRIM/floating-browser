package com.osman.floatingbrowser
import org.junit.Assert.*
import org.junit.Test
class LibraryPolicyTest {
    @Test fun zoomLimitsAndReset(){
        assertEquals(50,PageZoom.clamp(1));assertEquals(200,PageZoom.clamp(300))
        assertTrue(PageZoom.script(80).contains("const pct=80"))
        assertTrue(PageZoom.script(100).contains("removeProperty('zoom')"))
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
