package com.osman.floatingbrowser

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import org.json.JSONArray

/** One disposable normal ChatGPT page, using the application's existing WebView cookie jar.
 * No native bridge, credentials extraction, private API or changes to live conversations. */
internal class RecentChatReader(
    private val context:Context,
    private val host:FrameLayout,
    private val done:(List<RecentChat>?)->Unit
){
    private val main=Handler(Looper.getMainLooper())
    private var web:WebView?=null
    private var closed=false
    private var loaded=false
    private var sidebarOpened=false
    private var deadline=0L
    private var previous=emptyList<RecentChat>()
    private var stable=0
    private val poll=Runnable{sample()}
    private val timeout=Runnable{finish(previous.takeIf{it.isNotEmpty()})}
    private fun valid(url:String?):Boolean{
        val u=Uri.parse(url.orEmpty())
        return u.scheme=="https"&&u.userInfo==null&&u.port in listOf(-1,443)&&chatHost(u.host)
    }
    fun start(){
        if(closed)return
        try{
            val view=WebView(ContextThemeWrapper(context,R.style.WebContentTheme))
            web=view
            view.alpha=0f
            view.importantForAccessibility=android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            view.isFocusable=false
            view.isFocusableInTouchMode=false
            view.settings.apply{
                javaScriptEnabled=true;domStorageEnabled=true
                allowFileAccess=false;allowContentAccess=false
                mixedContentMode=android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                javaScriptCanOpenWindowsAutomatically=false
                setSupportMultipleWindows(false)
                mediaPlaybackRequiresUserGesture=true
            }
            view.webViewClient=object:WebViewClient(){
                override fun shouldOverrideUrlLoading(v:WebView,r:WebResourceRequest):Boolean{
                    if(r.isForMainFrame&&!valid(r.url.toString())){finish(null);return true}
                    return false
                }
                override fun onPageStarted(v:WebView,url:String?,favicon:android.graphics.Bitmap?){
                    loaded=false;sidebarOpened=false;stable=0
                    if(!valid(url))finish(null)
                }
                override fun onPageFinished(v:WebView,url:String?){
                    if(closed||v!==web||!valid(url)||v.url!=url)return
                    loaded=true
                    main.removeCallbacks(poll)
                    main.post(poll)
                }
                override fun onReceivedError(v:WebView,r:WebResourceRequest,e:WebResourceError){
                    if(r.isForMainFrame)finish(null)
                }
                override fun onRenderProcessGone(v:WebView,detail:android.webkit.RenderProcessGoneDetail):Boolean{
                    finish(null);return true
                }
            }
            // Full-size but hidden behind the native chooser: the normal responsive
            // page can mount its sidebar without showing or disturbing another window.
            host.addView(view,0,FrameLayout.LayoutParams(-1,-1))
            deadline=SystemClock.elapsedRealtime()+18000L
            main.postDelayed(timeout,18000L)
            view.loadUrl("https://chatgpt.com/")
        }catch(_:Exception){finish(null)}
    }
    private val script by lazy{context.assets.open("chat-tools.js").bufferedReader().use{it.readText()}}
    private fun sample(){
        val v=web?:return
        if(closed||!loaded||!valid(v.url))return
        if(SystemClock.elapsedRealtime()>=deadline){finish(previous.takeIf{it.isNotEmpty()});return}
        val url=v.url
        val request="(function(){"+script+"\n;const t=window.__floatingChatTools;if(!t)return null;const rows=t.recentChats();const opened=rows.length===0&&"+(!sidebarOpened)+"&&t.openRecentSidebar();return {rows,opened};})()"
        runCatching{v.evaluateJavascript(request){raw->
            if(closed||v!==web||v.url!=url||!loaded)return@evaluateJavascript
            val obj=runCatching{org.json.JSONObject(raw.orEmpty())}.getOrNull()
            if(obj?.optBoolean("opened")==true)sidebarOpened=true
            val array=obj?.optJSONArray("rows")?:JSONArray()
            val rows=recentChatRows((0 until minOf(array.length(),80)).mapNotNull{i->
                val item=array.optJSONObject(i)?:return@mapNotNull null
                val title=item.optString("title").trim().take(180)
                val link=item.optString("url")
                if(title.isBlank()||recentChatKey(link)==null)null else RecentChat(title,link)
            },"")
            if(rows.isNotEmpty()){
                if(rows==previous)stable++ else {previous=rows;stable=0}
                if(stable>=2){finish(previous);return@evaluateJavascript}
            }
            main.postDelayed(poll,750L)
        }}.onFailure{finish(null)}
    }
    private fun finish(rows:List<RecentChat>?){
        if(closed)return
        close()
        done(rows)
    }
    fun close(){
        if(closed)return
        closed=true;main.removeCallbacks(poll);main.removeCallbacks(timeout)
        val view=web;web=null
        if(view!=null){
            runCatching{view.stopLoading()}
            runCatching{host.removeView(view)}
            runCatching{view.destroy()}
        }
    }
}
