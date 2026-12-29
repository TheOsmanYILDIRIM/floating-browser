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

/** Only our explicitly journaled, still-pending MediaStore rows can be
 * recovered after process death. Published files are never removed. */
internal object PendingBridgeFiles {
    private var initialized=false
    private fun prefs(c:Context)=c.applicationContext.getSharedPreferences("bridge_pending_downloads",0)
    internal fun validUri(raw:String)=raw.matches(Regex("content://media/(external|external_primary)/downloads/[0-9]+"))
    internal fun canDelete(pending:Boolean,owner:String?,packageName:String)=pending&&owner==packageName
    @Synchronized fun recoverOnce(c:Context){
        if(initialized||Build.VERSION.SDK_INT<29)return
        initialized=true
        val p=prefs(c)
        val remaining=p.getStringSet("uris",emptySet()).orEmpty().toMutableSet()
        for(raw in remaining.toList()){
            if(!validUri(raw)){remaining.remove(raw);continue}
            val result=runCatching{
                val uri=Uri.parse(raw)
                val pending=MediaStore.Downloads.IS_PENDING
                val owner=MediaStore.MediaColumns.OWNER_PACKAGE_NAME
                c.contentResolver.query(uri,arrayOf(pending,owner),null,null,null)?.use{cursor->
                    if(!cursor.moveToFirst())true
                    else if(cursor.getInt(0)!=1)true
                    else if(cursor.getString(1)==null)false
                    else if(!canDelete(true,cursor.getString(1),c.packageName))true
                    else c.contentResolver.delete(uri,"$pending=1",null)>0
                }?:false
            }.getOrDefault(false)
            if(result)remaining.remove(raw)
        }
        p.edit().putStringSet("uris",remaining).commit()
    }
    @Synchronized fun remember(c:Context,uri:Uri):Boolean{
        recoverOnce(c)
        val raw=uri.toString();if(!validUri(raw))return false
        val p=prefs(c);val entries=p.getStringSet("uris",emptySet()).orEmpty().toMutableSet()
        entries.add(raw);return p.edit().putStringSet("uris",entries).commit()
    }
    @Synchronized fun forget(c:Context,uri:Uri){
        val p=prefs(c);val entries=p.getStringSet("uris",emptySet()).orEmpty().toMutableSet()
        if(entries.remove(uri.toString()))p.edit().putStringSet("uris",entries).commit()
    }
}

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
            finish(id,DownloadPhase.CANCELLED,tr("Kullanıcı iptal etti","Cancelled by user"))
        }}
    }
    private val io=java.util.concurrent.Executors.newSingleThreadExecutor()
    private val main=android.os.Handler(android.os.Looper.getMainLooper())
    private val watchdog=java.util.concurrent.Executors.newSingleThreadScheduledExecutor()
    // Only live transfers need a watchdog. Coalesce samples when IO is busy.
    private var watchdogTask:java.util.concurrent.ScheduledFuture<*>?=null
    private val sampleQueued=java.util.concurrent.atomic.AtomicBoolean(false)
    private fun startWatchdog(){
        if(watchdogTask!=null||watchdog.isShutdown)return
        watchdogTask=watchdog.scheduleWithFixedDelay({
            if(!io.isShutdown&&sampleQueued.compareAndSet(false,true)){
                runCatching{io.execute{
                    try{
                        val now=android.os.SystemClock.elapsedRealtime()
                        active.filterValues{now-it.lastActivity>10*60*1000L}.keys.toList().forEach{id->
                            finish(id,DownloadPhase.FAILED,tr("10 dakika boyunca veri gelmedi","No data received for 10 minutes"))
                        }
                        active.forEach{(id,t)->
                            val snapshot=diagnostic(t)
                            main.post{DownloadCenter.diagnose(c,key(id),snapshot)}
                        }
                    }finally{sampleQueued.set(false)}
                }}.onFailure{sampleQueued.set(false)}
            }
        },1,1,java.util.concurrent.TimeUnit.SECONDS)
    }
    private fun stopIdleWatchdog(){
        if(active.isEmpty()){watchdogTask?.cancel(false);watchdogTask=null}
    }
    private fun ensureDiskSpace(t:Transfer,needed:Long){
        val path=t.file?.parentFile?:Environment.getExternalStorageDirectory()
        val available=android.os.StatFs(path.absolutePath).availableBytes
        require(DownloadProtocol.hasDiskSpace(available,needed)){tr("Depolama alanı yetersiz","Not enough storage space")}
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
            DownloadCenter.update(c,key(id),DownloadPhase.FAILED,tr("İndirme servisi kapandı","Download service closed"));reply(false)
        }
    }
    companion object {
        fun exportArchive(c:Context,file:File,title:String){
            val transfer=Downloads(c,{DownloadCenter.notice(c,tr("Sayfa dışa aktarma","Page export"),it)})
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
                if(cancelled.get()){state(id,DownloadPhase.CANCELLED,ui("İptal edildi"));return@execute}
                val expected=file.length()
                require(file.isFile&&expected in 1..LibraryPolicy.MAX_ARCHIVE_BYTES){tr("Kayıtlı dosya geçersiz","Invalid archive file")}
                file.inputStream().use{input->
                    if(!message(JSONObject().put("kind","begin").put("id",id).put("name",name).put("mime",mime),null))return@execute
                    if(!message(JSONObject().put("kind","meta").put("id",id).put("mime",mime).put("expected",expected),null))return@execute
                    val buffer=ByteArray(256*1024)
                    var offset=0L
                    while(true){
                        if(cancelled.get()){finish(id,DownloadPhase.CANCELLED,ui("İptal edildi"));return@execute}
                        val count=input.read(buffer);if(count<0)break
                        if(count==0)continue
                        val data=if(count==buffer.size)buffer else buffer.copyOf(count)
                        if(!message(JSONObject().put("kind","chunk").put("id",id).put("offset",offset),data))return@execute
                        offset+=count
                    }
                    if(cancelled.get()){finish(id,DownloadPhase.CANCELLED,ui("İptal edildi"));return@execute}
                    message(JSONObject().put("kind","end").put("id",id).put("total",offset).put("expected",expected).put("source","local-archive"),null)
                }
            }catch(e:Exception){
                if(active.containsKey(id))finish(id,DownloadPhase.FAILED,e.message.orEmpty())
                else state(id,DownloadPhase.FAILED,e.message.orEmpty())
            }finally{close()}
        }}.onFailure{close();DownloadCenter.update(c,key(id),DownloadPhase.FAILED,tr("Dışa aktarma başlatılamadı","Could not start export"))}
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
        }.onFailure{DownloadCenter.notice(c,tr("İndirme başlatılamadı","Could not start download"),it.message.orEmpty())}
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
                        })?:error(tr("Dosya oluşturulamadı","Could not create file"))
                        val out=try{
                            check(PendingBridgeFiles.remember(c,uri)){tr("Aktarım kaydı oluşturulamadı","Could not record transfer")}
                            c.contentResolver.openOutputStream(uri)?.buffered(256*1024)?:error(tr("Dosya açılamadı","Could not open file"))
                        }catch(e:Exception){
                            if(runCatching{c.contentResolver.delete(uri,null,null)>0}.getOrDefault(false))PendingBridgeFiles.forget(c,uri)
                            throw e
                        }
                        active[id]=Transfer(uri,null,out,name,mime,o.optBoolean("preview"))
                    } else {
                        val folder=Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);folder.mkdirs()
                        var f=File(folder,name);var n=1;while(f.exists()){f=File(folder,"${n++}_"+name)}
                        active[id]=Transfer(null,f,f.outputStream().buffered(256*1024),f.name,mime,o.optBoolean("preview"))
                    }
                    startWatchdog()
                }
                "diag" -> {
                    val t=active[id]?:return false
                    observe(t,o)
                }
                "meta" -> {
                    val t=active[id]?:error(tr("Geçersiz aktarım","Invalid transfer"))
                    val mime=o.optString("mime").substringBefore(';').trim().take(120)
                    if(mime.matches(Regex("[a-zA-Z0-9.+_-]+/[a-zA-Z0-9.+_-]+"))){
                        t.mime=mime
                        t.uri?.let{c.contentResolver.update(it,ContentValues().apply{put(MediaStore.Downloads.MIME_TYPE,mime)},null,null)}
                    }
                    t.expected=o.optLong("expected",-1).takeIf{it>=0}?:-1
                    if(t.expected>=0)ensureDiskSpace(t,(t.expected-t.count).coerceAtLeast(0L))
                    t.lastActivity=android.os.SystemClock.elapsedRealtime()
                    state(id,DownloadPhase.RUNNING,bytes=t.count,total=t.expected)
                }
                "restart" -> {
                    val t=active[id]?:error(tr("Geçersiz aktarım","Invalid transfer"))
                    t.output.close()
                    t.output=(if(t.uri!=null)c.contentResolver.openOutputStream(t.uri,"wt")?:error(tr("Dosya açılamadı","Could not open file"))
                        else t.file!!.outputStream()).buffered(256*1024)
                    t.count=0;t.expected=-1;t.lastActivity=android.os.SystemClock.elapsedRealtime()
                    state(id,DownloadPhase.RUNNING,tr("Yeniden deneniyor","Retrying"),0,-1)
                }
                "chunk" -> {
                    val t=active[id]?:error(tr("Geçersiz aktarım","Invalid transfer"))
                    val data=binary?:run{
                        val b=o.getString("data");require(b.length<=DownloadProtocol.MAX_BASE64){tr("Parça çok büyük","Chunk too large")}
                        Base64.decode(b,Base64.DEFAULT)
                    }
                    require(DownloadProtocol.validChunk(t.count,o.optLong("offset",-1),data.size)){tr("Dosya parça sırası geçersiz","Invalid chunk sequence")}
                    require(binary!=null||data.size<=DownloadProtocol.LEGACY_CHUNK_BYTES){tr("Eski aktarım parçası çok büyük","Legacy transfer chunk too large")}
                    require(t.expected<0||data.size.toLong()<=t.expected-t.count){tr("Dosya boyutu aşıldı","File size exceeded")}
                    ensureDiskSpace(t,data.size.toLong())
                    t.output.write(data);t.count+=data.size;t.writtenTotal+=data.size;t.lastActivity=android.os.SystemClock.elapsedRealtime()
                    if(t.lastActivity-t.lastReport>=400L){
                        t.lastReport=t.lastActivity
                        state(id,DownloadPhase.RUNNING,bytes=t.count,total=t.expected)
                    }
                }
                "end" -> {
                    val t=active[id]?:error(tr("Geçersiz aktarım","Invalid transfer"))
                    observe(t,o)
                    require(DownloadProtocol.complete(t.count,o.optLong("total",-1),t.expected)&&
                        t.expected==o.optLong("expected",-1)){tr("Dosya boyutu uyuşmuyor","File size mismatch")}
                    t.output.close()
                    t.uri?.let{
                        require(c.contentResolver.update(it,ContentValues().apply{put(MediaStore.Downloads.IS_PENDING,0)},null,null)>0){tr("Dosya yayınlanamadı","Could not publish file")}
                        // A stale journal entry after publication is harmless:
                        // recovery checks IS_PENDING and ownership again.
                        runCatching{PendingBridgeFiles.forget(c,it)}
                    }
                    t.diag.stage="done"
                    val snapshot=diagnostic(t)
                    active.remove(id);stopIdleWatchdog()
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
                        if(o.optString("reason")=="cancelled")ui("İptal edildi") else DownloadProtocol.errorLabel(o.optString("reason")))
                }
                else -> error(tr("Bilinmeyen aktarım","Unknown transfer"))
            }
            true
        }.getOrElse{
            if(active.containsKey(id)){
                active[id]?.diag?.stage="write"
                finish(id,DownloadPhase.FAILED,tr("Dosya kaydedilemedi: ","Could not save file: ")+it.message.orEmpty())
            }else if(o.optString("kind")=="begin")state(id,DownloadPhase.FAILED,tr("Dosya kaydedilemedi: ","Could not save file: ")+it.message.orEmpty())
            false
        }
    }
    private fun cancel(id:String){active.remove(id)?.let{t->runCatching{t.output.close()};t.uri?.let{uri->runCatching{if(c.contentResolver.delete(uri,null,null)>0)PendingBridgeFiles.forget(c,uri)}};t.file?.delete()};stopIdleWatchdog()}
    fun cancelAll(){if(!io.isShutdown)runCatching{io.execute{active.keys.toList().forEach{id->
        finish(id,DownloadPhase.FAILED,tr("Kaynak sayfa kapandı veya değişti","Source page closed or changed"))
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
            "headers"->tr("HTTP yanıtı bekleniyor","Waiting for HTTP response");"response"->tr("HTTP yanıtı geldi","HTTP response received");"body"->tr("WebView veri okuyor","WebView reading data")
            "bridge"->tr("Köprü onayı bekleniyor","Waiting for bridge acknowledgment");"range"->tr("Kısmi yanıt bekleniyor","Waiting for partial response");"retry"->tr("Yeniden deneniyor","Retrying")
            "finalizing"->tr("Dosya tamamlanıyor","Finalizing file");"done"->ui("Tamamlandı");"write"->tr("Dosya yazma hatası","File write error");else->tr("Bilinmiyor","Unknown")
        }
        val route=when(source){
            "blob-direct"->tr("Yerel Blob (doğrudan)","Local Blob (direct)");"blob-url"->tr("Geçici Blob bağlantısı","Temporary Blob URL");"data"->"Data URL";"https"->"HTTPS";"local-snapshot"->tr("Yerel ekran pikselleri","Local screen pixels");"local-archive"->tr("Yerel sayfa arşivi","Local page archive");else->tr("Bilinmiyor","Unknown")
        }
        return "$route · $name · ${seconds}s · ${tr("İstek","Requests")}: $requests · HTTP: ${if(httpStatus==0)"—" else httpStatus}\n"+
            "${tr("Ağ RX (uygulama UID, yaklaşık)","Network RX (app UID, approximate)")}: ${DownloadCenter.bytes(uidRx)} · ${tr("Cihaz toplam RX","Device total RX")}: ${DownloadCenter.bytes(deviceRx)}\n"+
            "${tr("WebView okudu","WebView read")}: ${DownloadCenter.bytes(webBytes)} · ${tr("Köprüye gönderildi","Sent to bridge")}: ${DownloadCenter.bytes(sentBytes)}\n"+
            "${tr("Dosyaya yazıldı (tampon dahil)","Written (including buffer)")}: ${DownloadCenter.bytes(written)} · ${tr("Tüm denemeler","All attempts")}: ${DownloadCenter.bytes(writtenTotal)}"+
            if(previousFailure.isBlank())"" else "\n${tr("Önceki deneme","Previous attempt")}: ${DownloadProtocol.errorLabel(previousFailure)}"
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
    const val DISK_RESERVE_BYTES=64L*1024*1024
    fun hasDiskSpace(available:Long,needed:Long)=
        needed>=0&&available>=DISK_RESERVE_BYTES&&needed<=available-DISK_RESERVE_BYTES
    fun validChunk(count:Long,offset:Long,size:Int)=count>=0&&offset==count&&size in 1..CHUNK_BYTES&&count<=Long.MAX_VALUE-size
    fun complete(count:Long,total:Long,expected:Long)=count>=0&&count==total&&(expected==-1L||expected==count)
    fun errorLabel(reason:String)=when{
        reason=="transfer timeout"->tr("Dosya aktarımında zaman aşımı.","File transfer timed out.")
        reason=="transfer rejected"->tr("Dosya yazma işlemi reddedildi.","File write rejected.")
        reason=="size mismatch"->tr("İndirilen veri eksik.","Downloaded data is incomplete.")
        reason=="cross-origin"->tr("Bu dosya adresine erişilemiyor.","File URL is inaccessible.")
        reason=="network timeout"->tr("Sunucudan 60 saniye boyunca veri gelmedi.","No data received from server for 60 seconds.")
        reason=="unexpected response"->tr("Dosya yerine bir web sayfası döndü. Bağlantıyı yenileyip tekrar deneyin.","A web page was returned instead of a file. Refresh the link and retry.")
        reason=="blob unavailable"->tr("Geçici dosya bağlantısı geçersiz veya bu belgeye ait değil.","Temporary file URL is invalid or belongs to another document.")
        reason=="blob read failure"->tr("Yerel Blob verisi okunamadı.","Could not read local Blob data.")
        reason=="network headers"->tr("Dosya yanıtı alınamadı (ağ, bağlantı süresi veya CORS).","No file response (network, timeout or CORS).")
        reason=="network body"->tr("Dosya verisi gelirken ağ bağlantısı kesildi.","Network disconnected during file transfer.")
        reason=="network"->tr("Ağ bağlantısı veya dosya bağlantısı kesildi.","Network or file connection interrupted.")
        reason.matches(Regex("HTTP [1-5][0-9]{2}"))->reason
        else->tr("Dosya aktarımı tamamlanamadı.","File transfer could not finish.")
    }
}
