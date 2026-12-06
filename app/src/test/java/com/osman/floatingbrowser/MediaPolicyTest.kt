package com.osman.floatingbrowser
import org.junit.Assert.*
import org.junit.Test
class MediaPolicyTest {
    @Test fun onlyKnownResources(){
        assertEquals(listOf("android.permission.RECORD_AUDIO"),MediaPolicy.permissions(listOf("android.webkit.resource.AUDIO_CAPTURE")))
        assertEquals(listOf("android.permission.CAMERA","android.permission.RECORD_AUDIO"),MediaPolicy.permissions(listOf("android.webkit.resource.VIDEO_CAPTURE","android.webkit.resource.AUDIO_CAPTURE")))
        assertNull(MediaPolicy.permissions(listOf("android.webkit.resource.AUDIO_CAPTURE","android.webkit.resource.MIDI_SYSEX")))
        assertNull(MediaPolicy.permissions(emptyList()))
    }
    @Test fun approvedDocumentCanReuseOnlyGrantedTypes(){
        assertTrue(MediaPolicy.canReuse(setOf("audio"),listOf("audio"),128,128))
        assertFalse(MediaPolicy.canReuse(setOf("audio"),listOf("video"),128,64))
        assertFalse(MediaPolicy.canReuse(setOf("audio"),listOf("audio"),0,128))
        assertFalse(MediaPolicy.canReuse(emptySet(),listOf("audio"),128,128))
    }
    @Test fun secureOriginMatching(){
        assertEquals("https://chatgpt.com",MediaPolicy.origin("https://CHATGPT.com:443/c/123"))
        assertEquals("https://chatgpt.com:8443",MediaPolicy.origin("https://chatgpt.com:8443"))
        assertNull(MediaPolicy.origin("http://chatgpt.com"))
        assertNull(MediaPolicy.origin("https://chatgpt.com@evil.test"))
        assertNotEquals(MediaPolicy.origin("https://chatgpt.com"),MediaPolicy.origin("https://chatgpt.com.evil.test"))
    }
}
