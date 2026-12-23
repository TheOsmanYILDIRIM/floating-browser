package com.osman.floatingbrowser

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import android.widget.Toast
import android.widget.TextView
import android.view.Gravity
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executors

class UploadFileProvider:FileProvider()
object UploadPolicy {
    const val MAX_BYTES=512L*1024*1024
    const val MAX_FILES=20
    fun safeName(raw:String?,fallback:String):String {
        val clean=raw.orEmpty().replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"),"_").trim().trim('.')
        val name=clean.ifBlank{fallback}
        if(name.length<=150)return name
        val ext=name.substringAfterLast('.', "").takeIf{it.length in 1..16}.orEmpty()
        return if(ext.isEmpty())name.take(150)else name.take(149-ext.length)+"."+ext
    }
    fun mimeTypes(values:Array<String>):List<String> = values.flatMap{it.split(',')}.map{it.trim().lowercase(java.util.Locale.ROOT)}
        .filter{it.matches(Regex("[a-z0-9!#$&^_.+*-]+/[a-z0-9!#$&^_.+*-]+"))}.distinct()
    fun acceptsBytes(total:Long,next:Long)=total>=0&&next>=0&&total<=MAX_BYTES&&next<=MAX_BYTES-total
}
data class UploadBatch(val directory:File,val uris:Array<Uri>){
    fun delete(){Picker.forget(directory);Picker.deleteLater(directory)}
}

// The ticket belongs to one WebView/document. No stale Activity can complete a newer request.
object Picker {
    private data class Pending(val id:String,val owner:String,val deliver:(UploadBatch?)->Unit)
    @Volatile private var current:Pending?=null
    val active:Boolean get()=current!=null
    private val main=Handler(Looper.getMainLooper())
    private val worker=Executors.newSingleThreadExecutor()
    private var closeUi:(()->Unit)?=null
    private var started=false
    fun begin(owner:String,deliver:(UploadBatch?)->Unit):String?{
        if(active)return null
        val id=UUID.randomUUID().toString()
        current=Pending(id,owner,deliver);started=false
        return id
    }
    fun matches(id:String)=current?.id==id
    fun bindUi(id:String,close:()->Unit):Boolean{
        if(!matches(id))return false
        closeUi=close;return true
    }
    fun unbindUi(close:()->Unit){if(closeUi===close)closeUi=null}
    fun deleteLater(directory:File){worker.execute{directory.deleteRecursively()}}
    fun cancel(owner:String){current?.takeIf{it.owner==owner}?.let{finish(it.id,null)}}
    fun cancelAll(){current?.let{finish(it.id,null)}}
    fun finish(id:String,batch:UploadBatch?){
        val p=current?.takeIf{it.id==id}
        if(p==null){batch?.delete();return}
        current=null;started=false
        val close=closeUi;closeUi=null
        close?.invoke()
        p.deliver(batch)
    }
    fun stage(context:Context,id:String,uris:List<Uri>){
        if(!matches(id)||started)return
        started=true
        val app=context.applicationContext
        worker.execute{
            val batch=runCatching{copySelected(app,id,uris)} 
            main.post{
                if(matches(id)&&batch.isFailure){
                    android.util.Log.w("FloatingBrowser","Upload staging failed: "+batch.exceptionOrNull()?.javaClass?.simpleName)
                    Toast.makeText(app,if(batch.exceptionOrNull() is UploadLimitException)tr("Dosya sınırı: 20 dosya, toplam 512 MB.","File limit: 20 files, 512 MB total.")
                        else tr("Seçilen dosya okunamadı. Başka bir dosya veya sağlayıcı dene.","Could not read selected file. Try another file or provider."),Toast.LENGTH_LONG).show()
                }
                finish(id,batch.getOrNull())
            }
        }
    }
    private class UploadLimitException:IOException()
    private fun copySelected(context:Context,id:String,uris:List<Uri>):UploadBatch {
        if(uris.isEmpty()||uris.size>UploadPolicy.MAX_FILES)throw UploadLimitException()
        val resolver=context.contentResolver
        val root=File(context.cacheDir,"chosen_uploads")
        if(!root.isDirectory&&!root.mkdirs())throw IOException("cache")
        // Only remove abandoned, old staging folders; the active document's batch is
        // retained until navigation/close. Process-death leftovers expire after a day.
        val expiry=System.currentTimeMillis()-24L*60*60*1000
        root.listFiles()?.filter{it.isDirectory&&it.lastModified()<expiry}?.forEach{old->
            if(!liveDirectories.contains(old.absolutePath))old.deleteRecursively()
        }
        val dir=File(root,id)
        if(!dir.mkdir())throw IOException("batch")
        val result=mutableListOf<Uri>()
        var total=0L
        try{
            for((index,uri) in uris.withIndex()){
                if(!matches(id))throw IOException("canceled")
                // Only the user-selected content grants may be read, never arbitrary file paths
                // or our own private provider URIs supplied by an untrusted picker.
                if(uri.scheme!="content"||uri.authority.isNullOrBlank()||uri.authority==context.packageName+".uploads"||
                    context.checkUriPermission(uri,Process.myPid(),Process.myUid(),Intent.FLAG_GRANT_READ_URI_PERMISSION)!=PackageManager.PERMISSION_GRANTED)
                    throw SecurityException("missing read grant")
                var display:String?=null
                var size:Long?=null
                runCatching { resolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE),null,null,null)?.use{c->
                    if(c.moveToFirst()){
                        val n=c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val z=c.getColumnIndex(OpenableColumns.SIZE)
                        if(n>=0&&!c.isNull(n))display=c.getString(n)
                        if(z>=0&&!c.isNull(z))size=c.getLong(z).takeIf{it>=0}
                    }
                } }
                if(size!=null&&!UploadPolicy.acceptsBytes(total,size!!))throw UploadLimitException()
                val suffix=runCatching{resolver.getType(uri)?.let{MimeTypeMap.getSingleton().getExtensionFromMimeType(it)}}.getOrNull()
                var name=UploadPolicy.safeName(display,"file-"+(index+1))
                if(!name.contains('.')&&!suffix.isNullOrBlank())name+="."+suffix
                val item=File(dir,index.toString())
                if(!item.mkdir())throw IOException("item")
                val file=File(item,name)
                val input=resolver.openInputStream(uri)?:throw IOException("stream")
                input.use{source->file.outputStream().buffered(65536).use{out->
                    val buffer=ByteArray(65536)
                    while(true){
                        if(!matches(id))throw IOException("canceled")
                        val n=source.read(buffer);if(n<0)break
                        if(!UploadPolicy.acceptsBytes(total,n.toLong()))throw UploadLimitException()
                        out.write(buffer,0,n);total+=n
                    }
                }}
                result.add(FileProvider.getUriForFile(context,context.packageName+".uploads",file))
            }
            liveDirectories.add(dir.absolutePath)
            return UploadBatch(dir,result.toTypedArray())
        }catch(e:Exception){dir.deleteRecursively();throw e}
    }
    private val liveDirectories=java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    fun forget(directory:File){liveDirectories.remove(directory.absolutePath)}
}

