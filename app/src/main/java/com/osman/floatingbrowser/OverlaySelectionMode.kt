package com.osman.floatingbrowser

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.ActionMode
import android.view.Gravity
import android.view.Menu
import android.view.MenuInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import kotlin.math.roundToInt

// In an overlay there is no Activity decor to host Chromium's floating ActionMode.
// Use its real Menu/Callback contract, but render the actions inside the existing window.
internal class ContextMenuPanel(private val host:FrameLayout,anchor:View,private val bottomBar:Boolean){
    private val context=host.context
    private fun dp(v:Int)=(v*context.resources.displayMetrics.density).roundToInt()
    private val row=LinearLayout(context).apply{
        orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL
        setPadding(dp(4),0,dp(4),0)
    }
    private val scroll=HorizontalScrollView(context).apply{
        isHorizontalScrollBarEnabled=false
        isFillViewport=false
        elevation=dp(10).toFloat()
        background=GradientDrawable().apply{
            setColor(0xFF292C33.toInt());cornerRadius=dp(14).toFloat()
            setStroke(dp(1),0xFF555A65.toInt())
        }
        addView(row,ViewGroup.LayoutParams(-2,-2))
    }
    fun clear(){row.removeAllViews()}
    fun addAction(label:CharSequence,enabled:Boolean=true,action:()->Unit){
        val button=TextView(context).apply{
            text=label;textSize=14f;setTextColor(if(enabled)Color.WHITE else 0xFF9699A1.toInt())
            gravity=Gravity.CENTER;setPadding(dp(12),dp(10),dp(12),dp(10))
            minHeight=dp(44);isEnabled=enabled;isClickable=enabled
            if(enabled)setOnClickListener{action()}
        }
        row.addView(button,LinearLayout.LayoutParams(-2,-2))
    }
    fun show():View{
        if(scroll.parent==null)host.addView(scroll,FrameLayout.LayoutParams(-1,-2,
            Gravity.CENTER_HORIZONTAL or if(bottomBar)Gravity.TOP else Gravity.BOTTOM).apply{
                setMargins(dp(6),dp(6),dp(6),dp(6))
            })
        return scroll
    }
    fun dismiss(){if(scroll.parent===host)host.removeView(scroll)}
}

internal class OverlaySelectionMode(
    private val host:FrameLayout,anchor:View,private val callback:ActionMode.Callback,
    type:Int,bottomBar:Boolean,private val onFinished:(OverlaySelectionMode)->Unit
):ActionMode(){
    private val popup=PopupMenu(host.context,anchor)
    private val actions=popup.menu
    private val panel=ContextMenuPanel(host,anchor,bottomBar)
    private var titleText:CharSequence?=null
    private var subtitleText:CharSequence?=null
    private var custom:View?=null
    private var finished=false
    init{setType(type)}
    fun start():Boolean{
        val created=callback.onCreateActionMode(this,actions)
        if(!created||finished)return false
        invalidate()
        return !finished
    }
    override fun getMenu():Menu=actions
    override fun getMenuInflater():MenuInflater=popup.menuInflater
    override fun setTitle(title:CharSequence?){titleText=title}
    override fun setTitle(resId:Int){setTitle(host.context.getText(resId))}
    override fun setSubtitle(subtitle:CharSequence?){subtitleText=subtitle}
    override fun setSubtitle(resId:Int){setSubtitle(host.context.getText(resId))}
    override fun getTitle():CharSequence?=titleText
    override fun getSubtitle():CharSequence?=subtitleText
    override fun setCustomView(view:View?){custom=view}
    override fun getCustomView():View?=custom
    override fun invalidate(){
        if(finished)return
        callback.onPrepareActionMode(this,actions)
        if(finished)return
        panel.clear()
        for(i in 0 until actions.size()){
            val item=actions.getItem(i)
            if(item.isVisible)panel.addAction(item.title?: "",item.isEnabled){
                if(!finished)callback.onActionItemClicked(this,item)
            }
        }
        panel.addAction("×"){finish()}
        panel.show()
    }
    override fun invalidateContentRect(){/* fixed edge toolbar does not chase selection handles */}
    override fun finish(){
        if(finished)return
        finished=true;panel.dismiss()
        try{callback.onDestroyActionMode(this)}finally{onFinished(this)}
    }
}
