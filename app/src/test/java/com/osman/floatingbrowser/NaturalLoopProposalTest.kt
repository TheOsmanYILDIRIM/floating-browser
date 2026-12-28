package com.osman.floatingbrowser
import org.junit.Assert.*
import org.junit.Test
class NaturalLoopProposalTest {
    @Test fun onlyBoundedExplicitProposal(){
        assertEquals(60,NaturalLoopProposal.seconds("İş devam ediyor.\n60 saniye sonra tekrar kontrol edelim."))
        assertEquals(20,NaturalLoopProposal.seconds("20 saniye sonra bana tekrar yaz."))
        assertNull(NaturalLoopProposal.seconds("Döngüyü durdur."))
        assertNull(NaturalLoopProposal.seconds("9 saniye sonra tekrar kontrol edelim."))
        assertNull(NaturalLoopProposal.seconds("3601 saniye sonra tekrar kontrol edelim."))
        assertNull(NaturalLoopProposal.seconds("Örnek: 60 saniye sonra tekrar kontrol edelim."))
        assertNull(NaturalLoopProposal.seconds("60 saniye sonra tekrar kontrol edelim.\nHenüz karar vermedik."))
        assertNull(NaturalLoopProposal.seconds("~~~\n60 saniye sonra tekrar kontrol edelim."))
        assertNull(NaturalLoopProposal.seconds("20 saniye sonra tekrar kontrol edelim.\n60 saniye sonra tekrar kontrol edelim."))
    }
}
