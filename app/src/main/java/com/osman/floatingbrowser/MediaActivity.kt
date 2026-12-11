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
                if(!cur.moveToFirst())return Resolved(null,type,"Dosya bulunamadı")
                val status=cur.getInt(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                if(status==DownloadManager.STATUS_SUCCESSFUL){
                    val uri=dm.getUriForDownloadedFile(e.dm)
                    val mime=MediaType.resolve(e.name,dm.getMimeTypeForDownloadedFile(e.dm)?:e.mime)
                    Resolved(uri,mime,if(mime==null)"Medya değil" else if(uri==null)"Dosya bulunamadı" else "Hazır")
                }else Resolved(null,type,if(status==DownloadManager.STATUS_FAILED)"İndirme başarısız" else "İndiriliyor…")
            }?:Resolved(null,type,"Dosya bulunamadı")
        }.getOrDefault(Resolved(null,type,"Dosya bulunamadı"))
        val u=e.uri?.let{Uri.parse(it)}
        return Resolved(u,type,if(u!=null&&type!=null)"Hazır" else "Dosya bulunamadı")
    }
    fun open(c:Context,id:String?=null){
        runCatching{
            c.startActivity(Intent(c,MediaActivity::class.java).putExtra("entry",id).addFlags(if(c is Activity)0 else Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure{Toast.makeText(c,"Medya penceresi açılamadı.",Toast.LENGTH_SHORT).show()}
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
    private var savedPosition=0
    private var wasPlaying=false
    private val refresh=object:Runnable{override fun run(){if(resumed&&listing){renderRows();main.postDelayed(this,2000)}}}
    private fun dp(n:Int)=(n*resources.displayMetrics.density).toInt()
    private fun label(text:String,size:Float=16f)=TextView(this).apply{this.text=text;textSize=size;setTextColor(Color.WHITE);setPadding(dp(10),dp(8),dp(10),dp(8))}
    private fun button(text:String,action:()->Unit)=Button(this).apply{this.text=text;isAllCaps=false;setOnClickListener{action()}}
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        root=LinearLayout(this).apply{
            orientation=LinearLayout.VERTICAL;setBackgroundColor(0xFF15171B.toInt())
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
        movieView?.stop();movieView=null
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
        header("Medya ve ekler"){finish()}
        root.addView(button("Dosyalardan aç"){
            val intent=Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                .putExtra(Intent.EXTRA_MIME_TYPES,arrayOf("image/*","audio/*","video/*"))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            runCatching{startActivityForResult(intent,71)}.onFailure{Toast.makeText(this,"Dosya seçici açılamadı.",Toast.LENGTH_SHORT).show()}
        })
        root.addView(label("Son indirilen medya",13f))
        val column=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL};rows=column
        val scroll=ScrollView(this).apply{addView(column)}
        root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f));renderRows()
        main.removeCallbacks(refresh);if(resumed)main.postDelayed(refresh,2000)
    }
    private fun renderRows(){
        val items=MediaHistory.entries(this).map{it to MediaHistory.resolve(this,it)}
            .filter{it.second.mime!=null}
        val signature=items.joinToString("\n"){it.first.id+it.second.state}
        if(signature==listSignature&&rows?.childCount!=0)return
        listSignature=signature
        val column=rows?:return;column.removeAllViews()
        if(items.isEmpty())column.addView(label("Henüz medya kaydı yok. İndirdiğin dosyalar burada görünecek.",14f))
        for((entry,r) in items){
            val row=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
            val open=button(entry.name+"\n"+r.state){if(r.uri!=null&&r.mime!=null)showMedia(entry.name,r.uri,r.mime)}
            open.isEnabled=r.uri!=null&&r.mime!=null
            row.addView(open,LinearLayout.LayoutParams(0,-2,1f))
            row.addView(button("×"){MediaHistory.remove(this,entry.id);listSignature="";renderRows()},LinearLayout.LayoutParams(dp(52),-2))
            column.addView(row,LinearLayout.LayoutParams(-1,-2))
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
        if(mime==null)Toast.makeText(this,"Bu medya türü desteklenmiyor.",Toast.LENGTH_LONG).show() else showMedia(name,uri,mime)
    }
    private fun showMedia(name:String,uri:Uri,mime:String){
        clearPlayer();listing=false;main.removeCallbacks(refresh)
        header(name){showList()}
        if(mime.startsWith("image/"))showImage(uri,mime)
        else if(mime.startsWith("video/")||mime.startsWith("audio/"))showPlayback(uri,mime)
        else root.addView(label("Desteklenmeyen medya."))
    }
    private fun showPlayback(uri:Uri,mime:String){
        val v=VideoView(this);video=v
        val controls=MediaController(this)
        controls.setAnchorView(v);v.setMediaController(controls)
        val frame=FrameLayout(this).apply{setBackgroundColor(Color.BLACK);addView(v,FrameLayout.LayoutParams(-1,-1,Gravity.CENTER))}
        root.addView(frame,LinearLayout.LayoutParams(-1,0,1f))
        if(mime.startsWith("audio/"))root.addView(label("♪ Ses dosyası",15f))
        val toggle=button("Oynat / duraklat"){
            if(v.isPlaying)v.pause()else v.start();controls.show(5000)
        }
        root.addView(toggle)
        v.setOnPreparedListener{
            if(video===v){playing=true;if(resumed)v.start();controls.show(5000)}
        }
        v.setOnErrorListener{_,_,_->if(video===v){playing=false;Toast.makeText(this,"Medya açılamadı. Dosya veya cihaz codec'i desteklenmiyor.",Toast.LENGTH_LONG).show()};true}
        runCatching{v.setVideoURI(uri)}.onFailure{Toast.makeText(this,"Dosya okunamadı.",Toast.LENGTH_LONG).show()}
    }
    private fun showImage(uri:Uri,mime:String){
        val token=generation
        val loading=label("Görsel açılıyor…");root.addView(loading)
        val target=ImageView(this).apply{scaleType=ImageView.ScaleType.FIT_CENTER;adjustViewBounds=true}
        image=target
        root.addView(target,LinearLayout.LayoutParams(-1,0,1f))
        worker.execute{
            val result=runCatching<Any>{
                if(Build.VERSION.SDK_INT>=28){
                    val source=if(uri.scheme=="file")ImageDecoder.createSource(File(requireNotNull(uri.path)))else ImageDecoder.createSource(contentResolver,uri)
                    ImageDecoder.decodeDrawable(source){decoder,info,_->
                        val w=info.size.width;val h=info.size.height;val scale=minOf(1.0,2048.0/maxOf(w,h).coerceAtLeast(1))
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
                    var sample=1;while(maxOf(opts.outWidth,opts.outHeight)/sample>2048)sample*=2
                    val bitmap=contentResolver.openInputStream(uri)?.use{BitmapFactory.decodeStream(it,null,BitmapFactory.Options().apply{inSampleSize=sample})}?:error("image")
                    android.graphics.drawable.BitmapDrawable(resources,bitmap)
                }
            }
            main.post{
                if(token!=generation||isFinishing||isDestroyed)return@post
                root.removeView(loading)
                result.onSuccess{decoded->
                    when(decoded){
                        is Drawable->{target.setImageDrawable(decoded);if(resumed)(decoded as? Animatable)?.start()}
                        is Movie->{
                            root.removeView(target);image=null
                            val gif=LegacyGif(this,decoded);movieView=gif;root.addView(gif,LinearLayout.LayoutParams(-1,0,1f));if(resumed)gif.start()
                        }
                    }
                }.onFailure{root.addView(label("Görsel okunamadı veya desteklenmiyor.",14f))}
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
