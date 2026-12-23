package com.osman.floatingbrowser

import android.app.Activity
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Movie
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.graphics.drawable.GradientDrawable
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

object MediaType {
    private val types=mapOf("mp4" to "video/mp4","m4v" to "video/mp4","webm" to "video/webm","mov" to "video/quicktime",
        "mp3" to "audio/mpeg","wav" to "audio/wav","ogg" to "audio/ogg","m4a" to "audio/mp4","aac" to "audio/aac","flac" to "audio/flac",
        "png" to "image/png","jpg" to "image/jpeg","jpeg" to "image/jpeg","gif" to "image/gif","webp" to "image/webp","bmp" to "image/bmp","avif" to "image/avif")
    fun resolve(name:String,mime:String?):String?{
        val declared=mime.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)
        val ext=types[name.substringAfterLast('.', "").lowercase(Locale.ROOT)]
        if(declared.startsWith("image/")||declared.startsWith("audio/")||declared.startsWith("video/"))return declared
        return if(declared.isBlank()||declared=="application/octet-stream"||declared=="binary/octet-stream")ext else null
    }
}
object MediaHistory {
    data class Entry(val id:String,val name:String,val mime:String,val uri:String?,val dm:Long?)
    data class Resolved(val uri:Uri?,val mime:String?,val state:String)
    private fun prefs(c:Context)=c.getSharedPreferences("download_media",0)
    @Synchronized fun entries(c:Context):List<Entry> = runCatching{
        val a=JSONArray(prefs(c).getString("items","[]"))
        (0 until minOf(a.length(),100)).mapNotNull{i->
            val o=a.optJSONObject(i)?:return@mapNotNull null
            Entry(o.optString("id"),o.optString("name"),o.optString("mime"),
                o.optString("uri").takeIf{it.isNotBlank()},o.optLong("dm",-1).takeIf{it>=0})
        }
    }.getOrDefault(emptyList())
    private fun save(c:Context,items:List<Entry>){
        val a=JSONArray()
        items.take(100).forEach{e->a.put(JSONObject().put("id",e.id).put("name",e.name).put("mime",e.mime)
            .put("uri",e.uri.orEmpty()).put("dm",e.dm?:-1L))}
        prefs(c).edit().putString("items",a.toString()).apply()
    }
    @Synchronized fun add(c:Context,name:String,mime:String,uri:Uri?,dm:Long?):String?{
        if(uri==null&&dm==null)return null
        // Unknown types from DownloadManager can resolve to media after completion.
        if(dm==null&&MediaType.resolve(name,mime)==null)return null
        val id=UUID.randomUUID().toString()
        save(c,listOf(Entry(id,name.take(180),mime.take(120),uri?.toString(),dm))+entries(c))
        return id
    }
    @Synchronized fun remove(c:Context,id:String){save(c,entries(c).filterNot{it.id==id})}
    fun resolve(c:Context,e:Entry):Resolved{
        val dm=c.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val type=MediaType.resolve(e.name,e.mime)
        if(e.dm!=null)return runCatching{
            dm.query(DownloadManager.Query().setFilterById(e.dm))?.use{cur->
                if(!cur.moveToFirst())return Resolved(null,type,tr("Dosya bulunamadı","File not found"))
                val status=cur.getInt(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                if(status==DownloadManager.STATUS_SUCCESSFUL){
                    val uri=dm.getUriForDownloadedFile(e.dm)
                    val mime=MediaType.resolve(e.name,dm.getMimeTypeForDownloadedFile(e.dm)?:e.mime)
                    Resolved(uri,mime,if(mime==null)tr("Medya değil","Not media") else if(uri==null)tr("Dosya bulunamadı","File not found") else "Hazır")
                }else Resolved(null,type,if(status==DownloadManager.STATUS_FAILED)tr("İndirme başarısız","Download failed") else tr("İndiriliyor…","Downloading…"))
            }?:Resolved(null,type,tr("Dosya bulunamadı","File not found"))
        }.getOrDefault(Resolved(null,type,tr("Dosya bulunamadı","File not found")))
        val u=e.uri?.let{Uri.parse(it)}
        return Resolved(u,type,if(u!=null&&type!=null)"Hazır" else tr("Dosya bulunamadı","File not found"))
    }
    fun open(c:Context,id:String?=null){
        runCatching{
            c.startActivity(Intent(c,MediaActivity::class.java).putExtra("entry",id).addFlags(if(c is Activity)0 else Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure{Toast.makeText(c,tr("Medya penceresi açılamadı.","Could not open media window."),Toast.LENGTH_SHORT).show()}
    }
}

class MediaActivity:Activity(){
    private lateinit var root:LinearLayout
    private val main=Handler(Looper.getMainLooper())
    private val worker=Executors.newSingleThreadExecutor()
    private var image:ImageView?=null
    private var movieView:LegacyGif?=null
    private var video:VideoView?=null
    private var generation=0
    private var playing=false
    private var listing=true
    private var resumed=false
    private var rows:LinearLayout?=null
    private var listSignature=""
    private var mediaFilter="Tümü"
    private var zoomFrame:ZoomMediaFrame?=null
    private var savedPosition=0
    private var wasPlaying=false
    private val refresh=object:Runnable{override fun run(){if(resumed&&listing){renderRows();main.postDelayed(this,2000)}}}
    private fun dp(n:Int)=(n*resources.displayMetrics.density).toInt()
    private fun label(text:String,size:Float=16f)=TextView(this).apply{this.text=text;textSize=size;setTextColor(Color.WHITE);setPadding(dp(10),dp(8),dp(10),dp(8))}
    private fun rounded(color:Int,radius:Int=14)=GradientDrawable().apply{setColor(color);cornerRadius=dp(radius).toFloat()}
    private fun button(text:String,action:()->Unit)=Button(this).apply{
        this.text=text;isAllCaps=false;setTextColor(0xFFE9E5FF.toInt());textSize=14f
        background=rounded(0xFF292E40.toInt());setPadding(dp(12),dp(8),dp(12),dp(8));minHeight=dp(44)
        setOnClickListener{action()}
    }
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        root=LinearLayout(this).apply{
            orientation=LinearLayout.VERTICAL;setBackgroundColor(0xFF10121A.toInt())
            setPadding(dp(12),dp(8),dp(12),dp(8))
            setOnApplyWindowInsetsListener{v,insets->
                @Suppress("DEPRECATION")
                v.setPadding(dp(12)+insets.systemWindowInsetLeft,dp(8)+insets.systemWindowInsetTop,
                    dp(12)+insets.systemWindowInsetRight,dp(8)+insets.systemWindowInsetBottom)
                insets
            }
        }
        setContentView(root);root.requestApplyInsets()
        val id=intent.getStringExtra("entry")
        val entry=MediaHistory.entries(this).firstOrNull{it.id==id}
        if(entry!=null){val r=MediaHistory.resolve(this,entry);if(r.uri!=null&&r.mime!=null)showMedia(entry.name,r.uri,r.mime)else showList()}
        else showList()
    }
    private fun clearPlayer(){
        generation++
        image?.drawable?.let{(it as? Animatable)?.stop()};image?.setImageDrawable(null);image=null
        movieView?.stop();movieView=null;zoomFrame=null
        video?.stopPlayback();video=null
        playing=false;savedPosition=0;wasPlaying=false
        root.removeAllViews()
    }
    private fun header(title:String,back:()->Unit){
        val bar=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
        bar.addView(button("‹",back),LinearLayout.LayoutParams(dp(52),-2))
        bar.addView(label(title,16f),LinearLayout.LayoutParams(0,-2,1f))
        root.addView(bar,LinearLayout.LayoutParams(-1,-2))
    }
    private fun showList(){
        clearPlayer();listing=true;listSignature=""
        header(tr("Medya ve ekler","Media and attachments")){finish()}
        val filters=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
        val filterBar=HorizontalScrollView(this).apply{isHorizontalScrollBarEnabled=false;addView(filters)}
        root.addView(filterBar,LinearLayout.LayoutParams(-1,-2))
        fun updateFilters(){
            filters.removeAllViews()
            for(name in listOf("Tümü","Görseller","Videolar","Ses")){
                val chip=button(ui(name)){mediaFilter=name;listSignature="";updateFilters();renderRows()}
                if(name==mediaFilter)chip.background=rounded(0xFF6651B9.toInt())
                filters.addView(chip,LinearLayout.LayoutParams(-2,dp(44)).apply{marginEnd=dp(6)})
            }
        }
        updateFilters()
        root.addView(button(tr("Dosyalardan aç","Open from files")){
            val intent=Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                .putExtra(Intent.EXTRA_MIME_TYPES,arrayOf("image/*","audio/*","video/*"))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            runCatching{startActivityForResult(intent,71)}.onFailure{Toast.makeText(this,tr("Dosya seçici açılamadı.","Could not open file picker."),Toast.LENGTH_SHORT).show()}
        })
        root.addView(label(tr("Son indirilen medya","Recently downloaded media"),13f))
        val column=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL};rows=column
        val scroll=ScrollView(this).apply{addView(column)}
        root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f));renderRows()
        main.removeCallbacks(refresh);if(resumed)main.postDelayed(refresh,2000)
    }
    private fun renderRows(){
        val items=MediaHistory.entries(this).map{it to MediaHistory.resolve(this,it)}
            .filter{(_,r)->r.mime!=null&&when(mediaFilter){"Görseller"->r.mime.startsWith("image/");"Videolar"->r.mime.startsWith("video/");"Ses"->r.mime.startsWith("audio/");else->true}}
        val signature=mediaFilter+items.joinToString("\n"){it.first.id+it.second.state}
        if(signature==listSignature&&rows?.childCount!=0)return
        listSignature=signature
        val column=rows?:return;column.removeAllViews()
        if(items.isEmpty())column.addView(label(tr("Henüz medya kaydı yok. İndirdiğin dosyalar burada görünecek.","No media yet. Downloaded files appear here."),14f))
        for((entry,r) in items){
            val row=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL;background=rounded(0xFF1D2130.toInt());setPadding(dp(8),dp(6),dp(8),dp(6))}
            val icon=when{r.mime?.startsWith("image/")==true->"▧";r.mime?.startsWith("video/")==true->"▶";else->"♪"}
            row.addView(label(icon,22f).apply{setTextColor(0xFFB7A5FF.toInt())},LinearLayout.LayoutParams(dp(46),-2))
            val open=button(entry.name+"\n"+r.state){if(r.uri!=null&&r.mime!=null)showMedia(entry.name,r.uri,r.mime)}
            open.isEnabled=r.uri!=null&&r.mime!=null
            row.addView(open,LinearLayout.LayoutParams(0,-2,1f))
            row.addView(button("×"){MediaHistory.remove(this,entry.id);listSignature="";renderRows()},LinearLayout.LayoutParams(dp(52),-2))
            column.addView(row,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(8)})
        }
    }
    @Deprecated("Activity result API")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode!=71||resultCode!=RESULT_OK)return
        val uri=data?.data?:return
        if(uri.scheme!="content")return
        val name=runCatching{contentResolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use{if(it.moveToFirst())it.getString(0)else null}}.getOrNull()?:"Medya"
        val mime=MediaType.resolve(name,contentResolver.getType(uri))
        if(mime==null)Toast.makeText(this,tr("Bu medya türü desteklenmiyor.","This media type is unsupported."),Toast.LENGTH_LONG).show() else showMedia(name,uri,mime)
    }
    private fun showMedia(name:String,uri:Uri,mime:String){
        clearPlayer();listing=false;main.removeCallbacks(refresh)
        header(name){showList()}
        if(mime.startsWith("image/"))showImage(uri,mime)
        else if(mime.startsWith("video/")||mime.startsWith("audio/"))showPlayback(uri,mime)
        else root.addView(label(tr("Desteklenmeyen medya.","Unsupported media.")))
    }
    private fun showPlayback(uri:Uri,mime:String){
        val v=VideoView(this);video=v
        val controls=MediaController(this)
        controls.setAnchorView(v);v.setMediaController(controls)
        val frame=FrameLayout(this).apply{setBackgroundColor(Color.BLACK);addView(v,FrameLayout.LayoutParams(-1,-1,Gravity.CENTER))}
        root.addView(frame,LinearLayout.LayoutParams(-1,0,1f))
        if(mime.startsWith("audio/"))root.addView(label(tr("♪ Ses dosyası","♪ Audio file"),15f))
        val toggle=button("Oynat / duraklat"){
            if(v.isPlaying)v.pause()else v.start();controls.show(5000)
        }
        root.addView(toggle)
        v.setOnPreparedListener{
            if(video===v){playing=true;if(resumed)v.start();controls.show(5000)}
        }
        v.setOnErrorListener{_,_,_->if(video===v){playing=false;Toast.makeText(this,tr("Medya açılamadı. Dosya veya cihaz codec'i desteklenmiyor.","Could not open media. File or device codec is unsupported."),Toast.LENGTH_LONG).show()};true}
        runCatching{v.setVideoURI(uri)}.onFailure{Toast.makeText(this,tr("Dosya okunamadı.","Could not read file."),Toast.LENGTH_LONG).show()}
    }
    private fun showImage(uri:Uri,mime:String){
        val token=generation
        val loading=label(tr("Görsel açılıyor…","Opening image…"));root.addView(loading)
        val target=ImageView(this).apply{scaleType=ImageView.ScaleType.FIT_CENTER}
        image=target
        val frame=ZoomMediaFrame(this);zoomFrame=frame
        frame.setContent(target,1,1)
        root.addView(frame,LinearLayout.LayoutParams(-1,0,1f))
        val controls=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
        controls.addView(button(tr("‹ Medya","‹ Media")){showList()},LinearLayout.LayoutParams(0,-2,1f))
        controls.addView(label(tr("İki parmakla büyüt","Pinch to zoom"),12f),LinearLayout.LayoutParams(0,-2,1.5f))
        controls.addView(button("1×"){frame.reset()},LinearLayout.LayoutParams(0,-2,.7f))
        root.addView(controls,LinearLayout.LayoutParams(-1,-2))
        worker.execute{
            val result=runCatching<Any>{
                if(Build.VERSION.SDK_INT>=28){
                    val source=if(uri.scheme=="file")ImageDecoder.createSource(File(requireNotNull(uri.path)))else ImageDecoder.createSource(contentResolver,uri)
                    ImageDecoder.decodeDrawable(source){decoder,info,_->
                        val w=info.size.width;val h=info.size.height
                        val lowRam=(getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).isLowRamDevice
                        val maxSide=if(lowRam||info.isAnimated)2048.0 else 4096.0
                        val pixelBudget=if(lowRam||info.isAnimated)4_194_304.0 else 8_388_608.0
                        val scale=minOf(1.0,maxSide/maxOf(w,h).coerceAtLeast(1),kotlin.math.sqrt(pixelBudget/(w.toDouble()*h).coerceAtLeast(1.0)))
                        if(scale<1)decoder.setTargetSize((w*scale).toInt().coerceAtLeast(1),(h*scale).toInt().coerceAtLeast(1))
                    }
                }else if(mime=="image/gif"){
                    val bytes=contentResolver.openInputStream(uri)?.use{stream->
                        val out=java.io.ByteArrayOutputStream();val buffer=ByteArray(32768)
                        while(true){val n=stream.read(buffer);if(n<0)break;if(out.size()+n>24*1024*1024)error("GIF too large");out.write(buffer,0,n)}
                        out.toByteArray()
                    }?:error("stream")
                    Movie.decodeByteArray(bytes,0,bytes.size)?.takeIf{it.width().toLong()*it.height()<=4096L*4096}?:error("GIF")
                }else{
                    val opts=BitmapFactory.Options().apply{inJustDecodeBounds=true}
                    contentResolver.openInputStream(uri)?.use{BitmapFactory.decodeStream(it,null,opts)}
                    val lowRam=(getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).isLowRamDevice
                    val maxSide=if(lowRam)2048 else 4096
                    val pixels=if(lowRam)4_194_304L else 8_388_608L
                    var sample=1;while(maxOf(opts.outWidth,opts.outHeight)/sample>maxSide||(opts.outWidth.toLong()/sample)*(opts.outHeight.toLong()/sample)>pixels)sample*=2
                    val bitmap=contentResolver.openInputStream(uri)?.use{BitmapFactory.decodeStream(it,null,BitmapFactory.Options().apply{inSampleSize=sample})}?:error("image")
                    android.graphics.drawable.BitmapDrawable(resources,bitmap)
                }
            }
            main.post{
                if(token!=generation||isFinishing||isDestroyed)return@post
                root.removeView(loading)
                result.onSuccess{decoded->
                    when(decoded){
                        is Drawable->{
                            target.setImageDrawable(decoded);frame.setContentSize(decoded.intrinsicWidth,decoded.intrinsicHeight)
                            if(resumed)(decoded as? Animatable)?.start()
                        }
                        is Movie->{
                            image=null
                            val gif=LegacyGif(this,decoded);movieView=gif
                            frame.setContent(gif,decoded.width(),decoded.height());if(resumed)gif.start()
                        }
                    }
                }.onFailure{root.addView(label(tr("Görsel okunamadı veya desteklenmiyor.","Image cannot be read or is unsupported."),14f))}
            }
        }
    }
    override fun onResume(){
        super.onResume();resumed=true
        if(listing){main.removeCallbacks(refresh);main.post(refresh)}
        else{
            (image?.drawable as? Animatable)?.start();movieView?.start()
            video?.let{if(playing&&wasPlaying){it.seekTo(savedPosition);it.start()}else if(playing&&savedPosition==0)it.start()}
        }
    }
    override fun onPause(){
        resumed=false;main.removeCallbacks(refresh);(image?.drawable as? Animatable)?.stop();movieView?.stop()
        video?.let{savedPosition=it.currentPosition;wasPlaying=it.isPlaying;it.pause()}
        super.onPause()
    }
    @Deprecated("Platform back")
    override fun onBackPressed(){if(listing)super.onBackPressed()else showList()}
    override fun onDestroy(){main.removeCallbacksAndMessages(null);clearPlayer();worker.shutdownNow();super.onDestroy()}
    private class LegacyGif(c:Context,private val movie:Movie):View(c){
        private var started=0L;private var running=false
        fun start(){started=SystemClock.uptimeMillis();running=true;invalidate()}
        fun stop(){running=false}
        override fun onDraw(canvas:Canvas){
            super.onDraw(canvas)
            if(movie.width()<=0||movie.height()<=0)return
            val scale=minOf(width.toFloat()/movie.width(),height.toFloat()/movie.height())
            val duration=movie.duration().coerceAtLeast(100)
            if(running)movie.setTime(((SystemClock.uptimeMillis()-started)%duration).toInt())
            val save=canvas.save()
            canvas.translate((width-movie.width()*scale)/2,(height-movie.height()*scale)/2);canvas.scale(scale,scale)
            movie.draw(canvas,0f,0f);canvas.restoreToCount(save)
            if(running)postInvalidateDelayed(16)
        }
    }
}


