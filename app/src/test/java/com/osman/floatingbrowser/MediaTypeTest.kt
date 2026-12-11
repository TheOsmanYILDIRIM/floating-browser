package com.osman.floatingbrowser
import org.junit.Assert.*
import org.junit.Test
class MediaTypeTest {
    @Test fun resolvesMediaWithoutTrustingHtml(){
        assertEquals("video/mp4",MediaType.resolve("demo.MP4","application/octet-stream"))
        assertEquals("image/gif",MediaType.resolve("animation.gif",null))
        assertEquals("audio/mpeg",MediaType.resolve("song.mp3",""))
        assertEquals("image/png",MediaType.resolve("download.bin","image/png; charset=binary"))
        assertNull(MediaType.resolve("demo.mp4","text/html"))
        assertNull(MediaType.resolve("script.html","text/html"))
    }
}
