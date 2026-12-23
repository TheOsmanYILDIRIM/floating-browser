package com.osman.floatingbrowser

import android.app.DownloadManager
import android.content.Context
import android.content.ContentValues
import android.net.Uri
import android.net.TrafficStats
import android.os.Process
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.URLUtil
import java.io.File
import java.io.OutputStream
import android.util.Base64
import org.json.JSONObject

class Downloads(private val c:Context, private val fail:(String)->Unit,private val preview:(String)->Unit={},private val cancelWeb:(String)->Unit={}) {
    private data class Transfer(val uri:Uri?,val file:File?,var output:OutputStream,val name:String,var mime:String,val preview:Boolean,var count:Long=0,var lastActivity:Long=android.os.SystemClock.elapsedRealtime(),var expected:Long=-1,var lastReport:Long=0,
        val diag:DownloadDiagnostics=DownloadDiagnostics(),
        val startTime:Long=android.os.SystemClock.elapsedRealtime(),
        val uidStart:Long=TrafficStats.getUidRxBytes(Process.myUid()),
        val deviceStart:Long=TrafficStats.getTotalRxBytes(),
        var writtenTotal:Long=0)
    private val active=HashMap<String,Transfer>()
    private val scope=java.util.UUID.randomUUID().toString()
    private fun key(id:String)=scope+":"+id
    private fun state(id:String,phase:DownloadPhase,detail:String="",bytes:Long?=null,total:Long?=null,uri:Uri?=null,media:String?=null,diagnostic:String?=null){
        main.post{DownloadCenter.update(c,key(id),phase,detail,bytes,total,uri,media,diagnostic=diagnostic)}
    }
    private fun diagnostic(t:Transfer):String {
        val now=android.os.SystemClock.elapsedRealtime()
        return t.diag.describe(
            DownloadDiagnostics.delta(t.uidStart,TrafficStats.getUidRxBytes(Process.myUid())),
            DownloadDiagnostics.delta(t.deviceStart,TrafficStats.getTotalRxBytes()),
            t.count,t.writtenTotal,(now-t.startTime)/1000)
    }
    private fun observe(t:Transfer,o:JSONObject){
        t.diag.observe(o.optString("stage"),o.optLong("webBytes",-1),o.optLong("sentBytes",-1),
            o.optInt("requests",-1),o.optInt("httpStatus",-1),o.optString("previousFailure"),o.optString("source"))
    }
    private fun finish(id:String,phase:DownloadPhase,detail:String){
        val t=active[id]?:return
        val diag=diagnostic(t)
        cancel(id);state(id,phase,detail,t.count,t.expected,diagnostic=diag)
    }
    private fun userCancel(id:String){
        runCatching{cancelWeb(id)}
        if(!io.isShutdown)runCatching{io.execute{
            finish(id,DownloadPhase.CANCELLED,"Kullanıcı iptal etti")
        }}
    }
    private val io=java.util.concurrent.Executors.newSingleThreadExecutor()
    private val main=android.os.Handler(android.os.Looper.getMainLooper())
    private val watchdog=java.util.concurrent.Executors.newSingleThreadScheduledExecutor()
    init{
        watchdog.scheduleWithFixedDelay({
            if(!io.isShutdown)runCatching{io.execute{
                val now=android.os.SystemClock.elapsedRealtime()
                active.filterValues{now-it.lastActivity>10*60*1000L}.keys.toList().forEach{id->
                    finish(id,DownloadPhase.FAILED,"10 dakika boyunca veri gelmedi")
                }
            }}
        },60,60,java.util.concurrent.TimeUnit.SECONDS)
        // UID/device totals can advance even when fetch has not delivered a response to JS.
        // They are aggregate traffic estimates, not per-request byte counters.
        watchdog.scheduleWithFixedDelay({
            if(!io.isShutdown)runCatching{io.execute{
                active.forEach{(id,t)->
                    val snapshot=diagnostic(t)
                    main.post{DownloadCenter.diagnose(c,key(id),snapshot)}
                }
            }}
        },1,1,java.util.concurrent.TimeUnit.SECONDS)
    }
    fun messageAsync(o:JSONObject,binary:ByteArray?=null,reply:(Boolean)->Unit) {
        if(io.isShutdown){reply(false);return}
        val id=o.optString("id")
        if(!id.matches(Regex("[a-zA-Z0-9-]{1,80}"))){reply(false);return}
        if(o.optString("kind")=="begin"){
            if(!DownloadCenter.begin(c,key(id),safe(o.optString("name","download.bin")),o.optString("mime"),null){userCancel(id)}){
                reply(false);return
            }
        }
        runCatching{io.execute{val ok=message(o,binary);main.post{runCatching{reply(ok)}}}}.onFailure{
            DownloadCenter.update(c,key(id),DownloadPhase.FAILED,"İndirme servisi kapandı");reply(false)
        }
    }
    companion object {
        fun exportArchive(c:Context,file:File,title:String){
            val transfer=Downloads(c,{DownloadCenter.notice(c,"Sayfa dışa aktarma",it)})
            transfer.localArchive(file,DownloadProtocol.archiveName(title))
        }
    }
    // Local export uses the same verified pending-file protocol as browser downloads.
    // No WebView, network request or whole-file allocation.
    private fun localArchive(file:File,name:String){
        val id="archive-"+java.util.UUID.randomUUID().toString()
        val mime="multipart/related"
        val cancelled=java.util.concurrent.atomic.AtomicBoolean(false)
        if(!DownloadCenter.begin(c,key(id),name,mime,null){cancelled.set(true)}){close();return}
        runCatching{io.execute{
            try{
                if(cancelled.get()){state(id,DownloadPhase.CANCELLED,"İptal edildi");return@execute}
                val expected=file.length()
                require(file.isFile&&expected in 1..LibraryPolicy.MAX_ARCHIVE_BYTES){"Kayıtlı dosya geçersiz"}
                file.inputStream().use{input->
                    if(!message(JSONObject().put("kind","begin").put("id",id).put("name",name).put("mime",mime),null))return@execute
                    if(!message(JSONObject().put("kind","meta").put("id",id).put("mime",mime).put("expected",expected),null))return@execute
                    val buffer=ByteArray(256*1024)
                    var offset=0L
                    while(true){
                        if(cancelled.get()){finish(id,DownloadPhase.CANCELLED,"İptal edildi");return@execute}
                        val count=input.read(buffer);if(count<0)break
                        if(count==0)continue
                        val data=if(count==buffer.size)buffer else buffer.copyOf(count)
                        if(!message(JSONObject().put("kind","chunk").put("id",id).put("offset",offset),data))return@execute
                        offset+=count
                    }
                    if(cancelled.get()){finish(id,DownloadPhase.CANCELLED,"İptal edildi");return@execute}
                    message(JSONObject().put("kind","end").put("id",id).put("total",offset).put("expected",expected).put("source","local-archive"),null)
                }
            }catch(e:Exception){
                if(active.containsKey(id))finish(id,DownloadPhase.FAILED,e.message.orEmpty())
                else state(id,DownloadPhase.FAILED,e.message.orEmpty())
            }finally{close()}
        }}.onFailure{close();DownloadCenter.update(c,key(id),DownloadPhase.FAILED,"Dışa aktarma başlatılamadı")}
    }
    fun http(url:String,ua:String?,disposition:String?,mime:String?) {
        runCatching {
            val u=Uri.parse(url);require(u.scheme=="https"&&u.host!=null)
            val name=safe(DownloadProtocol.modelName(URLUtil.guessFileName(url,disposition,mime),mime))
            val r=DownloadManager.Request(u).setTitle(name).setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS,name)
            if(!mime.isNullOrBlank())r.setMimeType(mime)
            // DownloadManager is used only for ordinary public URLs. Authenticated page downloads
            // are performed within the source webpage and streamed through the scoped bridge.
            if(!ua.isNullOrBlank())r.addRequestHeader("User-Agent",ua)
            val id=(c.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(r)
            val media=MediaHistory.add(c,name,mime.orEmpty(),null,id)
            DownloadCenter.system(c,id,name,mime.orEmpty(),media)
        }.onFailure{DownloadCenter.notice(c,"İndirme başlatılamadı",it.message.orEmpty())}
    }
    private fun safe(name:String)=name.replace(Regex("[^\\p{L}\\p{N}._() -]"),"_").trim('.',' ').take(120).ifBlank{"download.bin"}
    private fun message(o:JSONObject,binary:ByteArray?):Boolean {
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
                "diag" -> {
                    val t=active[id]?:return false
                    observe(t,o)
                }
                "meta" -> {
                    val t=active[id]?:error("Geçersiz aktarım")
                    val mime=o.optString("mime").substringBefore(';').trim().take(120)
                    if(mime.matches(Regex("[a-zA-Z0-9.+_-]+/[a-zA-Z0-9.+_-]+"))){
                        t.mime=mime
                        t.uri?.let{c.contentResolver.update(it,ContentValues().apply{put(MediaStore.Downloads.MIME_TYPE,mime)},null,null)}
                    }
                    t.expected=o.optLong("expected",-1).takeIf{it>=0}?:-1
                    t.lastActivity=android.os.SystemClock.elapsedRealtime()
                    state(id,DownloadPhase.RUNNING,bytes=t.count,total=t.expected)
                }
                "restart" -> {
                    val t=active[id]?:error("Geçersiz aktarım")
                    t.output.close()
                    t.output=(if(t.uri!=null)c.contentResolver.openOutputStream(t.uri,"wt")?:error("Dosya açılamadı")
                        else t.file!!.outputStream()).buffered(256*1024)
                    t.count=0;t.expected=-1;t.lastActivity=android.os.SystemClock.elapsedRealtime()
                    state(id,DownloadPhase.RUNNING,"Yeniden deneniyor",0,-1)
                }
                "chunk" -> {
                    val t=active[id]?:error("Geçersiz aktarım")
                    val data=binary?:run{
                        val b=o.getString("data");require(b.length<=DownloadProtocol.MAX_BASE64){"Parça çok büyük"}
                        Base64.decode(b,Base64.DEFAULT)
                    }
                    require(DownloadProtocol.validChunk(t.count,o.optLong("offset",-1),data.size)){"Dosya parça sırası geçersiz"}
                    require(binary!=null||data.size<=DownloadProtocol.LEGACY_CHUNK_BYTES){"Eski aktarım parçası çok büyük"}
                    require(t.expected<0||data.size.toLong()<=t.expected-t.count){"Dosya boyutu aşıldı"}
                    t.output.write(data);t.count+=data.size;t.writtenTotal+=data.size;t.lastActivity=android.os.SystemClock.elapsedRealtime()
                    if(t.lastActivity-t.lastReport>=400L){
                        t.lastReport=t.lastActivity
                        state(id,DownloadPhase.RUNNING,bytes=t.count,total=t.expected)
                    }
                }
                "end" -> {
                    val t=active[id]?:error("Geçersiz aktarım")
                    observe(t,o)
                    require(DownloadProtocol.complete(t.count,o.optLong("total",-1),t.expected)&&
                        t.expected==o.optLong("expected",-1)){"Dosya boyutu uyuşmuyor"}
                    t.output.close()
                    t.uri?.let{require(c.contentResolver.update(it,ContentValues().apply{put(MediaStore.Downloads.IS_PENDING,0)},null,null)>0){"Dosya yayınlanamadı"}}
                    t.diag.stage="done"
                    val snapshot=diagnostic(t)
                    active.remove(id)
                    val uri=t.uri?:Uri.fromFile(t.file!!)
                    main.post{
                        val item=MediaHistory.add(c,t.name,t.mime,uri,null)
                        DownloadCenter.update(c,key(id),DownloadPhase.DONE,bytes=t.count,total=t.count,uri=uri,media=item,mime=t.mime,diagnostic=snapshot)
                        if(t.preview&&item!=null)preview(item)
                    }
                }
                "abort" -> {
                    active[id]?.let{observe(it,o)}
                    finish(id,if(o.optString("reason")=="cancelled")DownloadPhase.CANCELLED else DownloadPhase.FAILED,
                        if(o.optString("reason")=="cancelled")"İptal edildi" else DownloadProtocol.errorLabel(o.optString("reason")))
                }
                else -> error("Bilinmeyen aktarım")
            }
            true
        }.getOrElse{
            if(active.containsKey(id)){
                active[id]?.diag?.stage="write"
                finish(id,DownloadPhase.FAILED,"Dosya kaydedilemedi: "+it.message.orEmpty())
            }else if(o.optString("kind")=="begin")state(id,DownloadPhase.FAILED,"Dosya kaydedilemedi: "+it.message.orEmpty())
            false
        }
    }
    private fun cancel(id:String){active.remove(id)?.let{t->runCatching{t.output.close()};t.uri?.let{runCatching{c.contentResolver.delete(it,null,null)}};t.file?.delete()}}
    fun cancelAll(){if(!io.isShutdown)runCatching{io.execute{active.keys.toList().forEach{id->
        finish(id,DownloadPhase.FAILED,"Kaynak sayfa kapandı veya değişti")
    }}}}
    fun close(){watchdog.shutdownNow();cancelAll();io.shutdown()}
}

