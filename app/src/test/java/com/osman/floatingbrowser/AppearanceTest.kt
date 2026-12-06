package com.osman.floatingbrowser
import org.junit.Assert.*
import org.junit.Test
class AppearanceTest {
    @Test fun clampAppearance(){val a=WindowAppearance(true,999,.1f).normalized();assertTrue(a.bottomBar);assertEquals(120,a.miniSize);assertEquals(.35f,a.miniOpacity,.001f)}
    @Test fun cleanTitle(){assertEquals("TAMU",miniTitle("TAMU - ChatGPT"));assertEquals("ChatGPT",miniTitle("ChatGPT"));assertEquals("Tarayıcı",miniTitle(" "))}
}
