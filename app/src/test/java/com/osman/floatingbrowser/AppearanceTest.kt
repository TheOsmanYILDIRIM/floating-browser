package com.osman.floatingbrowser
import org.junit.Assert.*
import org.junit.Test
class AppearanceTest {
    @Test fun clampAppearance(){val a=WindowAppearance(true,999,.1f).normalized();assertTrue(a.bottomBar);assertEquals(120,a.miniSize);assertEquals(.10f,a.miniOpacity,.001f);assertEquals(.10f,WindowAppearance(miniOpacity=0f).normalized().miniOpacity,.001f)}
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
    @Test fun cleanTitle(){
        val previous=java.util.Locale.getDefault()
        try{
            assertEquals("TAMU",miniTitle("TAMU - ChatGPT"))
            assertEquals("ChatGPT",miniTitle("ChatGPT"))
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("tr-TR"))
            assertEquals("Tarayıcı",miniTitle(" "))
            java.util.Locale.setDefault(java.util.Locale.US)
            assertEquals("Browser",miniTitle(" "))
        }finally{java.util.Locale.setDefault(previous)}
    }
    @Test fun oneHandLayoutDefaultsToBottom(){assertTrue(WindowAppearance().bottomBar)}
    @Test fun pinchKeepsFocusAndBoundsPan(){
        val zoom=MediaTransform().zoom(2f,30f,-20f)
        assertEquals(2f,zoom.scale,.001f);assertEquals(-30f,zoom.x,.001f);assertEquals(20f,zoom.y,.001f)
        val bounded=MediaTransform(2f,900f,-900f).bound(300f,500f,600f,300f)
        assertEquals(150f,bounded.x,.001f);assertEquals(0f,bounded.y,.001f)
        assertEquals(6f,MediaTransform().zoom(100f,0f,0f).scale,.001f)
        assertEquals(MediaTransform(),zoom.zoom(.5f,30f,-20f).bound(300f,500f,600f,300f))
    }
    @Test fun compactChromeRemovesDedicatedMoveButton(){
        val floating=CompactToolbar.actions(Mode.FLOAT)
        val full=CompactToolbar.actions(Mode.FULL)
        assertEquals(listOf("Geri","Büyüt","Küçült","Menü"),floating.map{it.label})
        assertEquals(listOf("Geri","Oturum","Yüzen","Küçült","Menü"),full.map{it.label})
        assertEquals(40,CompactToolbar.HEIGHT)
        assertEquals(36,CompactToolbar.AGENT_HEIGHT)
        assertEquals(4,floating.distinct().size);assertEquals(5,full.distinct().size)
    }
    @Test fun chatWriteFitsExistingToolbarAndTaskFallsBackToMenuWhenNarrow(){
        val normal=CompactToolbar.actions(Mode.FLOAT,true,false,240)
        assertEquals(listOf("Geri","Büyüt","Yaz","Küçült","Menü"),normal.map{it.label})
        assertFalse(CompactToolbar.actions(Mode.FLOAT,true,true,240).contains(ChromeAction.TASK))
        assertTrue(CompactToolbar.actions(Mode.FLOAT,true,true,320).contains(ChromeAction.TASK))
        assertFalse(CompactToolbar.actions(Mode.MINI,true,true,400).contains(ChromeAction.WRITE))
        assertFalse(CompactToolbar.actions(Mode.MINI,true,true,400).contains(ChromeAction.TASK))
    }
    @Test fun flatMenuUsesTwoColumnsOnlyWhenLabelsHaveRoom(){
        assertFalse(BrowserMenuLayout.useColumns(120))
        assertFalse(BrowserMenuLayout.useColumns(209))
        assertTrue(BrowserMenuLayout.useColumns(210))
        assertTrue(BrowserMenuLayout.useColumns(284))
        for(width in listOf(48,100,155,207,256,295,464)){
            for(count in listOf(3,4,5)){
                val gap=BrowserMenuLayout.stripGap(width,count,if(count==5)48 else 80,if(count==5)4 else 5)
                assertTrue(gap in 0..5)
                assertTrue(gap*(count-1)<=width)
                val cell=(width-gap*(count-1)).toFloat()/count
                assertTrue(cell>=0f)
                assertEquals(width.toFloat(),cell*count+gap*(count-1),0.01f)
            }
        }
        assertEquals(1,BrowserMenuLayout.stripGap(180,5,48,4))
        assertEquals(2,BrowserMenuLayout.stripGap(230,5,48,4))
        assertEquals(4,BrowserMenuLayout.stripGap(256,5,48,4))
        assertEquals(5,BrowserMenuLayout.stripGap(335,4,80,5))
        assertEquals(256,BrowserMenuLayout.utilityWidth(5))
        assertEquals(0,BrowserMenuLayout.utilityWidth(0))
    }
    @Test fun hamburgerMenuNeverExceedsFloatingWindowBounds(){
        for(width in listOf(120,240,320,480,800))assertTrue(BrowserMenuLayout.width(width)<=width-12)
        for(height in listOf(100,180,220,400,800))assertTrue(BrowserMenuLayout.height(height)<=height-12)
        assertEquals(480,BrowserMenuLayout.width(600))
        assertEquals(788,BrowserMenuLayout.height(800))
    }
    @Test fun minimizeAlwaysImmediatelyPrecedesMenu(){
        for(mode in Mode.entries)for(write in listOf(false,true))for(task in listOf(false,true))for(width in listOf(200,240,280,320,400)){
            val actions=CompactToolbar.actions(mode,write,task,width)
            assertEquals(listOf(ChromeAction.MINIMIZE,ChromeAction.MENU),actions.takeLast(2))
        }
    }
    @Test fun minimizedChatKeepsItsMeasuredViewportDuringRotation(){
        val portrait=StablePageViewport.childSize(420,900,null,false)
        assertEquals(420 to 900,portrait)
        assertEquals(portrait,StablePageViewport.childSize(900,420,portrait,true))
        assertEquals(portrait,StablePageViewport.childSize(420,940,portrait,true))
        assertEquals(420 to 940,StablePageViewport.childSize(420,940,portrait,false))
        assertEquals(900 to 420,StablePageViewport.childSize(900,420,portrait,false))
        assertEquals(420 to 900,StablePageViewport.childSize(420,900,null,true))
    }
    @Test fun permanentAgentStripNeverCropsTheChatHeader(){
        assertEquals(704,StablePageViewport.measuredHeight(704,800,96,false))
        assertEquals(0,StablePageViewport.offset(704,704,true))
        assertEquals(704,StablePageViewport.measuredHeight(360,800,96,true))
        assertEquals(-344,StablePageViewport.offset(360,704,true))
        assertEquals(752,StablePageViewport.measuredHeight(752,800,48,false))
        assertEquals(730,StablePageViewport.measuredHeight(730,800,96,true))
    }
    @Test fun keyboardClipDoesNotChangeLogicalPageHeight(){
        val nominal=StablePageViewport.nominalHeight(800,48)
        assertEquals(752,nominal)
        assertEquals(0,StablePageViewport.offset(752,nominal,true))
        assertEquals(-352,StablePageViewport.offset(400,nominal,true))
        assertEquals(-392,StablePageViewport.offset(360,nominal,true))
        assertEquals(0,StablePageViewport.offset(400,nominal,false))
        assertEquals(0,StablePageViewport.offset(800,nominal,true))
        assertEquals(1,StablePageViewport.nominalHeight(20,48))
        assertEquals(940,PageZoom.viewportPixels(nominal,80))
    }
    @Test fun toolbarTapDoesNotBecomeDrag(){
        val g=ToolbarDragGesture(100f,200f,8f)
        assertNull(g.move(103f,204f));assertNull(g.move(108f,200f));assertFalse(g.dragging)
    }
    @Test fun toolbarDragUsesIncrementalScreenDeltasAfterSlop(){
        val g=ToolbarDragGesture(100f,200f,8f)
        assertNull(g.move(104f,204f))
        assertEquals(9f to 12f,g.move(109f,212f));assertTrue(g.dragging)
        assertEquals(-2f to 6f,g.move(107f,218f))
        assertEquals(0f to 0f,g.move(107f,218f))
    }
    @Test fun miniLabelsKeepGenerationAndCompletionDistinct(){
        val previous=java.util.Locale.getDefault()
        try{
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("tr-TR"))
            assertEquals("Üretiyor",miniPhaseText(Phase.BUSY))
            assertEquals("Hazır",miniPhaseText(Phase.READY))
            assertEquals("Boşta",miniPhaseText(Phase.IDLE))
            assertEquals("Belirsiz",miniPhaseText(Phase.UNKNOWN))
            java.util.Locale.setDefault(java.util.Locale.US)
            assertEquals("Generating",miniPhaseText(Phase.BUSY))
            assertEquals("Ready",miniPhaseText(Phase.READY))
            assertEquals("Idle",miniPhaseText(Phase.IDLE))
            assertEquals("Unknown",miniPhaseText(Phase.UNKNOWN))
        }finally{java.util.Locale.setDefault(previous)}
    }
    @Test fun recoveryKeepsCurrentOrSavedConversation(){
        val saved="https://chatgpt.com/c/saved"
        assertEquals("https://chatgpt.com/c/current",recoveryPageUrl("https://chatgpt.com/c/current",saved))
        assertEquals(saved,recoveryPageUrl("about:blank",saved))
        assertEquals(saved,recoveryPageUrl(null,saved))
        assertEquals(saved,recoveryPageUrl("data:text/html,test",saved))
    }
}
