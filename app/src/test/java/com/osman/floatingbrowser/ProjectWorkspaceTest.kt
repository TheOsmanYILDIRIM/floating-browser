package com.osman.floatingbrowser
import org.junit.Assert.*
import org.junit.Test
class ProjectWorkspaceTest {
    @Test fun currentRoundRequired(){
        val tasks=ProjectMarkdown.tasks("# Görevler\nÇalışma turu: 2\n### A1\n- Arayüz\n### A2\n- Loop")
        val a=ProjectMarkdown.result("# A1\nÇalışma turu: 2\nDurum: Tamamlandı","A1",2)
        assertFalse(ProjectMarkdown.allDone(tasks,mapOf("A1" to a)))
        assertTrue(ProjectMarkdown.allDone(tasks,mapOf("A1" to a,"A2" to ProjectResult(2,ProjectTaskState.DONE))))
        assertFalse(ProjectMarkdown.allDone(tasks,mapOf("A1" to a,"A2" to ProjectResult(1,ProjectTaskState.DONE))))
    }
    @Test fun malformedRejected(){
        assertTrue(runCatching{ProjectMarkdown.tasks("Çalışma turu: 1\n### A1\nBir\n### A1\nİki")}.isFailure)
        assertTrue(runCatching{ProjectMarkdown.result("# A1\nÇalışma turu: 1\nDurum: Tamamlandı","A1",2)}.isFailure)
        assertNull(ProjectMessages.parseLocation("https://example.com/owner/repo/blob/main/.fb/Gorevler.md"))
        assertNotNull(ProjectMessages.parseLocation("https://github.com/owner/repo/blob/main/.fb/Gorevler.md"))
    }
}
