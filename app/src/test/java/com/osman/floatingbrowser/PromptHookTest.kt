package com.osman.floatingbrowser
import org.junit.Assert.*
import org.junit.Test
class PromptHookTest{
    @Test fun rendersOnlyKnownVariablesWithoutRecursiveExpansion(){
        val vars=mapOf("input" to "{date}","date" to "2026-12-25","app" to "chatgpt.com")
        assertEquals("{date} / 2026-12-25 / chatgpt.com",PromptHookEngine.render("{input} / {date} / {app}",vars))
        assertEquals("{env:HOME} {file:secret} {unknown}",PromptHookEngine.render("{env:HOME} {file:secret} {unknown}",vars))
    }
    @Test fun prefixAndExplicitInputWork(){
        assertEquals("Instruction\n\nMessage",PromptHookEngine.wrap("Instruction","Message",emptyMap()))
        assertEquals("Before Message after",PromptHookEngine.wrap("Before {input} after","Message",emptyMap()))
        assertFalse(PromptHookEngine.hookAllowed("Read {clipboard}"))
        assertTrue(PromptHookEngine.hookAllowed("Read {input}"))
    }
    @Test fun automaticHookPlanIsInsertionOnlyAndIdempotent(){
        val url="https://chatgpt.com/c/one"
        val p=PromptHookEngine.plan("Before {input} after",url)
        assertEquals("Before Message after",p.apply("Message"))
        assertEquals("Before Message after",p.apply("Before Message after"))
        assertEquals("Instruction\n\nMessage",PromptHookEngine.plan("Instruction",url).apply("Message"))
        assertFalse(PromptHookEngine.hookAllowed("{input} and {input}"))
        assertEquals("chatgpt.com 2026-12-25\n\nMessage",PromptHookEngine.plan("{app} {date}",url,"2026-12-25").apply("Message"))
    }
    @Test fun expandedTemplateCannotExceedMessageBudget(){
        assertTrue(runCatching{PromptHookEngine.render("{input}".repeat(100),mapOf("input" to "x".repeat(1000)))}.isFailure)
    }
    @Test fun hookScopeDoesNotCrossConversation(){
        assertNotEquals(PromptHooks.scope("https://chatgpt.com/c/one"),PromptHooks.scope("https://chatgpt.com/c/two"))
        assertEquals("chatgpt.com/",PromptHooks.scope("https://chatgpt.com/"))
        assertNull(PromptHooks.scope("https://example.com/c/one"))
        assertNotEquals(PromptHooks.scope("https://chatgpt.com/g/project-a/c/one"),PromptHooks.scope("https://chatgpt.com/g/project-b/c/one"))
        assertEquals(PromptHooks.scope("https://chatgpt.com/c/one"),PromptHooks.scope("https://chatgpt.com/c/one/?x=1"))
    }
}
