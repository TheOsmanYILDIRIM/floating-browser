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
    @Test fun recentChatsKeepOnlyOriginalConversationRoutes(){
        assertEquals("abc",recentChatKey("https://chatgpt.com/c/abc"))
        assertEquals("abc",recentChatKey("https://chatgpt.com/g/g-p-project/c/abc"))
        assertNull(recentChatKey("https://chatgpt.com/share/abc"))
        assertNull(recentChatKey("https://chatgpt.com.evil.test/c/abc"))
        assertNull(recentChatKey("https://chatgpt.com/c/abc?token=secret"))
        val entries=listOf(RecentChat("Proje","https://chatgpt.com/g/g-p-project/c/abc"),RecentChat("Aynı","https://chatgpt.com/c/abc"),RecentChat("Diğer","https://chatgpt.com/c/def"))
        assertEquals(2,recentChatRows(entries,"").size)
        assertEquals("Proje",recentChatRows(entries,"proje").single().title)
    }
    @Test fun localRecentChatFallbackNeverIncludesNonConversationOrSharedLinks(){
        val history=listOf(
            LibraryEntry("1","https://chatgpt.com/c/abc","A",100L),
            LibraryEntry("2","https://chatgpt.com/g/g-p-project/c/abc","Duplicate",90L),
            LibraryEntry("3","https://chatgpt.com/share/abc","Shared",80L),
            LibraryEntry("4","https://example.com/c/other","Other",70L),
            LibraryEntry("5","https://chatgpt.com/c/def","D",60L))
        assertEquals(listOf("A","D"),localRecentChats(history).map{it.title})
    }
    @Test fun shortcutNamesAreTrimmedAndBounded(){
        assertEquals("Benim sohbetim",cleanShortcutName("  Benim sohbetim  "))
        assertEquals("",cleanShortcutName("  "))
        assertEquals(80,cleanShortcutName("x".repeat(200)).length)
    }
    @Test fun archivePathIdValidated(){
        assertTrue(LibraryPolicy.validId("12345678-1234-1234-1234-123456789abc"))
        assertFalse(LibraryPolicy.validId("../secret"))
    }
}
