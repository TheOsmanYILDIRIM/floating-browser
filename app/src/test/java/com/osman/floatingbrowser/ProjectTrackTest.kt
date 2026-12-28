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
    @Test fun naturalProposalAndSafety(){
        assertEquals(2,ProjectMessages.proposedCount("Plan hazır.\nGörevler hazır. 2 ajanı başlat."))
        assertNull(ProjectMessages.proposedCount("~~~\nGörevler hazır. 2 ajanı başlat."))
        assertNull(ProjectMessages.reported("~~~\nGörevimi tamamladım, sonuçları kaydettim."))
        assertTrue(AutomationSafetyStop.detected("Bu içerik güvenlik nedeniyle gösterilemiyor."))
        assertNull(ProjectMessages.reported("Bu içerik güvenlik nedeniyle gösterilemiyor.\nGörevimi tamamladım, sonuçları kaydettim."))
    }
    @Test fun onlyAuthorizedOnePerRound(){
        val b=ProjectBoard("root","url","https://github.com/owner/repo/blob/main/.fb/Gorevler.md",mode=ProjectMode.AUTO,
            members=listOf(ProjectMember("A1","tab","url2",ProjectMark.REPORTED,dispatch=ProjectDispatch.SENT)))
        assertTrue(projectReviewEligible(b))
        assertFalse(projectReviewEligible(b.copy(mode=ProjectMode.SEMI)))
        assertFalse(projectReviewEligible(b.copy(paused=true)))
        assertFalse(projectReviewEligible(b.copy(review=ProjectReview.SENT)))
        assertFalse(projectReviewEligible(b.copy(members=b.members.map{it.copy(dispatch=ProjectDispatch.UNCERTAIN)})))
    }
    @Test fun transferScopeAndSafetyStop(){
        assertTrue(projectTransferRoute("https://chatgpt.com/c/old","https://chatgpt.com/c/new-chat"))
        assertFalse(projectTransferRoute("https://chatgpt.com/c/old","https://chatgpt.com/c/new"))
        assertFalse(projectTransferRoute("https://chatgpt.com/g/one/c/old","https://chatgpt.com/g/two/c/next"))
        assertTrue(projectTransferRoute("https://chatgpt.com/g/one/c/old","https://chatgpt.com/g/one/c/next"))
        assertFalse(projectTransferRoute("https://chatgpt.com/c/old","https://chat.openai.com/c/next"))
        assertNull(NaturalLoopProposal.seconds("Bu içerik güvenlik nedeniyle gösterilemiyor.\n60 saniye sonra tekrar kontrol edelim."))
    }
}
