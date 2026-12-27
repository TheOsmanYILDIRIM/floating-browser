package com.osman.floatingbrowser

import android.content.Intent
import android.net.Uri
import android.graphics.Color
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class MiniMonitorDeviceTest{
    private val inst=InstrumentationRegistry.getInstrumentation()
    private fun <T> main(block:()->T):T{
        var value:Result<T>?=null
        inst.runOnMainSync{value=runCatching(block)}
        return requireNotNull(value).getOrThrow()
    }
    private fun await(label:String,timeout:Long=20000,check:()->Boolean){
        val end=SystemClock.elapsedRealtime()+timeout
        while(SystemClock.elapsedRealtime()<end){
            if(check())return
            SystemClock.sleep(200)
        }
        fail("Timeout: "+label+"; native="+main{BrowserState.sessions.map{it.mode.name+"/"+it.phase.name}})
    }
    private fun eval(js:String):String{
        val done=CountDownLatch(1);var result=""
        main{requireNotNull(MonitorFixture.window).web.evaluateJavascript(js){result=it;done.countDown()}}
        assertTrue("WebView JS callback",done.await(10,TimeUnit.SECONDS))
        return result
    }
    private fun phase()=main{BrowserState.sessions.singleOrNull()?.phase}
    private fun colorCount(expected:Int):Int{
        val rect=main{MonitorFixture.window?.bounds?.invoke()?:Rect()}
        val image=inst.uiAutomation.takeScreenshot()?:return 0
        try{
            val l=rect.left.coerceIn(0,image.width);val r=rect.right.coerceIn(l,image.width)
            val t=rect.top.coerceIn(0,image.height);val b=rect.bottom.coerceIn(t,image.height)
            var count=0
            for(y in t until b)for(x in l until r){
                val p=image.getPixel(x,y)
                if(kotlin.math.abs(Color.red(p)-Color.red(expected))<=8&&
                   kotlin.math.abs(Color.green(p)-Color.green(expected))<=8&&
                   kotlin.math.abs(Color.blue(p)-Color.blue(expected))<=8)count++
            }
            return count
        }finally{image.recycle()}
    }
    private fun bubbleTouch(hold:Long=0){
        val rect=main{requireNotNull(MonitorFixture.window).bounds.invoke()}
        assertTrue("Bubble has real hit area",rect.width()>0&&rect.height()>0)
        val start=SystemClock.uptimeMillis()
        fun send(action:Int){
            val event=MotionEvent.obtain(start,SystemClock.uptimeMillis(),action,rect.exactCenterX(),rect.exactCenterY(),0)
            event.source=InputDevice.SOURCE_TOUCHSCREEN
            try{assertTrue("Touch injection",inst.uiAutomation.injectInputEvent(event,true))}finally{event.recycle()}
        }
        send(MotionEvent.ACTION_DOWN)
        if(hold>0)SystemClock.sleep(hold)
        send(MotionEvent.ACTION_UP)
    }
    private fun panelText(label:String):Boolean =
        inst.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText(label)?.isNotEmpty()==true
    private fun hasPreview(node:android.view.accessibility.AccessibilityNodeInfo?):Boolean{
        if(node==null)return false
        if(node.contentDescription?.contains("Sayfa önizlemesi")==true)return true
        return (0 until node.childCount).any{hasPreview(node.getChild(it))}
    }
    private fun closePanel(){
        assertTrue(inst.uiAutomation.injectInputEvent(KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_BACK),true))
        assertTrue(inst.uiAutomation.injectInputEvent(KeyEvent(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_BACK),true))
    }
    @Test fun realWebViewMiniBadgeTransitions(){
        val c=inst.targetContext
        // Real Chromium child, with synthetic IME/toolbar clip sizes:
        // exact page dimensions must survive every temporary resize and zoom.
        main{
            val viewport=ZoomViewport(c)
            val child=android.webkit.WebView(c)
            try{
                viewport.addView(child)
                viewport.setLogicalHeight(752)
                viewport.setBottomAnchor(true)
                viewport.setPageZoom(80)
                fun clip(h:Int){
                    viewport.measure(android.view.View.MeasureSpec.makeMeasureSpec(320,android.view.View.MeasureSpec.EXACTLY),
                        android.view.View.MeasureSpec.makeMeasureSpec(h,android.view.View.MeasureSpec.EXACTLY))
                    viewport.layout(0,0,320,h)
                    assertEquals(400,child.width)
                    assertEquals(940,child.height)
                    assertEquals(h-752,child.top)
                }
                for(h in listOf(752,480,400,360,480,752))clip(h)
                viewport.setWindowGeometry(800,48,false)
                fun agentClip(h:Int,expectedHeight:Int,expectedTop:Int){
                    viewport.measure(android.view.View.MeasureSpec.makeMeasureSpec(320,android.view.View.MeasureSpec.EXACTLY),
                        android.view.View.MeasureSpec.makeMeasureSpec(h,android.view.View.MeasureSpec.EXACTLY))
                    viewport.layout(0,0,320,h)
                    assertEquals(expectedHeight,child.height)
                    assertEquals(expectedTop,child.top)
                }
                agentClip(704,880,0) // two permanent toolbar rows; header is not clipped
                viewport.setWindowGeometry(800,48,true)
                agentClip(360,880,-344) // temporary IME clipping keeps previous logical dimensions
                viewport.setWindowGeometry(800,48,false)
                agentClip(752,940,0) // removed agent row restores page height
            }finally{viewport.removeView(child);child.destroy()}
        }
        main{ReplySettings.save(c,ReplyPreferences(mode=ReplyMode.INDICATOR))}
        inst.startActivitySync(Intent(Intent.ACTION_VIEW,Uri.parse(MonitorFixture.URL),c,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        await("fixture and native IDLE"){MonitorFixture.window!=null&&phase()==Phase.IDLE}
        assertEquals("true",eval("typeof window.fixtureStart==='function'"))
        assertEquals("true",eval("window.fixtureStart()"))
        await("expanded BUSY"){phase()==Phase.BUSY}
        main{requireNotNull(MonitorFixture.window).minimize()}
        await("mini blue badge"){main{BrowserState.sessions.single().mode==Mode.MINI}&&phase()==Phase.BUSY&&colorCount(0xFF65ADFF.toInt())>=12}
        assertEquals("true",eval("window.fixtureFinish()"))
        await("mini native READY and green badge"){phase()==Phase.READY&&colorCount(0xFF75E29A.toInt())>=12}
        // Also start a new turn while the WebView is already minimized.
        assertEquals("true",eval("window.fixtureStart()"))
        await("second mini BUSY and blue"){phase()==Phase.BUSY&&colorCount(0xFF65ADFF.toInt())>=12}
        assertEquals("true",eval("window.fixtureFinish()"))
        await("second mini READY and green"){phase()==Phase.READY&&colorCount(0xFF75E29A.toInt())>=12}
        val original=main{requireNotNull(MonitorFixture.window).web}
        main{AppearanceSettings.save(c,AppearanceSettings.value.copy(miniOpacity=.10f))}
        SystemClock.sleep(300)
        bubbleTouch()
        await("10% opacity tap restores live WebView"){
            main{BrowserState.sessions.single().mode!=Mode.MINI&&MonitorFixture.window?.web===original}
        }
        main{requireNotNull(MonitorFixture.window).minimize()}
        await("mini for long press"){main{BrowserState.sessions.single().mode==Mode.MINI}}
        main{AppearanceSettings.save(c,AppearanceSettings.value.copy(miniOpacity=1f))}
        await("read reply keeps actual READY but green is dismissed"){
            phase()==Phase.READY&&colorCount(0xFF75E29A.toInt())<12
        }
        assertEquals("true",eval("window.fixtureStart()"))
        await("new reply after acknowledgement starts blue"){phase()==Phase.BUSY&&colorCount(0xFF65ADFF.toInt())>=12}
        assertEquals("true",eval("window.fixtureFinish()"))
        await("new unread reply restores green"){phase()==Phase.READY&&colorCount(0xFF75E29A.toInt())>=12}
        bubbleTouch(ViewConfiguration.getLongPressTimeout().toLong()+150)
        await("long press opens overview"){panelText("Açık pencereler")}
        await("actual page thumbnail rendered"){hasPreview(inst.uiAutomation.rootInActiveWindow)}
        assertTrue("Overview does not expand a page",main{BrowserState.sessions.single().mode==Mode.MINI})
        closePanel()
        await("overview closed"){!panelText("Açık pencereler")}
        bubbleTouch();bubbleTouch()
        await("double tap opens new tab shortcuts"){panelText("Yeni sekme")}
        assertTrue("Quick panel does not create a WebView by itself",main{BrowserState.sessions.single().mode==Mode.MINI&&MonitorFixture.window?.web===original})
        closePanel()
        println("MINI_DEVICE_PASS: native and screenshot blue/green transitions, two turns, low-alpha tap, long press overview, double tap shortcuts")
    }
}
