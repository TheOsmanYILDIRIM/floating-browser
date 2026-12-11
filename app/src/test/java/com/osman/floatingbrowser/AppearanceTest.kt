package com.osman.floatingbrowser
import org.junit.Assert.*
import org.junit.Test
class AppearanceTest {
    @Test fun clampAppearance(){val a=WindowAppearance(true,999,.1f).normalized();assertTrue(a.bottomBar);assertEquals(120,a.miniSize);assertEquals(.35f,a.miniOpacity,.001f)}
    @Test fun sharedAppearanceAppliesToEverySession(){
        val first=Session().apply{zoom=70;width=.8f;height=.55f;opacity=.75f;floating=Position(.2f,.8f)}
        val shared=WindowAppearance().inherit(first)
        val second=Session().apply{zoom=150;mode=Mode.MINI;desktop=true}
        val newWindow=Session()
        shared.applyTo(second);shared.applyTo(newWindow)
        for(s in listOf(second,newWindow)){
            assertEquals(70,s.zoom);assertEquals(.8f,s.width,.001f);assertEquals(.55f,s.height,.001f)
            assertEquals(.75f,s.opacity,.001f);assertEquals(Position(.2f,.8f),s.floating)
        }
        assertEquals(Mode.MINI,second.mode);assertTrue(second.desktop)
        val clamped=shared.copy(zoom=10,width=.1f,height=2f,opacity=.1f,floating=Position(-1f,3f)).normalized()
        assertEquals(PageZoom.MIN,clamped.zoom);assertEquals(.65f,clamped.width,.001f)
        assertEquals(.95f,clamped.height,.001f);assertEquals(.45f,clamped.opacity,.001f)
        assertEquals(Position(0f,1f),clamped.floating)
    }
    @Test fun cleanTitle(){assertEquals("TAMU",miniTitle("TAMU - ChatGPT"));assertEquals("ChatGPT",miniTitle("ChatGPT"));assertEquals("Tarayıcı",miniTitle(" "))}
}