class PickerActivity:ComponentActivity(){
    private val ticket get()=intent.getStringExtra("ticket").orEmpty()
    private val close:()->Unit={if(!isFinishing)finish()}
    private val picker=registerForActivityResult(ActivityResultContracts.StartActivityForResult()){r->
        if(!Picker.matches(ticket)){finish();return@registerForActivityResult}
        if(r.resultCode!=Activity.RESULT_OK){Picker.finish(ticket,null);return@registerForActivityResult}
        val uris=linkedSetOf<Uri>()
        r.data?.data?.let{uris.add(it)}
        r.data?.clipData?.let{clip->for(i in 0 until clip.itemCount)clip.getItemAt(i).uri?.let{uris.add(it)}}
        if(uris.isEmpty()){Picker.finish(ticket,null);return@registerForActivityResult}
        // Keep the Activity alive until all bytes are copied under the temporary read grant.
        Picker.stage(this,ticket,uris.toList())
    }
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        if(!Picker.bindUi(ticket,close)){finish();return}
        setContentView(TextView(this).apply{text=tr("Dosyalar hazırlanıyor…","Preparing files…");gravity=Gravity.CENTER;textSize=16f})
        if(savedInstanceState==null){
            val types=UploadPolicy.mimeTypes(intent.getStringArrayExtra("types")?:emptyArray())
            fun selection(action:String)=Intent(action).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(if(types.size==1)types[0] else "*/*")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE,intent.getBooleanExtra("multiple",false)).apply{
                    if(types.size>1)putExtra(Intent.EXTRA_MIME_TYPES,types.toTypedArray())
                }
            runCatching{picker.launch(selection(Intent.ACTION_OPEN_DOCUMENT))}.onFailure{
                runCatching{picker.launch(selection(Intent.ACTION_GET_CONTENT))}.onFailure{
                    Toast.makeText(this,tr("Dosya seçici bulunamadı.","No file picker available."),Toast.LENGTH_LONG).show()
                    Picker.finish(ticket,null)
                }
            }
        }
    }
    override fun onDestroy(){
        Picker.unbindUi(close)
        if(isFinishing&&Picker.matches(ticket))Picker.finish(ticket,null)
        super.onDestroy()
    }
}
