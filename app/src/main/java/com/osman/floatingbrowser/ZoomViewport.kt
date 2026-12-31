package com.osman.floatingbrowser

import android.content.Context
import android.graphics.Canvas
import android.os.Build
import android.view.WindowInsets
import android.view.View
import android.widget.FrameLayout

object PageZoom {
    const val MIN=50
    const val MAX=200
    fun clamp(value:Int)=value.coerceIn(MIN,MAX)
    fun scale(percent:Int)=clamp(percent)/100f
    // Round up so the scaled viewport never leaves an empty strip at either edge.
    fun viewportPixels(visiblePixels:Int,percent:Int):Int {
        val p=clamp(percent).toLong()
        return ((visiblePixels.coerceAtLeast(0).toLong()*100+p-1)/p)
            .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }
}

/** Logical page dimensions are independent of temporary clipping by the IME or native toolbar. */
internal object StablePageViewport {
    fun nominalHeight(windowHeight:Int,toolbarHeight:Int)=(windowHeight-toolbarHeight).coerceAtLeast(1)
    fun measuredHeight(visibleHeight:Int,windowHeight:Int,normalChromeHeight:Int,temporaryClip:Boolean):Int =
        if(temporaryClip)maxOf(visibleHeight,nominalHeight(windowHeight,normalChromeHeight)) else visibleHeight.coerceAtLeast(1)
    fun childSize(width:Int,height:Int,previous:Pair<Int,Int>?,hidden:Boolean):Pair<Int,Int> =
        if(hidden&&previous!=null)previous else width.coerceAtLeast(1) to height.coerceAtLeast(1)
    fun offset(visibleHeight:Int,logicalHeight:Int,anchorBottom:Boolean):Int =
        if(anchorBottom)(visibleHeight-logicalHeight).coerceAtMost(0) else 0
}

/**
 * Keep the physical window and toolbar unchanged while changing the WebView's
 * real layout viewport. A smaller scale means a larger logical viewport.
 * Android ViewGroup's transformed dispatch maps pointer coordinates to the
 * child; Chromium computes fixed/sticky controls using the real viewport.
 * No injected CSS, no bitmap capture and no WebView recreation.
 */
internal class ZoomViewport(context:Context):FrameLayout(context) {
    private var zoom=100
    private var logicalHeight=0
    private var anchorBottom=false
    private var nominalWindowHeight=0
    private var normalChromeHeight=0
    private var temporaryClip=false
    private var measuredLogicalHeight=0
    private var hidden=false
    private var lastChildSize:Pair<Int,Int>?=null
    fun setHidden(value:Boolean){
        if(hidden==value)return
        hidden=value
        requestLayout()
    }
    init {
        clipChildren=true
        clipToPadding=true
        // The root owns keyboard avoidance. Do not forward IME resize insets
        // into Chromium's fixed layout viewport; other insets are preserved.
        if(Build.VERSION.SDK_INT>=30)setOnApplyWindowInsetsListener{_,insets->
            WindowInsets.Builder(insets)
                .setInsets(WindowInsets.Type.ime(),android.graphics.Insets.NONE)
                .setVisible(WindowInsets.Type.ime(),false)
                .build()
        }
    }
    fun setLogicalHeight(pixels:Int){
        val next=pixels.coerceAtLeast(1)
        if(logicalHeight==next)return
        logicalHeight=next
        requestLayout()
    }
    // Permanent chrome (including agent tabs) participates in page measurement.
    // The last normal chrome height is retained only while input temporarily clips the page.
    fun setWindowGeometry(windowHeight:Int,fallbackChrome:Int,clip:Boolean){
        val next=windowHeight.coerceAtLeast(1)
        val first=nominalWindowHeight==0
        if(first)normalChromeHeight=fallbackChrome.coerceAtLeast(0)
        if(!first&&nominalWindowHeight==next&&temporaryClip==clip)return
        nominalWindowHeight=next;temporaryClip=clip
        requestLayout()
    }
    fun setBottomAnchor(value:Boolean){
        if(anchorBottom==value)return
        anchorBottom=value
        requestLayout()
    }
    fun setPageZoom(percent:Int){
        val next=PageZoom.clamp(percent)
        if(zoom==next)return
        zoom=next
        requestLayout()
        invalidate()
    }
    override fun onMeasure(widthMeasureSpec:Int,heightMeasureSpec:Int){
        val width=View.MeasureSpec.getSize(widthMeasureSpec)
        val height=View.MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(width,height)
        if(nominalWindowHeight>0&&!hidden&&!temporaryClip&&height>0)normalChromeHeight=(nominalWindowHeight-height).coerceAtLeast(0)
        measuredLogicalHeight=if(nominalWindowHeight>0)
            StablePageViewport.measuredHeight(height,nominalWindowHeight,normalChromeHeight,temporaryClip)
            else logicalHeight.takeIf{it>0}?:height
        if(childCount>0){
            val child=getChildAt(0)
            // The dock is only a presentation surface: rotation and the
            // temporarily absent agent chrome must not reflow a hidden page.
            val size=StablePageViewport.childSize(PageZoom.viewportPixels(width,zoom),
                PageZoom.viewportPixels(measuredLogicalHeight,zoom),lastChildSize,hidden)
            lastChildSize=size
            child.measure(
                View.MeasureSpec.makeMeasureSpec(size.first,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(size.second,View.MeasureSpec.EXACTLY)
            )
        }
    }
    override fun onLayout(changed:Boolean,left:Int,top:Int,right:Int,bottom:Int){
        if(childCount==0)return
        val child=getChildAt(0)
        val scale=PageZoom.scale(zoom)
        child.pivotX=0f;child.pivotY=0f
        child.scaleX=scale;child.scaleY=scale
        val top=StablePageViewport.offset(height,measuredLogicalHeight,anchorBottom)
        child.layout(0,top,child.measuredWidth,top+child.measuredHeight)
    }
    override fun dispatchDraw(canvas:Canvas){
        val save=canvas.save()
        try{
            canvas.clipRect(0,0,width,height)
            super.dispatchDraw(canvas)
        }finally{canvas.restoreToCount(save)}
    }
}
