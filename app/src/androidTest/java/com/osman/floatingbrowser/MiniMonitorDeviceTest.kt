package com.osman.floatingbrowser

import android.content.Intent
import android.net.Uri
import android.graphics.Color
import android.graphics.Rect
import android.os.SystemClock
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
    @Test fun realWebViewMiniBadgeTransitions(){
        val c=inst.targetContext
        main{ReplySettings.save(c,ReplyPreferences(mode=ReplyMode.INDICATOR))}
        inst.startActivitySync(Intent(Intent.ACTION_VIEW,Uri.parse(MonitorFixture.URL),c,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        await("fixture and native IDLE"){MonitorFixture.window!=null&&phase()==Phase.IDLE}
        assertEquals("true",eval("typeof window.fixtureStart==='function'"))
        assertEquals("true",eval("window.fixtureStart()"))
        await("expanded BUSY"){phase()==Phase.BUSY}
        main{requireNotNull(MonitorFixture.window).minimize()}
        await("mini blue badge"){main{BrowserState.sessions.single().mode==Mode.MINI}&&phase()==Phase.BUSY&&colorCount(0xFF88AEFF.toInt())>=12}
        assertEquals("true",eval("window.fixtureFinish()"))
        await("mini native READY and green badge"){phase()==Phase.READY&&colorCount(0xFF6DE1B5.toInt())>=12}
        // Also start a new turn while the WebView is already minimized.
        assertEquals("true",eval("window.fixtureStart()"))
        await("second mini BUSY and blue"){phase()==Phase.BUSY&&colorCount(0xFF88AEFF.toInt())>=12}
        assertEquals("true",eval("window.fixtureFinish()"))
        await("second mini READY and green"){phase()==Phase.READY&&colorCount(0xFF6DE1B5.toInt())>=12}
        println("MINI_DEVICE_PASS: native and screenshot blue/green transitions, two turns")
    }
}
