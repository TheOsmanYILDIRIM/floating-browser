package com.osman.floatingbrowser
import org.junit.Assert.*
import org.junit.Test
class NavigationPolicyTest {
    @Test fun externalChatLinks(){
        assertTrue(NavigationPolicy.external("https://chatgpt.com/c/1","https://github.com/org/repo",true))
        assertTrue(NavigationPolicy.external("https://chatgpt.com/c/1","https://chatgpt.com.evil.test",true))
        assertTrue(NavigationPolicy.external("https://colab.research.google.com","https://example.org",true))
    }
    @Test fun internalLoginAndNonUserNavigationStayInside(){
        assertFalse(NavigationPolicy.external("https://chatgpt.com","https://chatgpt.com/c/2",true))
        assertFalse(NavigationPolicy.external("https://chat.openai.com","https://chatgpt.com",true))
        assertFalse(NavigationPolicy.external("https://chatgpt.com","https://accounts.google.com",true))
        assertFalse(NavigationPolicy.external("https://accounts.google.com","https://chatgpt.com",true))
        assertFalse(NavigationPolicy.external("https://chatgpt.com","https://github.com",false))
    }
    @Test fun privateDownloadsAndUnsafeSchemesAreNotExported(){
        for(url in listOf("blob:https://chatgpt.com/1","data:text/plain,a","javascript:alert(1)","file:///secret","https://user@github.com")){
            assertFalse(NavigationPolicy.webUrl(url))
            assertFalse(NavigationPolicy.external("https://chatgpt.com",url,true))
        }
    }
}
