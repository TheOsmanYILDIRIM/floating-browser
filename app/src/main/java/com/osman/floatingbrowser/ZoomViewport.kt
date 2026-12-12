package com.osman.floatingbrowser

import android.content.Context
import android.graphics.Canvas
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

/**
 * Keep the physical window and toolbar unchanged while changing the WebView's
 * real layout viewport. A smaller scale means a larger logical viewport.
 * Android ViewGroup's transformed dispatch maps pointer coordinates to the
 * child; Chromium computes fixed/sticky controls using the real viewport.
 * No injected CSS, no bitmap capture and no WebView recreation.
 */
internal class ZoomViewport(context:Context):FrameLayout(context) {
    private var zoom=100
    private var skipPageDraw=false
    // Draw gate only: keep the WebView attached, visible, measured and running.
    // Do not change viewport size, renderer priority, lifecycle or JS timers.
    fun setPageDrawingSuppressed(suppressed:Boolean){
        if(skipPageDraw==suppressed)return
        skipPageDraw=suppressed
        invalidate()
        if(!suppressed&&childCount>0)getChildAt(0).invalidate()
    }
    init {
        clipChildren=true
        clipToPadding=true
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
        if(childCount>0){
            val child=getChildAt(0)
            child.measure(
                View.MeasureSpec.makeMeasureSpec(PageZoom.viewportPixels(width,zoom),View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(PageZoom.viewportPixels(height,zoom),View.MeasureSpec.EXACTLY)
            )
        }
    }
    override fun onLayout(changed:Boolean,left:Int,top:Int,right:Int,bottom:Int){
        if(childCount==0)return
        val child=getChildAt(0)
        val scale=PageZoom.scale(zoom)
        child.pivotX=0f;child.pivotY=0f
        child.scaleX=scale;child.scaleY=scale
        child.layout(0,0,child.measuredWidth,child.measuredHeight)
    }
    override fun dispatchDraw(canvas:Canvas){
        if(skipPageDraw)return
        val save=canvas.save()
        try{
            canvas.clipRect(0,0,width,height)
            super.dispatchDraw(canvas)
        }finally{canvas.restoreToCount(save)}
    }
}