internal class DownloadDiagnostics {
    var stage="headers"
    private var webBytes=0L
    private var sentBytes=0L
    private var requests=0
    private var httpStatus=0
    private var previousFailure=""
    private var source="unknown"
    fun observe(next:String,web:Long,sent:Long,attempts:Int,status:Int,failure:String,origin:String="unknown"){
        if(origin in setOf("blob-direct","blob-url","data","https","local-snapshot","local-archive"))source=origin
        if(next in setOf("headers","response","body","bridge","range","retry","finalizing"))stage=next
        if(web>=webBytes)webBytes=web
        if(sent in sentBytes..webBytes)sentBytes=sent
        if(attempts>=requests)requests=attempts
        if(status==0||status in 100..599)httpStatus=status
        if(failure.matches(Regex("network (headers|body|timeout)|network|size mismatch|transfer timeout|transfer rejected|unexpected response|cancelled|HTTP [1-5][0-9]{2}|other")))previousFailure=failure
    }
    fun describe(uidRx:Long,deviceRx:Long,written:Long,writtenTotal:Long,seconds:Long):String {
        val name=when(stage){
            "headers"->"HTTP yanıtı bekleniyor";"response"->"HTTP yanıtı geldi";"body"->"WebView veri okuyor"
            "bridge"->"Köprü onayı bekleniyor";"range"->"Kısmi yanıt bekleniyor";"retry"->"Yeniden deneniyor"
            "finalizing"->"Dosya tamamlanıyor";"done"->"Tamamlandı";"write"->"Dosya yazma hatası";else->"Bilinmiyor"
        }
        val route=when(source){
            "blob-direct"->"Yerel Blob (doğrudan)";"blob-url"->"Geçici Blob bağlantısı";"data"->"Data URL";"https"->"HTTPS";"local-snapshot"->"Yerel ekran pikselleri";"local-archive"->"Yerel sayfa arşivi";else->"Bilinmiyor"
        }
        return "$route · $name · ${seconds}s · İstek: $requests · HTTP: ${if(httpStatus==0)"—" else httpStatus}\n"+
            "Ağ RX (uygulama UID, yaklaşık): ${DownloadCenter.bytes(uidRx)} · Cihaz toplam RX: ${DownloadCenter.bytes(deviceRx)}\n"+
            "WebView okudu: ${DownloadCenter.bytes(webBytes)} · Köprüye gönderildi: ${DownloadCenter.bytes(sentBytes)}\n"+
            "Dosyaya yazıldı (tampon dahil): ${DownloadCenter.bytes(written)} · Tüm denemeler: ${DownloadCenter.bytes(writtenTotal)}"+
            if(previousFailure.isBlank())"" else "\nÖnceki deneme: ${DownloadProtocol.errorLabel(previousFailure)}"
    }
    companion object{
        fun delta(start:Long,end:Long):Long=if(start<0||end<start)-1 else end-start
    }
}
object DownloadProtocol {
    // AndroidX's universal origin rule is only an injection mechanism. Native
    // dispatch below accepts HTTPS main-frame origins matching the live page.
    internal val BRIDGE_ORIGINS=setOf("*")
    internal fun bridgeOrigin(scheme:String?,host:String?,port:Int):Boolean =
        scheme=="https"&&!host.isNullOrBlank()&&(port==-1||port in 1..65535)
    internal fun sameBridgeOrigin(aHost:String?,aPort:Int,bHost:String?,bPort:Int):Boolean =
        !aHost.isNullOrBlank()&&aHost.equals(bHost,ignoreCase=true)&&
            (if(aPort==-1)443 else aPort)==(if(bPort==-1)443 else bPort)
    internal fun legacyDownloadHost(host:String?):Boolean =
        host in setOf("chatgpt.com","chat.openai.com","colab.research.google.com")
    internal fun downloadKind(kind:String):Boolean =
        kind in setOf("begin","meta","diag","restart","chunk","end","abort")
    internal fun canBegin(legacy:Boolean,gesture:Long,grant:Long,now:Long):Boolean =
        (gesture>0L&&now>=gesture&&now-gesture<=15000L)||
            (legacy&&grant>0L&&now<=grant)
    internal fun archiveName(title:String):String =
        title.trim().replace(Regex("(?i)\\.(mht|mhtml)$"),"")
            .replace(Regex("[^\\p{L}\\p{N}._() -]"),"_").trim('.',' ').take(100).trimEnd('.',' ')
            .ifBlank{"sayfa"}+".mht"
    internal fun modelName(name:String,mime:String?):String =
        if(mime?.substringBefore(';')?.trim()?.equals("model/gltf-binary",true)==true&&
            !name.endsWith(".glb",true))name.substringBeforeLast('.',name)+".glb" else name

