package com.osman.floatingbrowser
import org.junit.Assert.*
import org.junit.Test
import java.util.Locale
class UiLanguageTest {
    @Test fun englishFallbackAndTurkishFollowLocale(){
        val previous=Locale.getDefault()
        try{
            Locale.setDefault(Locale.US)
            assertFalse(isTurkishUi())
            assertEquals("Open",tr("Aç","Open"))
            assertEquals("History",ui("Geçmiş"))
            Locale.setDefault(Locale.GERMANY)
            assertEquals("History",ui("Geçmiş"))
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertTrue(isTurkishUi())
            assertEquals("Aç",tr("Aç","Open"))
            assertEquals("Geçmiş",ui("Geçmiş"))
        }finally{Locale.setDefault(previous)}
    }
}
