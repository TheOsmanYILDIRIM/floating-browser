package com.osman.floatingbrowser

import org.junit.Assert.*
import org.junit.Test

class ChatContextTransferTest {
    @Test fun stagedTransferKeepsPreviousReadyUntilCompleteAndExpires(){
        val t=ChatContextTransfer()
        val src="https://chatgpt.com/g/g-p-project/c/old"
        assertTrue(t.begin("a",src,4,0))
        assertFalse(t.append("a",1,"test",1))
        assertTrue(t.append("a",0,"test",2))
        assertTrue(t.finish("a",3))
        assertEquals("test",t.available(4)?.text)
        assertTrue(t.begin("b",src,3,5))
        assertFalse(t.finish("b",6))
        assertEquals("a",t.available(7)?.id)
        assertNull(t.available(ChatContextTransfer.TTL+3))
    }
    @Test fun projectAndConversationAreChecked(){
        val t=ChatContextTransfer()
        val src="https://chatgpt.com/g/g-p-project/c/old"
        assertTrue(t.begin("a",src,1,0));assertTrue(t.append("a",0,"x",1));assertTrue(t.finish("a",2))
        val item=t.available(3)!!
        assertEquals("OK",t.destination(item,"https://chatgpt.com/g/g-p-project/project"))
        assertEquals("SAME",t.destination(item,"https://chatgpt.com/c/old"))
        assertEquals("PROJECT",t.destination(item,"https://chatgpt.com/g/g-p-other/project"))
        assertEquals("PROJECT",t.destination(item,"https://chatgpt.com/"))
        assertEquals("INVALID",t.destination(item,"https://chatgpt.com.evil.test/"))
        t.consume("a");assertNull(t.available(4))
    }
    @Test fun projectSlugDoesNotChangeItsIdentity(){
        val t=ChatContextTransfer()
        val id="g-p-1234567890abcdef1234567890abcdef"
        assertEquals(t.route("https://chatgpt.com/g/$id/c/old")?.project,
            t.route("https://chatgpt.com/g/$id-example/project")?.project)
    }
    @Test fun sizeAndStageAreBounded(){
        val t=ChatContextTransfer()
        val src="https://chatgpt.com/c/old"
        assertFalse(t.begin("a",src,ChatContextTransfer.MAX_CHARS+1,0))
        assertTrue(t.begin("a",src,2,0))
        assertFalse(t.append("b",0,"ab",1))
        assertFalse(t.append("a",0,"abc",1))
        assertFalse(t.append("a",0,"ab",ChatContextTransfer.STAGE_TTL))
    }
}

