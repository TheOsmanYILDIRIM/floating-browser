package com.osman.floatingbrowser
import org.junit.Assert.*
import org.junit.Test
class DownloadProtocolTest {
    @Test fun largeOffsetsAndExactEnd(){
        val offset=3L*1024*1024*1024
        assertTrue(DownloadProtocol.validChunk(offset,offset,DownloadProtocol.CHUNK_BYTES))
        assertFalse(DownloadProtocol.validChunk(offset,offset-1,10))
        assertFalse(DownloadProtocol.validChunk(Long.MAX_VALUE,Long.MAX_VALUE,1))
        assertTrue(DownloadProtocol.complete(offset,offset,offset))
        assertFalse(DownloadProtocol.complete(offset,offset,offset+1))
    }
}
