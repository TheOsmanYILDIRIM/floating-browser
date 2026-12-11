package com.osman.floatingbrowser

import android.app.DownloadManager
import android.content.Context
import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.URLUtil
import java.io.File
import java.io.OutputStream
import android.util.Base64
import org.json.JSONObject

class Downloads(private val c:Context, private val fail:(String)->Unit,private val preview:(String)->Unit={}) {
    private data class Transfer(val uri:Uri?,val file:File?,var output:OutputStream,val name:String,var mime:String,val preview:Boolean,var count:Long=0,var lastActivity:Long=android.os.SystemClock.elapsedRealtime())
    private val active=HashMap<String,Transfer>()
    private val io=java.util.concurrent.Executors.newSingleThreadExecutor()
    private val main=android.os.Handler(android.os.Looper.getMainLooper())
    private val watchdog=java.util.concurrent.Executors.newSingleThreadScheduledExecutor()
    init{
        watchdog.scheduleWithFixedDelay({
            if(!io.isShutdown)runCatching{io.execute{
                val now=android.os.SystemClock.elapsedRealtime()
                active.filterValues{now-it.lastActivity>10*60*1000L}.keys.toList().forEach{id->
                    cancel(id);main.post{fail("İndirme: 10 dakika boyunca veri gelmedi.")}
                }
            }}
        },60,60,java.util.concurrent.TimeUnit.SECONDS)
    }
    fun messageAsync(o:JSONObject,reply:(Boolean)->Unit) {
        if(io.isShutdown){reply(false);return}
        runCatching{io.execute{val ok=message(o);main.post{runCatching{reply(ok)}}}}.onFailure{reply(false)}
    }
    fun http(url:String,ua:String?,disposition:String?,mime:String?) {
        runCatching {
            val u=Uri.parse(url);require(u.scheme=="https"&&u.host!=null)
            val name=safe(URLUtil.guessFileName(url,disposition,mime))
            val r=DownloadManager.Request(u).setTitle(name).setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS,name)
            if(!mime.isNullOrBlank())r.setMimeType(mime)
            // DownloadManager is used only for ordinary public URLs. Authenticated page downloads
            // are performed within the source webpage and streamed through the scoped bridge.
            if(!ua.isNullOrBlank())r.addRequestHeader("User-Agent",ua)
            val id=(c.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(r)
            MediaHistory.add(c,name,mime.orEmpty(),null,id)
        }.onFailure{fail("İndirme başlatılamadı: "+it.message)}
    }
    private fun safe(name:String)=name.replace(Regex("[^\\p{L}\\p{N}._() -]"),"_").trim('.',' ').take(120).ifBlank{"download.bin"}
    private fun message(o:JSONObject):Boolean {
        val id=o.optString("id");if(!id.matches(Regex("[a-zA-Z0-9-]{1,80}")))return false
        return runCatching {
            when(o.getString("kind")) {
                "begin" -> {
                    require(active.size<4&&!active.containsKey(id))
                    val name=safe(o.optString("name","download.bin"));val mime=o.optString("mime","application/octet-stream").take(120)
                    if(Build.VERSION.SDK_INT>=29){
                        val uri=c.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,ContentValues().apply{
                            put(MediaStore.Downloads.DISPLAY_NAME,name);put(MediaStore.Downloads.MIME_TYPE,mime)
                            put(MediaStore.Downloads.RELATIVE_PATH,Environment.DIRECTORY_DOWNLOADS);put(MediaStore.Downloads.IS_PENDING,1)
                        })?:error("Dosya oluşturulamadı")
                        val out=try{c.contentResolver.openOutputStream(uri)?.buffered(256*1024)?:error("Dosya açılamadı")}
                            catch(e:Exception){c.contentResolver.delete(uri,null,null);throw e}
                        active[id]=Transfer(uri,null,out,name,mime,o.optBoolean("preview"))
                    } else {
                        val folder=Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);folder.mkdirs()
                        var f=File(folder,name);var n=1;while(f.exists()){f=File(folder,"${n++}_"+name)}
                        active[id]=Transfer(null,f,f.outputStream().buffered(256*1024),f.name,mime,o.optBoolean("preview"))
                    }
                }
                "meta" -> {
                    val t=active[id]?:error("Geçersiz aktarım")
                    val mime=o.optString("mime").substringBefore(';').trim().take(120)
                    if(mime.matches(Regex("[a-zA-Z0-9.+_-]+/[a-zA-Z0-9.+_-]+"))){
                        t.mime=mime
                        t.uri?.let{c.contentResolver.update(it,ContentValues().apply{put(MediaStore.Downloads.MIME_TYPE,mime)},null,null)}
                    }
                    t.lastActivity=android.os.SystemClock.elapsedRealtime()
                }
                "restart" -> {
                    val t=active[id]?:error("Geçersiz aktarım")
                    t.output.close()
                    t.output=(if(t.uri!=null)c.contentResolver.openOutputStream(t.uri,"wt")?:error("Dosya açılamadı")
                        else t.file!!.outputStream()).buffered(256*1024)
                    t.count=0;t.lastActivity=android.os.SystemClock.elapsedRealtime()
                }
                "chunk" -> {
                    val t=active[id]?:error("Geçersiz aktarım")
                    val b=o.getString("data");require(b.length<=DownloadProtocol.MAX_BASE64){"Parça çok büyük"}
                    val data=Base64.decode(b,Base64.DEFAULT)
                    require(DownloadProtocol.validChunk(t.count,o.optLong("offset",-1),data.size)){"Dosya parça sırası geçersiz"}
                    t.output.write(data);t.count+=data.size;t.lastActivity=android.os.SystemClock.elapsedRealtime()
                }
                "end" -> {
                    val t=active[id]?:error("Geçersiz aktarım")
                    require(DownloadProtocol.complete(t.count,o.optLong("total",-1),o.optLong("expected",-1))){"Dosya boyutu uyuşmuyor"}
                    t.output.close()
                    t.uri?.let{require(c.contentResolver.update(it,ContentValues().apply{put(MediaStore.Downloads.IS_PENDING,0)},null,null)>0){"Dosya yayınlanamadı"}}
                    active.remove(id)
                    val uri=t.uri?:Uri.fromFile(t.file!!)
                    main.post{
                        val item=MediaHistory.add(c,t.name,t.mime,uri,null)
                        if(t.preview&&item!=null)preview(item)
                        else android.widget.Toast.makeText(c,"Dosya kaydedildi",android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
                "abort" -> {
                    val existed=active.containsKey(id);cancel(id)
                    if(existed||o.optString("reason")!="transfer rejected")
                        main.post{fail("İndirme: "+DownloadProtocol.errorLabel(o.optString("reason")))}
                }
                else -> error("Bilinmeyen aktarım")
            }
            true
        }.getOrElse{cancel(id);main.post{fail("Dosya kaydedilemedi: "+it.message)};false}
    }
    private fun cancel(id:String){active.remove(id)?.let{t->runCatching{t.output.close()};t.uri?.let{runCatching{c.contentResolver.delete(it,null,null)}};t.file?.delete()}}
    fun cancelAll(){if(!io.isShutdown)io.execute{active.keys.toList().forEach(::cancel)}}
    fun close(){watchdog.shutdownNow();cancelAll();io.shutdown()}
}

object DownloadProtocol {
    const val CHUNK_BYTES=192*1024
    const val MAX_BASE64=CHUNK_BYTES*4/3
    fun validChunk(count:Long,offset:Long,size:Int)=count>=0&&offset==count&&size in 1..CHUNK_BYTES&&count<=Long.MAX_VALUE-size
    fun complete(count:Long,total:Long,expected:Long)=count>=0&&count==total&&(expected==-1L||expected==count)
    fun errorLabel(reason:String)=when{
        reason=="transfer timeout"->"Dosya aktarımında zaman aşımı."
        reason=="transfer rejected"->"Dosya yazma işlemi reddedildi."
        reason=="size mismatch"->"İndirilen veri eksik."
        reason=="cross-origin"->"Bu dosya adresine erişilemiyor."
        reason=="network"->"Ağ bağlantısı veya dosya bağlantısı kesildi."
        reason.matches(Regex("HTTP [1-5][0-9]{2}"))->reason
        else->"Dosya aktarımı tamamlanamadı."
    }
}
