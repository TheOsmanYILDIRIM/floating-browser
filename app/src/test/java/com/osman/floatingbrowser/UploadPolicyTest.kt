package com.osman.floatingbrowser
import org.junit.Assert.*
import org.junit.Test
class UploadPolicyTest {
    @Test fun filenameCannotEscapePrivateCache(){
        assertEquals("_.._photo.jpg",UploadPolicy.safeName("/../photo.jpg","fallback"))
        assertEquals("fallback",UploadPolicy.safeName("..","fallback"))
        assertTrue(UploadPolicy.safeName("a".repeat(300)+".png","fallback").endsWith(".png"))
        assertTrue(UploadPolicy.safeName("a".repeat(300)+".png","fallback").length<=150)
    }
    @Test fun acceptsMixedMimeTypes(){
        assertEquals(listOf("image/*","application/pdf"),UploadPolicy.mimeTypes(arrayOf("image/*, application/pdf",".pdf","IMAGE/*")))
    }
    @Test fun totalLimitCannotOverflow(){
        assertTrue(UploadPolicy.acceptsBytes(UploadPolicy.MAX_BYTES-1,1))
        assertFalse(UploadPolicy.acceptsBytes(UploadPolicy.MAX_BYTES,1))
        assertFalse(UploadPolicy.acceptsBytes(1,Long.MAX_VALUE))
    }
}