/** Zooms the fitted media around the fingers, not the whole Activity. */
internal class ZoomMediaFrame(c:Context):FrameLayout(c){
    private var target:View?=null
    private var mediaWidth=1
    private var mediaHeight=1
    private var transform=MediaTransform()
    init{clipChildren=true;clipToPadding=true;setBackgroundColor(Color.BLACK);isClickable=true;contentDescription=tr("Görsel: iki parmakla yakınlaştır, çift dokunarak büyüt veya sıfırla","Image: pinch to zoom, double-tap to zoom or reset")}
    fun setContent(v:View,w:Int,h:Int){
        removeAllViews();target=v
        addView(v,LayoutParams(-1,-1,Gravity.CENTER))
        setContentSize(w,h)
    }
    fun setContentSize(w:Int,h:Int){mediaWidth=w.coerceAtLeast(1);mediaHeight=h.coerceAtLeast(1);reset()}
    fun reset(){transform=MediaTransform();applyTransform()}
    private fun bounded(next:MediaTransform)=next.bound(width.toFloat(),height.toFloat(),mediaWidth.toFloat(),mediaHeight.toFloat())
    private fun applyTransform(){
        transform=bounded(transform)
        target?.apply{
            pivotX=this.width/2f;pivotY=this.height/2f
            scaleX=transform.scale;scaleY=transform.scale
            translationX=transform.x;translationY=transform.y
        }
    }
    private fun zoom(factor:Float,x:Float,y:Float){
        transform=transform.zoom(factor,x-width/2f,y-height/2f)
        applyTransform()
    }
    private val pinch=ScaleGestureDetector(c,object:ScaleGestureDetector.SimpleOnScaleGestureListener(){
        override fun onScale(d:ScaleGestureDetector):Boolean{zoom(d.scaleFactor,d.focusX,d.focusY);return true}
    })
    private val gestures=GestureDetector(c,object:GestureDetector.SimpleOnGestureListener(){
        override fun onDown(e:MotionEvent)=true
        override fun onDoubleTap(e:MotionEvent):Boolean{
            if(transform.scale>1.01f)reset()else zoom(2.5f,e.x,e.y)
            return true
        }
        override fun onScroll(e1:MotionEvent?,e2:MotionEvent,distanceX:Float,distanceY:Float):Boolean{
            if(!pinch.isInProgress&&e2.pointerCount==1&&transform.scale>1f){
                transform=transform.copy(x=transform.x-distanceX,y=transform.y-distanceY);applyTransform()
            }
            return true
        }
    })
    override fun onInterceptTouchEvent(ev:MotionEvent)=true
    override fun onTouchEvent(event:MotionEvent):Boolean{
        pinch.onTouchEvent(event)
        if(!pinch.isInProgress&&event.pointerCount==1)gestures.onTouchEvent(event)
        return true
    }
    override fun onLayout(changed:Boolean,l:Int,t:Int,r:Int,b:Int){
        super.onLayout(changed,l,t,r,b);applyTransform()
    }
}
internal data class MediaTransform(val scale:Float=1f,val x:Float=0f,val y:Float=0f){
    fun zoom(factor:Float,focusX:Float,focusY:Float):MediaTransform{
        if(!factor.isFinite()||factor<=0f)return this
        val next=(scale*factor).coerceIn(1f,6f)
        val ratio=next/scale
        return MediaTransform(next,focusX-(focusX-x)*ratio,focusY-(focusY-y)*ratio)
    }
    fun bound(w:Float,h:Float,imageW:Float,imageH:Float):MediaTransform{
        if(w<=0f||h<=0f||imageW<=0f||imageH<=0f)return copy(x=0f,y=0f)
        val fit=minOf(w/imageW,h/imageH)
        val maxX=((imageW*fit*scale-w)/2).coerceAtLeast(0f)
        val maxY=((imageH*fit*scale-h)/2).coerceAtLeast(0f)
        return copy(x=x.coerceIn(-maxX,maxX),y=y.coerceIn(-maxY,maxY))
    }
}
