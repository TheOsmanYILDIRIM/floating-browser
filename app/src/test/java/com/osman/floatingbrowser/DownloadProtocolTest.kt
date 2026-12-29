package com.osman.floatingbrowser
import org.junit.Assert.*
import org.junit.Test
class DownloadProtocolTest {
    @Test fun generalDownloadBridgeRequiresMatchingHttpsOriginAndNativeGesture(){
        assertTrue(DownloadProtocol.bridgeOrigin("https","hy3d.dev",-1))
        assertTrue(DownloadProtocol.bridgeOrigin("https","another-site.example",8443))
        assertFalse(DownloadProtocol.bridgeOrigin("http","hy3d.dev",-1))
        assertFalse(DownloadProtocol.bridgeOrigin("https",null,-1))
        assertTrue(DownloadProtocol.sameBridgeOrigin("hy3d.dev",-1,"hy3d.dev",443))
        assertFalse(DownloadProtocol.sameBridgeOrigin("hy3d.dev",443,"hy3d.dev.evil.test",443))
        assertFalse(DownloadProtocol.sameBridgeOrigin("hy3d.dev",443,"hy3d.dev",8443))
        assertFalse(DownloadProtocol.canBegin(false,0,20000,10000))
        assertTrue(DownloadProtocol.canBegin(false,1000,0,10000))
        assertFalse(DownloadProtocol.canBegin(false,1000,20000,16001))
        assertTrue(DownloadProtocol.canBegin(true,0,20000,10000))
        assertFalse(DownloadProtocol.downloadKind("context-begin"))
        assertTrue(DownloadProtocol.downloadKind("chunk"))
        assertEquals("model.glb",DownloadProtocol.modelName("model.bin","model/gltf-binary"))
        assertEquals("original.glb",DownloadProtocol.modelName("original.glb","application/octet-stream"))
    }
    @Test fun archiveExportNameKeepsExtensionAndCannotEscapeDirectory(){
        assertEquals("Sayfa.mht",DownloadProtocol.archiveName("Sayfa.mhtml"))
        assertEquals("sayfa.mht",DownloadProtocol.archiveName("..."))
        assertFalse(DownloadProtocol.archiveName("../a/b").contains('/'))
        assertTrue(DownloadProtocol.archiveName("x".repeat(300)).endsWith(".mht"))
        assertTrue(DownloadProtocol.archiveName("x".repeat(300)).length<=104)
    }
    @Test fun crashRecoveryOnlyDeletesOurOwnPendingDownloadRows(){
        assertTrue(PendingBridgeFiles.validUri("content://media/external/downloads/123"))
        assertTrue(PendingBridgeFiles.validUri("content://media/external_primary/downloads/123"))
        assertFalse(PendingBridgeFiles.validUri("content://media/external/images/media/123"))
        assertFalse(PendingBridgeFiles.validUri("content://media/external/downloads/123?foo=bar"))
        assertFalse(PendingBridgeFiles.validUri("file:///sdcard/Download/file.zip"))
        assertTrue(PendingBridgeFiles.canDelete(true,"com.osman.floatingbrowser","com.osman.floatingbrowser"))
        assertFalse(PendingBridgeFiles.canDelete(false,"com.osman.floatingbrowser","com.osman.floatingbrowser"))
        assertFalse(PendingBridgeFiles.canDelete(true,"other.app","com.osman.floatingbrowser"))
        assertFalse(PendingBridgeFiles.canDelete(true,null,"com.osman.floatingbrowser"))
    }
    @Test fun storageReserveAllowsLargeFilesAndStopsUnknownSizeChunksBeforeFull(){
        val reserve=DownloadProtocol.DISK_RESERVE_BYTES
        assertTrue(DownloadProtocol.hasDiskSpace(reserve+1,1))
        assertFalse(DownloadProtocol.hasDiskSpace(reserve,1))
        assertFalse(DownloadProtocol.hasDiskSpace(0,0))
        assertFalse(DownloadProtocol.hasDiskSpace(Long.MAX_VALUE,-1))
        assertTrue(DownloadProtocol.hasDiskSpace(10L*1024*1024*1024,5L*1024*1024*1024))
        assertFalse(DownloadProtocol.hasDiskSpace(Long.MAX_VALUE,Long.MAX_VALUE))
    }
    @Test fun binaryFrameIsBoundedAndPreservesPayload(){
        val offset=3L*1024*1024*1024
        val payload=byteArrayOf(0,10,-1,127)
        val frame=("FB1|123-1|"+offset+"|42\n").toByteArray(Charsets.US_ASCII)+payload
        val decoded=DownloadProtocol.decodeBinary(frame)!!
        assertEquals("123-1",decoded.id)
        assertEquals(offset,decoded.offset)
        assertEquals("42",decoded.ack)
        assertArrayEquals(payload,decoded.data)
        assertNull(DownloadProtocol.decodeBinary("FB1|bad id|0|1\nx".toByteArray()))
        assertNull(DownloadProtocol.decodeBinary("FB1|id|9223372036854775807|1\nx".toByteArray()))
        assertNull(DownloadProtocol.decodeBinary("FB1|id|0|1\n".toByteArray()))
        assertNotNull(DownloadProtocol.decodeBinary("FB1|id|0|1\n".toByteArray()+ByteArray(768*1024)))
        assertEquals(192*1024*4/3,DownloadProtocol.MAX_BASE64)
        assertNull(DownloadProtocol.decodeBinary("FB1|id|0|1\n".toByteArray()+ByteArray(DownloadProtocol.CHUNK_BYTES+1)))
    }
    @Test fun largeOffsetsAndExactEnd(){
        val offset=3L*1024*1024*1024
        assertTrue(DownloadProtocol.validChunk(offset,offset,DownloadProtocol.CHUNK_BYTES))
        assertFalse(DownloadProtocol.validChunk(offset,offset-1,10))
        assertFalse(DownloadProtocol.validChunk(Long.MAX_VALUE,Long.MAX_VALUE,1))
        assertTrue(DownloadProtocol.complete(offset,offset,offset))
        assertFalse(DownloadProtocol.complete(offset,offset,offset+1))
    }
    @Test fun trafficCounterDeltaHandlesUnsupportedAndReset(){
        assertEquals(-1L,DownloadDiagnostics.delta(-1,100))
        assertEquals(-1L,DownloadDiagnostics.delta(100,50))
        assertEquals(300L,DownloadDiagnostics.delta(100,400))
    }
    @Test fun terminalBadgeExpiresWithoutChangingDownloadHistory(){
        val badge=DownloadBadge.terminal("file",1000L)
        assertEquals("file",badge.id)
        assertTrue(badge.visible(1000L))
        assertTrue(badge.visible(8999L))
        assertFalse(badge.visible(9000L))
        assertFalse(badge.visible(99999L))
    }
    @Test fun freshCompletionTakesPriorityOverActiveProgress(){
        val active=DownloadRow("a","active.zip")
        val done=DownloadRow("b","done.zip",phase=DownloadPhase.DONE)
        val rows=listOf(active,done)
        val badge=DownloadBadge.terminal("b",1000L)
        assertEquals(done,DownloadBadge.select(rows,badge,1000L))
        assertEquals(active,DownloadBadge.select(rows,badge,9000L))
        assertEquals(active,DownloadBadge.select(rows,null,1000L))
        assertNull(DownloadBadge.select(listOf(done),null,1000L))
        assertNull(DownloadBadge.select(listOf(done),badge,9000L))
        assertEquals(active,DownloadBadge.select(listOf(active),badge,1000L))
    }
}
