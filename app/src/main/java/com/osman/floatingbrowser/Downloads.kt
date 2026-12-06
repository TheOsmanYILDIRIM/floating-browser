package com.osman.floatingbrowser

import android.app.DownloadManager
import android.content.Context
import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.CookieManager
import android.webkit.URLUtil
import java.io.File
import java.io.OutputStream
import android.util.Base64
import org.json.JSONObject

class Downloads(private val c:Context, private val fail:(String)->Unit) {
    private data class Transfer(val uri:Uri?,val file:File?,val output:OutputStream,var count:Long=0)
    private val active=HashMap<String,Transfer>()
    private val io=java.util.concurrent.Executors.newSingleThreadExecutor()
    private val main=android.os.Handler(android.os.Looper.getMainLooper())
    fun messageAsync(o:JSONObject,reply:(Boolean)->Unit) {
        if(io.isShutdown){reply(false);return}
        io.execute{val ok=message(o);main.post{runCatching{reply(ok)}}}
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
            (c.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(r)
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
                        val out=c.contentResolver.openOutputStream(uri)?:run{c.contentResolver.delete(uri,null,null);error("Dosya açılamadı")}
                        active[id]=Transfer(uri,null,out)
                    } else {
                        val folder=Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);folder.mkdirs()
                        var f=File(folder,name);var n=1;while(f.exists()){f=File(folder,"${n++}_"+name)}
                        active[id]=Transfer(null,f,f.outputStream())
                    }
                }
                "chunk" -> {val t=active[id]?:error("Geçersiz aktarım");val b=o.getString("data");require(b.length<=100_000)
                    val data=Base64.decode(b,Base64.DEFAULT);t.count+=data.size;require(t.count<=512L*1024*1024);t.output.write(data)}
                "end" -> {val t=active[id]?:error("Geçersiz aktarım");t.output.close()
                    t.uri?.let{c.contentResolver.update(it,ContentValues().apply{put(MediaStore.Downloads.IS_PENDING,0)},null,null)}
                    active.remove(id);main.post{android.widget.Toast.makeText(c,"Dosya kaydedildi",android.widget.Toast.LENGTH_SHORT).show()}}
                "abort" -> {cancel(id);main.post{fail("Dosya aktarımı kesildi")}}
                else -> error("Bilinmeyen aktarım")
            }
            true
        }.getOrElse{cancel(id);main.post{fail("Dosya kaydedilemedi: "+it.message)};false}
    }
    private fun cancel(id:String){active.remove(id)?.let{t->runCatching{t.output.close()};t.uri?.let{runCatching{c.contentResolver.delete(it,null,null)}};t.file?.delete()}}
    fun cancelAll(){if(!io.isShutdown)io.execute{active.keys.toList().forEach(::cancel)}}
    fun close(){cancelAll();io.shutdown()}
}