    const val CHUNK_BYTES=768*1024
    const val LEGACY_CHUNK_BYTES=192*1024
    const val MAX_BASE64=LEGACY_CHUNK_BYTES*4/3
    private const val MAX_HEADER=160
    data class BinaryChunk(val id:String,val offset:Long,val ack:String,val data:ByteArray)
    // One bounded, self-contained message: ASCII header + newline + raw bytes.
    fun decodeBinary(packet:ByteArray):BinaryChunk? {
        if(packet.size !in 2..(CHUNK_BYTES+MAX_HEADER))return null
        val end=(0 until minOf(packet.size,MAX_HEADER)).firstOrNull{packet[it]==10.toByte()}?:return null
        val header=String(packet,0,end,Charsets.US_ASCII).split('|')
        if(header.size!=4||header[0]!="FB1"||!header[1].matches(Regex("[a-zA-Z0-9-]{1,80}"))||
            !header[2].matches(Regex("[0-9]{1,19}"))||!header[3].matches(Regex("[0-9]{1,16}")))return null
        val offset=header[2].toLongOrNull()?:return null
        val size=packet.size-end-1
        if(!validChunk(offset,offset,size))return null
        return BinaryChunk(header[1],offset,header[3],packet.copyOfRange(end+1,packet.size))
    }
    fun validChunk(count:Long,offset:Long,size:Int)=count>=0&&offset==count&&size in 1..CHUNK_BYTES&&count<=Long.MAX_VALUE-size
    fun complete(count:Long,total:Long,expected:Long)=count>=0&&count==total&&(expected==-1L||expected==count)
    fun errorLabel(reason:String)=when{
        reason=="transfer timeout"->"Dosya aktarımında zaman aşımı."
        reason=="transfer rejected"->"Dosya yazma işlemi reddedildi."
        reason=="size mismatch"->"İndirilen veri eksik."
        reason=="cross-origin"->"Bu dosya adresine erişilemiyor."
        reason=="network timeout"->"Sunucudan 60 saniye boyunca veri gelmedi."
        reason=="unexpected response"->"Dosya yerine bir web sayfası döndü. Bağlantıyı yenileyip tekrar deneyin."
        reason=="blob unavailable"->"Geçici dosya bağlantısı geçersiz veya bu belgeye ait değil."
        reason=="blob read failure"->"Yerel Blob verisi okunamadı."
        reason=="network headers"->"Dosya yanıtı alınamadı (ağ, bağlantı süresi veya CORS)."
        reason=="network body"->"Dosya verisi gelirken ağ bağlantısı kesildi."
        reason=="network"->"Ağ bağlantısı veya dosya bağlantısı kesildi."
        reason.matches(Regex("HTTP [1-5][0-9]{2}"))->reason
        else->"Dosya aktarımı tamamlanamadı."
    }
}
