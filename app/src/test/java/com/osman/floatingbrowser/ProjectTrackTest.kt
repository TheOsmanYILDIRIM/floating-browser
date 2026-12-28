package com.osman.floatingbrowser
import org.junit.Assert.*
import org.junit.Test
class ProjectTrackTest{
    @Test fun reportIsObservationOnly(){
        assertEquals(ProjectMark.REPORTED,ProjectMessages.reported("Görevimi tamamladım, sonuçları kaydettim."))
        assertNull(ProjectMessages.reported("Görevimi tamamladım, sonuçları kaydettim.\nAma henüz test sürüyor."))
        assertNull(ProjectMessages.reported("Örnek: Görevimi tamamladım, sonuçları kaydettim."))
    }
    @Test fun validLink(){
        assertTrue(ProjectMessages.valid("https://github.com/owner/repo/blob/main/.fb/Gorevler.md"))
        assertFalse(ProjectMessages.valid("https://example.com/owner/repo/blob/main/.fb/Gorevler.md"))
        assertEquals("https://github.com/owner/repo/blob/main/.fb/Gorevler.md",ProjectMessages.find("Dosya: https://github.com/owner/repo/blob/main/.fb/Gorevler.md."))
    }
    @Test fun allReports(){
        val b=ProjectBoard("root","url",members=listOf(ProjectMember("A1",mark=ProjectMark.REPORTED),ProjectMember("A2")))
        assertFalse(projectAllReported(b))
        assertTrue(projectAllReported(b.copy(members=b.members.map{it.copy(mark=ProjectMark.REPORTED)})))
    }
}
