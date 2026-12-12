package com.osman.floatingbrowser

import android.graphics.Rect
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView

/** The release variant has no test page, state or externally accessible hook. */
internal object MonitorFixture{
    fun attach(web:WebView,minimize:()->Unit,bounds:()->Rect)=Unit
    fun response(r:WebResourceRequest):WebResourceResponse?=null
}
