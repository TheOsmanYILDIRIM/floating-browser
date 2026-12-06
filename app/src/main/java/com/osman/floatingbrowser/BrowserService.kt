package com.osman.floatingbrowser

import android.app.*
import android.content.*
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.view.*
import android.view.WindowInsets as AndroidInsets
import android.view.inputmethod.InputMethodManager
import android.webkit.*
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.*
import androidx.savedstate.*
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import kotlin.math.roundToInt

private class WindowOwner:LifecycleOwner,ViewModelStoreOwner,SavedStateRegistryOwner {
    private val life=LifecycleRegistry(this)
    private val saved=SavedStateRegistryController.create(this)
    override val lifecycle:Lifecycle get()=life
    override val viewModelStore=ViewModelStore()
    override val savedStateRegistry get()=saved.savedStateRegistry
    init {saved.performAttach();saved.performRestore(null);life.currentState=Lifecycle.State.RESUMED}
    fun dispose(){life.currentState=Lifecycle.State.DESTROYED;viewModelStore.clear()}
}
class BrowserService:Service() {
    private val windows=LinkedHashMap<String,BrowserWindow>()
    private lateinit var wm:WindowManager
    private lateinit var overlayContext:Context
    private val appearanceListener=SharedPreferences.OnSharedPreferenceChangeListener{_,_->windows.values.toList().forEach{it.applyAppearance()}}
    private fun selectWindow(id:String){
        val target=windows[id]?:return
        windows.values.toList().filter{it!==target&&it.s.mode!=Mode.MINI}.forEach{it.change(Mode.MINI)}
        target.activate()
    }
    override fun onBind(intent:Intent?)=null
    override fun onCreate(){super.onCreate();AutomationSettings.load(this);AppearanceSettings.load(this)
        getSharedPreferences(AppearanceSettings.PREFS,0).registerOnSharedPreferenceChangeListener(appearanceListener)
        overlayContext=if(Build.VERSION.SDK_INT>=30) {
            val display=(getSystemService(DISPLAY_SERVICE) as android.hardware.display.DisplayManager).getDisplay(android.view.Display.DEFAULT_DISPLAY)
            createDisplayContext(requireNotNull(display)).createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,null)
        }else this
        wm=overlayContext.getSystemService(WINDOW_SERVICE) as WindowManager
        val nm=getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel("live","Canlı tarayıcı",NotificationManager.IMPORTANCE_LOW))
        notifyForeground()
    }
    private fun notifyForeground(){
        val pi=PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop=PendingIntent.getService(this,1,Intent(this,BrowserService::class.java).setAction("stop"),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n=Notification.Builder(this,"live").setContentTitle("Floating Browser").setContentText("Canlı oturumlar: "+windows.size)
            .setSmallIcon(com.osman.floatingbrowser.R.drawable.ic_float).setContentIntent(pi).setOngoing(true).addAction(Notification.Action.Builder(null,"Kapat",stop).build()).build()
        startForeground(12,n)
    }
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        if(!Settings.canDrawOverlays(this)){stopSelf();return START_NOT_STICKY}
        when(intent?.action){
            "open"->{if(windows.isEmpty())BrowserState.restore(this).forEach{add(it)}
                add(Session(start=intent.getStringExtra("url")?:"https://chatgpt.com/"))}
            "restore"->if(windows.isEmpty())BrowserState.restore(this).forEach{add(it)}
            "expand"->intent.getStringExtra("id")?.let(::selectWindow)
            "close"->windows[intent.getStringExtra("id")]?.let{remove(it)}
            "stop"->{windows.values.toList().forEach{remove(it)};stopSelf()}
            else -> if(windows.isEmpty())BrowserState.restore(this).forEach{add(it)}
        }
        if(windows.isEmpty())stopSelf() else notifyForeground()
        return if(windows.isEmpty()) START_NOT_STICKY else START_STICKY
    }
    private fun add(s:Session,load:Boolean=true):BrowserWindow? {
        if(windows.size>=8){Toast.makeText(this,"En fazla 8 canlı pencere",Toast.LENGTH_SHORT).show();return null}
        val w=BrowserWindow(s);windows[s.id]=w;BrowserState.sessions.add(s)
        return try{w.attach(load);BrowserState.store(this);notifyForeground();w}catch(e:Exception){
            windows.remove(s.id);BrowserState.sessions.remove(s);w.dispose();Toast.makeText(this,"Pencere açılamadı",Toast.LENGTH_SHORT).show();null}
    }
    private fun remove(w:BrowserWindow){windows.remove(w.s.id);BrowserState.sessions.remove(w.s);w.dispose();BrowserState.store(this)
        if(windows.isEmpty())stopSelf() else notifyForeground()}
    private fun focus(w:BrowserWindow){windows.values.forEach{if(it!==w)it.setFocus(false)};w.setFocus(true)}
    override fun onConfigurationChanged(newConfig:android.content.res.Configuration){super.onConfigurationChanged(newConfig);windows.values.forEach{it.layout()}}
    override fun onDestroy(){getSharedPreferences(AppearanceSettings.PREFS,0).unregisterOnSharedPreferenceChangeListener(appearanceListener);BrowserState.store(this);windows.values.toList().forEach{it.dispose()};windows.clear();BrowserState.sessions.clear();super.onDestroy()}
    private fun dp(n:Int)=(n*resources.displayMetrics.density).roundToInt()
    @Suppress("DEPRECATION")
    private fun bounds():Rect {
        if(Build.VERSION.SDK_INT>=30){
            val m=wm.currentWindowMetrics;val b=Rect(m.bounds);val i=m.windowInsets.getInsetsIgnoringVisibility(AndroidInsets.Type.systemBars() or AndroidInsets.Type.displayCutout())
            return Rect(b.left+i.left,b.top+i.top,b.right-i.right,b.bottom-i.bottom)
        }
        val p=android.graphics.Point();wm.defaultDisplay.getSize(p);return Rect(0,0,p.x,p.y)
    }
    inner class BrowserWindow(val s:Session) {
        private val owner=WindowOwner()
        private val root=object:FrameLayout(overlayContext){
            override fun dispatchTouchEvent(event:MotionEvent):Boolean {
                if(event.action==MotionEvent.ACTION_OUTSIDE){
                    // IME windows sit above overlays; an outside event can be a keyboard tap.
                    if(keyboard>0 || imeVisible())return false
                    val target=AutomationSettings.value.outside(s.mode,menuOpen)
                    if(target!=null)change(target)
                    else if(!menuOpen&&focused){setFocus(false);layout()}
                    return false
                }
                if(s.mode==Mode.MINI)return miniTouch(event)
                if(event.action==MotionEvent.ACTION_DOWN && !focused)focus(this@BrowserWindow)
                return super.dispatchTouchEvent(event)
            }
            override fun dispatchKeyEvent(event:KeyEvent):Boolean {
                if(event.keyCode==KeyEvent.KEYCODE_BACK && event.action==KeyEvent.ACTION_UP && s.mode!=Mode.MINI && keyboard==0){
                    if(managerOpen)showManager(false)else if(web.canGoBack())web.goBack()else change(Mode.MINI)
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }
        private val content=LinearLayout(overlayContext).apply{orientation=LinearLayout.VERTICAL}
        private val chrome=ComposeView(overlayContext)
        private val bubble=ComposeView(overlayContext)
        private val manager=ComposeView(overlayContext)
        private var managerOpen by mutableStateOf(false)
        private var bottomBar=false
        private var pageEpoch=0L
        private var pollPending=false
        private var web=WebView(overlayContext)
        private var attached=false
        private var focused=false
        private var menuOpen by mutableStateOf(false)
        private var pickerOpen=false
        private var keyboard=0
        private var imeScheduled=false
        private var pendingIme=0
        private var miniActive=false
        private var miniMoved=false
        private var miniPointer=-1
        private var miniDownX=0f
        private var miniDownY=0f
        private var miniStartX=0
        private var miniStartY=0
        private var miniTargetX=0
        private var miniTargetY=0
        private var miniBounds=Rect()
        private var miniFrameScheduled=false
        private var pendingExpand=false
        private var lastWindow= intArrayOf()
        private val miniFrame=Runnable {miniFrameScheduled=false;flushMini()}
        private val imeCommit=Runnable {
            if(attached&&focused&&s.mode!=Mode.MINI&&keyboard!=pendingIme){keyboard=pendingIme;layout()}
        }
        private val imeSample=Runnable {imeScheduled=false;sampleIme()}
        private val phasePoll=object:Runnable {
            override fun run(){
                if(!attached)return
                val v=web
                val url=v.url
                if(!pollPending&&chatHost(Uri.parse(url?:"").host)){
                    val epoch=pageEpoch
                    pollPending=true
                    v.evaluateJavascript("typeof window.__floatingSnapshot === 'function' ? window.__floatingSnapshot() : null"){raw->
                        if(epoch==pageEpoch)pollPending=false
                        if(attached&&v===web&&epoch==pageEpoch){
                            if(raw=="null"||raw==null) v.evaluateJavascript(script,null)
                            else runCatching{
                                val o=JSONObject(raw)
                                if(o.optString("url")==v.url){
                                    val title=o.optString("title")
                                    if(title.isNotBlank()&&title!=s.title){s.title=title.take(100);BrowserState.store(this@BrowserService)}
                                    applyPhase(Phase.valueOf(o.getString("phase")))
                                }
                            }
                        }
                    }
                }
                root.postDelayed(this,1200)
            }
        }
        private var lastX=0
        private var lastY=0
        private var baseW=0
        private var baseH=0
        private var dragX=0f
        private var dragY=0f
        private var wasMode=s.restoreMode
        private var lastGesture=0L
        private var downloadAllowedUntil=0L
        private fun supportedBridge(uri:Uri):Boolean = uri.scheme=="https" && (uri.port==-1||uri.port==443) &&
            (chatHost(uri.host)||uri.host=="colab.research.google.com")
        private val downloads=Downloads(this@BrowserService){s.error=it;Toast.makeText(this@BrowserService,it,Toast.LENGTH_LONG).show()}
        private val script=assets.open("browser.js").bufferedReader().use{it.readText()}
        private val lp=WindowManager.LayoutParams(1,1,WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT).apply{
                gravity=Gravity.TOP or Gravity.LEFT
                softInputMode=WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
                if(Build.VERSION.SDK_INT>=30)setFitInsetsTypes(0)
            }
        fun attach(load:Boolean){
            root.setViewTreeLifecycleOwner(owner);root.setViewTreeViewModelStoreOwner(owner);root.setViewTreeSavedStateRegistryOwner(owner)
            root.clipChildren=true;root.clipToOutline=true
            root.background=GradientDrawable().apply{setColor(0xFF101113.toInt());cornerRadius=dp(18).toFloat();setStroke(dp(1),0xFF41454E.toInt())}
            chrome.setContent{FloatTheme{Toolbar()}}
            chrome.addOnLayoutChangeListener{_,_,_,_,_,_,_,_,_->if(s.mode==Mode.MINI)content.translationY=if(bottomBar)0f else -chrome.height.toFloat()}
            bubble.setContent{FloatTheme{Mini()}}
            content.addView(chrome,LinearLayout.LayoutParams(-1,-2))
            configureWeb(web)
            content.addView(web,LinearLayout.LayoutParams(-1,0,1f))
            root.addView(content,FrameLayout.LayoutParams(1,1))
            manager.setContent{FloatTheme{ManagerPanel()}}
            manager.visibility=View.GONE
            root.addView(manager,FrameLayout.LayoutParams(-1,-1))
            root.addView(bubble,FrameLayout.LayoutParams(-1,-1))
            applyAppearance()
            layout();wm.addView(root,lp);attached=true
            root.setOnApplyWindowInsetsListener{_,insets->scheduleIme();insets}
            root.viewTreeObserver.addOnGlobalLayoutListener{scheduleIme()}
            if(s.mode!=Mode.MINI)focus(this)
            layout();root.requestApplyInsets()
            if(load)web.loadUrl(normalizeUrl(s.url))
            root.postDelayed(phasePoll,800)
        }
        fun applyAppearance(){
            val next=AppearanceSettings.value.bottomBar
            if(next!=bottomBar){
                bottomBar=next
                content.removeView(chrome)
                content.addView(chrome,if(bottomBar)content.childCount else 0,LinearLayout.LayoutParams(-1,-2))
            }
            layout()
        }
        fun activate(){
            showManager(false)
            if(s.mode==Mode.MINI)change(wasMode)else focus(this)
        }
        private fun showManager(show:Boolean){
            managerOpen=show
            manager.visibility=if(show&&s.mode!=Mode.MINI)View.VISIBLE else View.GONE
            if(show){menuOpen=false;web.clearFocus()}
        }
        private fun imeVisible():Boolean = Build.VERSION.SDK_INT>=30&&root.rootWindowInsets?.isVisible(AndroidInsets.Type.ime())==true
        private fun scheduleIme(){
            if(!attached||!focused||s.mode==Mode.MINI||imeScheduled)return
            imeScheduled=true
            root.postOnAnimation(imeSample)
        }
        private fun sampleIme(){
            if(!attached||!focused||s.mode==Mode.MINI)return
            val b=bounds()
            val frame=Rect()
            root.getWindowVisibleDisplayFrame(frame)
            val frameOverlap=if(frame.bottom>0)(b.bottom-frame.bottom).coerceIn(0,b.height())else 0
            var candidate=if(frameOverlap>=dp(80))frameOverlap else 0
            if(Build.VERSION.SDK_INT>=30){
                val metrics=wm.currentWindowMetrics
                val insets=metrics.windowInsets
                val ime=insets.getInsets(AndroidInsets.Type.ime()).bottom
                if(insets.isVisible(AndroidInsets.Type.ime())&&ime>0)
                    candidate=(b.bottom-(metrics.bounds.bottom-ime)).coerceIn(0,b.height())
                else if(imeVisible()&&candidate==0){
                    // Local insets can become zero once this window has moved above the keyboard.
                    val local=root.rootWindowInsets?.getInsets(AndroidInsets.Type.ime())?.bottom?:0
                    if(local>0){
                        val loc=IntArray(2);root.getLocationOnScreen(loc)
                        candidate=(b.bottom-(loc[1]+root.height-local)).coerceIn(0,b.height())
                    }
                    if(candidate==0)candidate=maxOf(keyboard,pendingIme)
                }
            }
            if(candidate!=pendingIme){
                pendingIme=candidate
                root.removeCallbacks(imeCommit)
                root.postDelayed(imeCommit,if(candidate==0)140L else 75L)
            }
        }
        private fun applyPhase(p:Phase){
            val target=AutomationSettings.value.completion(s.phase,p,s.mode,wasMode,pickerOpen||Picker.callback!=null)
            s.phase=p
            if(p!=Phase.READY)pendingExpand=false
            if(target!=null&&attached){
                if(miniActive)pendingExpand=true else change(target,requestFocus=false)
            }
        }
        @Suppress("SetJavaScriptEnabled")
        private fun configureWeb(v:WebView){
            v.setBackgroundColor(0xFF101113.toInt())
            v.settings.apply{
                javaScriptEnabled=true;domStorageEnabled=true;databaseEnabled=true
                allowFileAccess=false;allowContentAccess=true
                mixedContentMode=WebSettings.MIXED_CONTENT_NEVER_ALLOW
                javaScriptCanOpenWindowsAutomatically=false;setSupportMultipleWindows(true)
                useWideViewPort=true;loadWithOverviewMode=true;builtInZoomControls=true;displayZoomControls=false
                textZoom=s.zoom;mediaPlaybackRequiresUserGesture=true
            }
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(v,true)
            v.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT,false)
            applyDesktop(v)
            val rules=setOf("https://chatgpt.com","https://chat.openai.com","https://colab.research.google.com")
            if(WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)){
                // Origin and main-frame are verified for every message. Never expose credentials to JS.
                WebViewCompat.addWebMessageListener(v,"FloatingBridge",rules){view,message,origin,isMainFrame,reply->
                    val current=Uri.parse(view.url?:"")
                    if(!isMainFrame||!supportedBridge(origin)||!supportedBridge(current)||origin.host!=current.host)return@addWebMessageListener
                    val raw=message.data?:return@addWebMessageListener
                    if(raw.length>105000)return@addWebMessageListener
                    runCatching{val o=JSONObject(raw)
                        if(o.optString("kind")=="phase"){
                            // Status is consumed from a single ordered native snapshot path.
                            // A delayed bridge message must not overwrite a newer READY snapshot.
                        }else {
                            if(o.optString("kind")=="begin" && SystemClock.elapsedRealtime()>maxOf(lastGesture+15000L,downloadAllowedUntil)){
                                reply.postMessage(o.optString("ack")+"|0")
                            }else downloads.messageAsync(o){ok->reply.postMessage(o.optString("ack")+"|"+if(ok)"1" else "0")}
                        }
                    }.onFailure{s.error="Sayfa mesajı işlenemedi"}
                }
                if(WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))
                    WebViewCompat.addDocumentStartJavaScript(v,script,rules)
            }
            v.webViewClient=object:WebViewClient(){
                override fun shouldOverrideUrlLoading(view:WebView,request:WebResourceRequest):Boolean {
                    val u=request.url
                    if(u.scheme=="https")return false
                    if(u.scheme=="http"){view.loadUrl("https://"+u.toString().substringAfter("://"));return true}
                    if(request.isForMainFrame&&request.hasGesture()&&u.scheme in setOf("mailto","tel")){
                        runCatching{startActivity(Intent(Intent.ACTION_VIEW,u).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))}
                    }
                    return true
                }
                override fun onPageStarted(view:WebView,url:String?,favicon:android.graphics.Bitmap?){super.onPageStarted(view,url,favicon);pageEpoch++;pollPending=false;s.phase=Phase.UNKNOWN;s.error="";downloadAllowedUntil=0L;lastGesture=0L;downloads.cancelAll()}
                override fun doUpdateVisitedHistory(view:WebView,url:String?,isReload:Boolean){if(url?.startsWith("https://")==true){s.url=url;BrowserState.store(this@BrowserService)}}
                override fun onPageFinished(view:WebView,url:String?){
                    if(url?.startsWith("https://")==true){s.url=url;BrowserState.store(this@BrowserService)
                        if(supportedBridge(Uri.parse(url)))view.evaluateJavascript(script,null)
                    };CookieManager.getInstance().flush()
                }
                override fun onReceivedError(view:WebView,request:WebResourceRequest,error:WebResourceError){
                    if(request.isForMainFrame){s.phase=Phase.ERROR;s.error=error.description.toString()}
                }
                override fun onRenderProcessGone(view:WebView,detail:RenderProcessGoneDetail):Boolean {
                    if(view!==web)return true
                    pageEpoch++;pollPending=false;content.removeView(view);view.destroy();s.phase=Phase.ERROR;s.error="WebView kapandı; Yenile ile geri aç."
                    web=WebView(overlayContext);configureWeb(web);content.addView(web,if(bottomBar)0 else content.childCount,LinearLayout.LayoutParams(-1,0,1f));return true
                }
            }
            v.webChromeClient=object:WebChromeClient(){
                override fun onProgressChanged(view:WebView,newProgress:Int){s.progress=newProgress}
                override fun onReceivedTitle(view:WebView,title:String?){
                    val next=title?.take(100)?.takeIf{it.isNotBlank()}?:return
                    if(s.title!=next){s.title=next;BrowserState.store(this@BrowserService)}
                }
                override fun onCreateWindow(view:WebView,isDialog:Boolean,isUserGesture:Boolean,resultMsg:Message):Boolean{
                    if(!isUserGesture)return false
                    val child=add(Session(start="https://chatgpt.com/"),false)?:return false
                    (resultMsg.obj as WebView.WebViewTransport).webView=child.web;resultMsg.sendToTarget();return true
                }
                override fun onCloseWindow(window:WebView){remove(this@BrowserWindow)}
                override fun onPermissionRequest(request:PermissionRequest){request.deny()}
                override fun onGeolocationPermissionsShowPrompt(origin:String,callback:GeolocationPermissions.Callback){callback.invoke(origin,false,false)}
                override fun onShowFileChooser(view:WebView,filePathCallback:ValueCallback<Array<Uri>>,params:FileChooserParams):Boolean {
                    Picker.complete(null);Picker.callback=filePathCallback
                    val old=s.mode;pickerOpen=true;change(Mode.MINI)
                    Picker.finished={pickerOpen=false;if(attached)change(old)}
                    runCatching{startActivity(Intent(this@BrowserService,PickerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        .putExtra("types",params.acceptTypes).putExtra("multiple",params.mode==FileChooserParams.MODE_OPEN_MULTIPLE))}
                        .onFailure{Picker.complete(null)}
                    return true
                }
            }
            v.setDownloadListener{url,ua,disp,mime,_->
                val u=Uri.parse(url);val origin=Uri.parse(v.url?:"")
                val same=u.scheme=="https"&&u.host==origin.host&&u.port==origin.port
                if(supportedBridge(origin)&&(same||u.scheme=="blob"||u.scheme=="data")&&WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)){
                    downloadAllowedUntil=SystemClock.elapsedRealtime()+15000L
                    val name=URLUtil.guessFileName(if(u.scheme=="blob"||u.scheme=="data")"download" else url,disp,mime)
                    v.evaluateJavascript("window.__floatingDownload && window.__floatingDownload("+JSONObject.quote(url)+","+JSONObject.quote(name)+")",null)
                }else downloads.http(url,ua,disp,mime)
            }
            v.setOnTouchListener{_,event->if(event.action==MotionEvent.ACTION_DOWN){lastGesture=SystemClock.elapsedRealtime();if(!focused)focus(this)};false}
        }
        private fun applyDesktop(v:WebView){
            val default=WebSettings.getDefaultUserAgent(this@BrowserService)
            // Desktop layout is a presentation preference, not a Google sign-in workaround.
            v.settings.userAgentString=if(s.desktop){
                val version=Regex("Chrome/([0-9.]+)").find(default)?.groupValues?.get(1)
                if(version==null)default else "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/"+version+" Safari/537.36"
            }else default
        }
        fun setFocus(value:Boolean){
            val next=value&&s.mode!=Mode.MINI
            if(focused==next)return
            focused=next
            lp.flags=if(focused)lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv() else lp.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            if(!focused){
                root.removeCallbacks(imeSample);root.removeCallbacks(imeCommit)
                imeScheduled=false;pendingIme=0;keyboard=0;web.clearFocus()
            }
            layout()
            if(focused){root.requestApplyInsets();scheduleIme()}
        }
        fun change(mode:Mode,requestFocus:Boolean=true){
            if(mode==s.mode)return
            root.removeCallbacks(miniFrame);miniFrameScheduled=false;miniActive=false;pendingExpand=false
            if(mode==Mode.MINI){menuOpen=false;showManager(false);wasMode=s.mode;s.restoreMode=wasMode; if(focused)(overlayContext.getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(root.windowToken,0)}
            s.mode=mode
            if(mode==Mode.MINI||!requestFocus)setFocus(false)else focus(this)
            layout();BrowserState.store(this@BrowserService)
        }
        fun layout(){
            val b=bounds();val w=b.width().coerceAtLeast(1);val h=b.height().coerceAtLeast(1)
            baseW=(w*s.width).roundToInt().coerceIn(dp(240).coerceAtMost(w),w)
            baseH=(h*s.height).roundToInt().coerceIn(dp(220).coerceAtMost(h),h)
            val mini=dp(AppearanceSettings.value.miniSize).coerceAtMost(minOf(w,h));val mode=s.mode
            lp.alpha=if(mode==Mode.MINI)AppearanceSettings.value.miniOpacity else 1f
            val availH=(h-keyboard).coerceAtLeast(1)
            val ww=when(mode){Mode.MINI->mini;Mode.FULL->w;else->baseW}
            val hh=when(mode){Mode.MINI->mini;Mode.FULL->availH;else->baseH.coerceAtMost(availH)}
            val xy=when(mode){Mode.MINI->s.mini.resolve(w,h,ww,hh);Mode.FULL->0 to 0;Mode.FLOAT->s.floating.resolve(w,h,baseW,baseH)}
            lastX=xy.first;lastY=xy.second
            lp.width=ww;lp.height=hh;lp.x=b.left+lastX;lp.y=b.top+lastY.coerceIn(0,(if(mode==Mode.MINI)h-hh else availH-hh).coerceAtLeast(0))
            val miniW=if(wasMode==Mode.FULL)w else baseW
            val miniH=if(wasMode==Mode.FULL)h else baseH
            val cw=if(mode==Mode.MINI)miniW else ww
            val ch=if(mode==Mode.MINI)miniH else hh
            val cp=content.layoutParams
            if(cp.width!=cw||cp.height!=ch)content.layoutParams=FrameLayout.LayoutParams(cw,ch)
            // Retain the existing viewport and show a small live area behind the status badge.
            content.translationY=if(mode==Mode.MINI&&!bottomBar)-chrome.height.toFloat() else 0f
            content.alpha=if(mode==Mode.MINI)1f else s.opacity
            content.importantForAccessibility=if(mode==Mode.MINI)View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            bubble.visibility=if(mode==Mode.MINI)View.VISIBLE else View.GONE
            updateWindow()
        }
        private fun updateWindow(){
            if(!attached)return
            val next=intArrayOf(lp.x,lp.y,lp.width,lp.height,lp.flags,lp.alpha.toBits())
            if(lastWindow.contentEquals(next))return
            runCatching{wm.updateViewLayout(root,lp);lastWindow=next}
        }
        private fun flushMini(){
            if(!attached||s.mode!=Mode.MINI)return
            lp.x=miniTargetX;lp.y=miniTargetY
            lastX=lp.x-miniBounds.left;lastY=lp.y-miniBounds.top
            updateWindow()
        }
        private fun miniTouch(e:MotionEvent):Boolean {
            when(e.actionMasked){
                MotionEvent.ACTION_DOWN->{
                    miniActive=true;miniMoved=false;miniPointer=e.getPointerId(0)
                    miniDownX=e.rawX;miniDownY=e.rawY;miniStartX=lp.x;miniStartY=lp.y
                    miniTargetX=lp.x;miniTargetY=lp.y;miniBounds=bounds()
                }
                MotionEvent.ACTION_MOVE->{
                    if(!miniActive||e.getPointerId(0)!=miniPointer)return true
                    val dx=e.rawX-miniDownX;val dy=e.rawY-miniDownY
                    val slop=ViewConfiguration.get(overlayContext).scaledTouchSlop
                    if(!miniMoved&&dx*dx+dy*dy<slop.toFloat()*slop)return true
                    miniMoved=true
                    val pos=clampedDrag(miniStartX,miniStartY,dx,dy,miniBounds.left,miniBounds.top,miniBounds.right,miniBounds.bottom,lp.width,lp.height)
                    miniTargetX=pos.first;miniTargetY=pos.second
                    if(!miniFrameScheduled){miniFrameScheduled=true;root.postOnAnimation(miniFrame)}
                }
                MotionEvent.ACTION_UP,MotionEvent.ACTION_CANCEL->{
                    if(!miniActive)return true
                    root.removeCallbacks(miniFrame);miniFrameScheduled=false
                    if(miniMoved){
                        flushMini()
                        s.mini=Position.from(lastX,lastY,miniBounds.width(),miniBounds.height(),lp.width,lp.height)
                        BrowserState.store(this@BrowserService)
                    }
                    val expand=pendingExpand&&s.phase==Phase.READY&&AutomationSettings.value.expandOnReady&&Picker.callback==null
                    miniActive=false;pendingExpand=false
                    if(!miniMoved&&e.actionMasked==MotionEvent.ACTION_UP)change(wasMode)
                    else if(expand)change(wasMode,requestFocus=false)
                }
            }
            return true
        }
        private fun dragStart(){dragX=0f;dragY=0f}
        private fun drag(dx:Float,dy:Float){
            if(s.mode==Mode.FULL||keyboard>0)return
            dragX+=dx;dragY+=dy;val ix=dragX.toInt();val iy=dragY.toInt();dragX-=ix;dragY-=iy
            val b=bounds();val p=Position.from(lastX+ix,lastY+iy,b.width(),b.height(),lp.width,lp.height)
            if(s.mode==Mode.MINI)s.mini=p else s.floating=p
            layout()
        }
        fun dispose(){root.removeCallbacks(phasePoll);root.removeCallbacks(imeSample);root.removeCallbacks(imeCommit);root.removeCallbacks(miniFrame);downloads.close();if(attached)runCatching{wm.removeViewImmediate(root)};attached=false
            chrome.disposeComposition();bubble.disposeComposition();manager.disposeComposition();content.removeView(web);web.destroy();owner.dispose()}
        @Composable private fun Mini(){
            val color=phaseColor(s.phase)
            Box(Modifier.fillMaxSize().background(Panel.copy(alpha=.91f),RoundedCornerShape(20.dp)).border(2.dp,color,RoundedCornerShape(20.dp))
                .clickable{change(wasMode)},contentAlignment=Alignment.Center){
                Column(horizontalAlignment=Alignment.CenterHorizontally){
                    Text(when(s.phase){Phase.BUSY->"…";Phase.READY->"✓";Phase.ERROR->"×";Phase.ACTION->"!";else->"◈"},fontSize=26.sp,color=color,fontWeight=FontWeight.Bold)
                    Text(miniTitle(s.title),Modifier.fillMaxWidth().padding(horizontal=5.dp),
                        fontSize=if(AppearanceSettings.value.miniSize>=90)12.sp else 9.sp,
                        lineHeight=if(AppearanceSettings.value.miniSize>=90)13.sp else 10.sp,
                        maxLines=2,overflow=TextOverflow.Ellipsis,textAlign=TextAlign.Center,color=Color(0xFFE1E2E7))
                }
            }
        }
        @Composable private fun Toolbar(){
            var address by remember(s.url){mutableStateOf(s.url)}
             Column(Modifier.fillMaxWidth().background(Panel).padding(horizontal=8.dp,vertical=4.dp)){
                Row(verticalAlignment=Alignment.CenterVertically){
                    Box(Modifier.size(8.dp).background(phaseColor(s.phase),RoundedCornerShape(4.dp)))
                    Spacer(Modifier.width(7.dp))
                    Text(s.title,Modifier.weight(1f).pointerInput(Unit){detectDragGestures(onDragStart={dragStart()},onDragEnd={BrowserState.store(this@BrowserService)}){c,a->c.consume();drag(a.x,a.y)}},maxLines=1,fontSize=13.sp,fontWeight=FontWeight.Medium)
                    if(s.mode==Mode.FLOAT)Box(Modifier.size(28.dp).pointerInput(Unit){
                        detectDragGestures(onDragEnd={BrowserState.store(this@BrowserService)}){c,a->
                            c.consume()
                            val b=bounds()
                            s.width=(s.width+a.x/b.width().coerceAtLeast(1)).coerceIn(.65f,1f)
                            s.height=(s.height+a.y/b.height().coerceAtLeast(1)).coerceIn(.35f,1f)
                            layout()
                        }
                    },contentAlignment=Alignment.Center){Text("⤢",fontSize=17.sp,color=Accent)}
                    Tool("▤"){showManager(!managerOpen)}
                    Tool("−"){change(Mode.MINI)}
                    Tool(if(s.mode==Mode.FULL)"↙" else "↗"){change(if(s.mode==Mode.FULL)Mode.FLOAT else Mode.FULL)}
                    Tool("×"){remove(this@BrowserWindow)}
                }
                Row(verticalAlignment=Alignment.CenterVertically){
                    Tool("‹"){if(web.canGoBack())web.goBack()}
                    OutlinedTextField(address,{address=it},singleLine=true,textStyle=MaterialTheme.typography.bodySmall,modifier=Modifier.weight(1f).heightIn(min=48.dp),
                        keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(imeAction=androidx.compose.ui.text.input.ImeAction.Go),
                        keyboardActions=androidx.compose.foundation.text.KeyboardActions(onGo={web.loadUrl(normalizeUrl(address));web.requestFocus()}))
                    Tool("↻"){if(s.error.isNotEmpty())web.loadUrl(normalizeUrl(s.url)) else web.reload()}
                    Box{Tool("⋯"){menuOpen=true};DropdownMenu(expanded=menuOpen,onDismissRequest={menuOpen=false}){
                        DropdownMenuItem(text={Text("Dışarı dokununca küçült")},trailingIcon={Text(if(AutomationSettings.value.minimizeOutside)"✓" else "○",color=Accent)},onClick={
                            val a=AutomationSettings.value;AutomationSettings.save(this@BrowserService,a.copy(minimizeOutside=!a.minimizeOutside));menuOpen=false
                        })
                        DropdownMenuItem(text={Text("Yanıt bitince genişlet")},trailingIcon={Text(if(AutomationSettings.value.expandOnReady)"✓" else "○",color=Accent)},onClick={
                            val a=AutomationSettings.value;AutomationSettings.save(this@BrowserService,a.copy(expandOnReady=!a.expandOnReady));menuOpen=false
                        })
                        HorizontalDivider()
                        DropdownMenuItem(text={Text("Yeni pencere")},onClick={menuOpen=false;add(Session())})
                        DropdownMenuItem(text={Text("Masaüstü: "+if(s.desktop)"açık" else "kapalı")},onClick={menuOpen=false;s.desktop=!s.desktop;applyDesktop(web);web.reload();BrowserState.store(this@BrowserService)})
                        DropdownMenuItem(text={Text("Yakınlaştırma +")},onClick={s.zoom=(s.zoom+10).coerceAtMost(180);web.settings.textZoom=s.zoom;BrowserState.store(this@BrowserService)})
                        DropdownMenuItem(text={Text("Yakınlaştırma −")},onClick={s.zoom=(s.zoom-10).coerceAtLeast(50);web.settings.textZoom=s.zoom;BrowserState.store(this@BrowserService)})
                        DropdownMenuItem(text={Text("Boyut +")},onClick={s.width=(s.width+.05f).coerceAtMost(1f);s.height=(s.height+.08f).coerceAtMost(.95f);layout();BrowserState.store(this@BrowserService)})
                        DropdownMenuItem(text={Text("Boyut −")},onClick={s.width=(s.width-.05f).coerceAtLeast(.65f);s.height=(s.height-.08f).coerceAtLeast(.35f);layout();BrowserState.store(this@BrowserService)})
                        DropdownMenuItem(text={Text("Şeffaflık")},onClick={s.opacity=if(s.opacity>.7f).55f else 1f;layout();BrowserState.store(this@BrowserService)})
                        DropdownMenuItem(text={Text("Oturumlar ve ayarlar")},onClick={menuOpen=false;showManager(true)})
                    }}
                }
                if(s.progress in 1..99)LinearProgressIndicator(progress={s.progress/100f},modifier=Modifier.fillMaxWidth().height(2.dp))
                if(s.error.isNotBlank())Text(s.error,color=phaseColor(Phase.ERROR),fontSize=10.sp,maxLines=2)
            }
        }
        @Composable private fun ManagerPanel(){
            Surface(color=Ink,modifier=Modifier.fillMaxSize()){
                Column(Modifier.fillMaxSize().padding(12.dp)){
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        Column(Modifier.weight(1f)){
                            Text("Çalışma alanı",fontSize=18.sp,fontWeight=FontWeight.SemiBold)
                            Text("${BrowserState.sessions.size} açık pencere",fontSize=11.sp,color=Color(0xFF9C9FA8))
                        }
                        TextButton(onClick={showManager(false)}){Text("Bitti")}
                    }
                    var tab by remember{mutableIntStateOf(0)}
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        FilterChip(selected=tab==0,onClick={tab=0},label={Text("Oturumlar")})
                        FilterChip(selected=tab==1,onClick={tab=1},label={Text("Ayarlar")})
                    }
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(7.dp)){
                        if(tab==0){
                            Button(onClick={if(windows.size<8){showManager(false);change(Mode.MINI);add(Session())}
                                else Toast.makeText(this@BrowserService,"En fazla 8 canlı pencere",Toast.LENGTH_SHORT).show()},modifier=Modifier.fillMaxWidth()){Text("+ Yeni ChatGPT penceresi")}
                            BrowserState.sessions.toList().forEach{session->
                                Surface(shape=RoundedCornerShape(12.dp),color=Panel){
                                    Row(Modifier.fillMaxWidth().padding(8.dp),verticalAlignment=Alignment.CenterVertically){
                                        Box(Modifier.size(9.dp).background(phaseColor(session.phase),RoundedCornerShape(5.dp)))
                                        Column(Modifier.weight(1f).clickable{selectWindow(session.id)}.padding(8.dp)){
                                            Text(miniTitle(session.title),maxLines=2,overflow=TextOverflow.Ellipsis,fontSize=13.sp)
                                            Text(session.phase.label,color=phaseColor(session.phase),fontSize=11.sp)
                                        }
                                        if(session.id==s.id)Text("Bu",fontSize=10.sp,color=Accent)
                                        TextButton(onClick={windows[session.id]?.let{remove(it)}}){Text("×")}
                                    }
                                }
                            }
                        }else{
                            val a=AutomationSettings.value
                            AutomationToggle("Dışarı dokununca küçült","Kayıtlı mini konumu.",a.minimizeOutside){
                                AutomationSettings.save(this@BrowserService,AutomationSettings.value.copy(minimizeOutside=it))
                            }
                            AutomationToggle("Yanıt bitince genişlet","ChatGPT tamamlandığında.",a.expandOnReady){
                                AutomationSettings.save(this@BrowserService,AutomationSettings.value.copy(expandOnReady=it))
                            }
                            AppearanceControls(this@BrowserService)
                        }
                    }
                }
            }
        }
        @Composable private fun Tool(symbol:String,action:()->Unit){
            Box(Modifier.size(38.dp).clickable(onClick=action),contentAlignment=Alignment.Center){Text(symbol,fontSize=22.sp,color=Accent)}
        }
    }
}
