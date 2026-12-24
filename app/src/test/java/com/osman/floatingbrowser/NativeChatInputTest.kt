package com.osman.floatingbrowser
import org.junit.Assert.*
import org.junit.Test
class NativeChatInputTest{
    @Test fun onlyChatRoutesAndSameFirstMessageDestination(){
        assertTrue(NativeChatInput.allowed("https://chatgpt.com/"))
        assertTrue(NativeChatInput.allowed("https://chatgpt.com/g/g-p-demo/project"))
        assertFalse(NativeChatInput.allowed("https://chatgpt.com/share/abc"))
        assertFalse(NativeChatInput.allowed("https://chatgpt.com.evil.test/c/abc"))
        assertTrue(NativeChatInput.destination("https://chatgpt.com/","https://chatgpt.com/c/abc"))
        assertTrue(NativeChatInput.destination("https://chatgpt.com/g/g-p-demo/project","https://chatgpt.com/g/g-p-demo/c/abc"))
        assertFalse(NativeChatInput.destination("https://chatgpt.com/c/abc","https://chatgpt.com/c/def"))
        assertFalse(NativeChatInput.destination("https://chatgpt.com/g/g-p-demo/project","https://chatgpt.com/g/g-p-other/c/abc"))
    }
}
