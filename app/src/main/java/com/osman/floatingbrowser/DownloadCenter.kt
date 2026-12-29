package com.osman.floatingbrowser

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Build
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.Locale

enum class DownloadPhase(val label:String){
    RUNNING("İndiriliyor"),CANCELLING("İptal ediliyor"),DONE("Tamamlandı"),FAILED("Başarısız"),CANCELLED("İptal edildi");
    val active get()=this==RUNNING||this==CANCELLING
}
data class DownloadRow(val id:String,val name:String,val mime:String="",val phase:DownloadPhase=DownloadPhase.RUNNING,
    val bytes:Long=0,val total:Long=-1,val detail:String="",val uri:String?=null,val dm:Long?=null,val media:String?=null,val diagnostic:String=""){
    val fraction:Float? get()=if(total>0)(bytes.toDouble()/total).coerceIn(0.0,1.0).toFloat()else null
}
// Terminal notifications are transient; download history is persistent and independent.
internal data class DownloadBadge(val id:String,val until:Long){
    fun visible(now:Long)=now<until
    companion object{
        const val DISPLAY_MS=8000L
        fun terminal(id:String,now:Long)=DownloadBadge(id,now+DISPLAY_MS)
        // A fresh terminal event must not be hidden by another running download.
        fun select(rows:List<DownloadRow>,badge:DownloadBadge?,now:Long):DownloadRow? =
            badge?.takeIf{it.visible(now)}?.let{b->rows.firstOrNull{it.id==b.id&&!it.phase.active}}
                ?:rows.firstOrNull{it.phase.active}
    }
}
object DownloadCenter {
    val rows=mutableStateListOf<DownloadRow>()
    private val callbacks=mutableMapOf<String,()->Unit>()
    private val listeners=mutableSetOf<()->Unit>()
    private val handler=Handler(Looper.getMainLooper())
    private val worker=java.util.concurrent.Executors.newSingleThreadExecutor()
    private var loaded=false
    private lateinit var app:Context
    private var polling=false
    private var terminalBadge:DownloadBadge?=null
    internal fun badge(now:Long):DownloadBadge?=terminalBadge?.takeIf{it.visible(now)}
    private fun markTerminal(id:String){
        terminalBadge=DownloadBadge.terminal(id,android.os.SystemClock.elapsedRealtime())
    }
    fun acknowledgeBadge(){
        if(terminalBadge==null)return
        terminalBadge=null
        listeners.toList().forEach{it()}
    }
    private fun prefs(c:Context)=c.getSharedPreferences("download_center",0)
    fun load(c:Context){
        if(loaded)return
        loaded=true;app=c.applicationContext
        worker.execute{runCatching{PendingBridgeFiles.recoverOnce(app)}}
        runCatching{
            val a=JSONArray(prefs(c).getString("items","[]"))
            for(i in 0 until a.length()){
                val o=a.optJSONObject(i)?:continue
                val dm=o.optLong("dm",-1).takeIf{it>=0}
                var phase=runCatching{DownloadPhase.valueOf(o.optString("phase"))}.getOrDefault(DownloadPhase.FAILED)
                if(phase.active&&dm==null)phase=DownloadPhase.FAILED
                rows.add(DownloadRow(o.optString("id"),o.optString("name"),o.optString("mime"),phase,o.optLong("bytes"),o.optLong("total",-1),
                    if(phase==DownloadPhase.FAILED&&o.optString("phase")=="RUNNING")tr("Oturum kapandı","Session closed") else o.optString("detail"),
                    o.optString("uri").ifBlank{null},dm,o.optString("media").ifBlank{null},o.optString("diagnostic")))
            }
        }
        // Import previously recorded completed media and system downloads once.
        if(!prefs(c).getBoolean("migrated",false)){
            MediaHistory.entries(c).forEach{e->
                if(rows.none{it.media==e.id||e.dm!=null&&it.dm==e.dm}){
                    val phase=if(e.dm!=null)DownloadPhase.RUNNING else DownloadPhase.DONE
                    rows.add(DownloadRow("old:"+e.id,e.name,e.mime,phase,uri=e.uri,dm=e.dm,media=e.id))
                }
            }
            prefs(c).edit().putBoolean("migrated",true).apply()
        }
        save();schedule()
    }
    private fun save(){
        if(!loaded)return
        val a=JSONArray()
        rows.forEach{r->a.put(JSONObject().put("id",r.id).put("name",r.name).put("mime",r.mime).put("phase",r.phase.name)
            .put("bytes",r.bytes).put("total",r.total).put("detail",r.detail).put("uri",r.uri.orEmpty()).put("dm",r.dm?:-1).put("media",r.media.orEmpty()).put("diagnostic",r.diagnostic))}
        prefs(app).edit().putString("items",a.toString()).apply()
    }
    private fun changed(persist:Boolean=false){
        if(persist){
            val expired=rows.filter{!it.phase.active}.drop(150).map{it.id}.toSet()
            if(expired.isNotEmpty())rows.removeAll{it.id in expired}
            save()
        }
        listeners.toList().forEach{it()};schedule()
    }
    fun listen(listener:()->Unit){listeners.add(listener)}
    fun unlisten(listener:()->Unit){listeners.remove(listener)}
    fun begin(c:Context,id:String,name:String,mime:String,dm:Long?,cancel:()->Unit):Boolean{
        load(c);if(rows.any{it.id==id})return false
        callbacks[id]=cancel;rows.add(0,DownloadRow(id,name.take(180),mime.take(120),dm=dm))
        changed(true);return true
    }
    fun notice(c:Context,name:String,reason:String){
        load(c);val id=UUID.randomUUID().toString()
        rows.add(0,DownloadRow(id,name.take(180),phase=DownloadPhase.FAILED,detail=reason.take(180)))
        markTerminal(id);changed(true)
    }
    fun system(c:Context,id:Long,name:String,mime:String,media:String?){
        load(c);rows.add(0,DownloadRow("dm:"+id,name.take(180),mime.take(120),dm=id,media=media));changed(true)
    }
    fun update(c:Context,id:String,phase:DownloadPhase,detail:String="",bytes:Long?=null,total:Long?=null,uri:Uri?=null,media:String?=null,mime:String?=null,diagnostic:String?=null){
        load(c);val index=rows.indexOfFirst{it.id==id};if(index<0)return
        val old=rows[index]
        if(!old.phase.active)return
        if(old.phase==DownloadPhase.CANCELLING&&phase==DownloadPhase.RUNNING)return
        val next=old.copy(phase=phase,detail=detail.take(180),bytes=bytes?:old.bytes,total=total?:old.total,
            uri=uri?.toString()?:old.uri,media=media?:old.media,mime=mime?.take(120)?:old.mime,diagnostic=diagnostic?.take(1000)?:old.diagnostic)
        if(old==next)return
        rows[index]=next
        if(!phase.active){callbacks.remove(id);markTerminal(id)}
        changed(!phase.active||old.phase!=phase)
    }
    fun diagnose(c:Context,id:String,diagnostic:String){
        load(c)
        val index=rows.indexOfFirst{it.id==id}
        if(index<0)return
        val old=rows[index]
        if(!old.phase.active||old.diagnostic==diagnostic)return
        // Do not reset the status/progress badge or overwrite errors for periodic samples.
        rows[index]=old.copy(diagnostic=diagnostic.take(1000))
    }
    fun cancel(c:Context,id:String){
        load(c);val r=rows.firstOrNull{it.id==id}?:return
        if(r.phase!=DownloadPhase.RUNNING)return
        update(c,id,DownloadPhase.CANCELLING)
        if(r.dm!=null){
            worker.execute{
                val dm=app.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                val outcome=runCatching{
                    val completed=dm.query(DownloadManager.Query().setFilterById(r.dm))?.use{cur->
                        cur.moveToFirst()&&cur.getInt(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))==DownloadManager.STATUS_SUCCESSFUL
                    }==true
                    if(completed)dm.getUriForDownloadedFile(r.dm) to DownloadPhase.DONE
                    else {dm.remove(r.dm);null to DownloadPhase.CANCELLED}
                }
                handler.post{outcome.onSuccess{update(app,id,it.second,uri=it.first)}.onFailure{update(app,id,DownloadPhase.FAILED,tr("İptal edilemedi","Could not cancel"))}}
            }
        }else callbacks[id]?.invoke()?:update(c,id,DownloadPhase.FAILED,tr("Oturum artık açık değil","Session is no longer open"))
    }
    fun forget(c:Context,id:String){
        load(c);val r=rows.firstOrNull{it.id==id}?:return
        if(r.phase.active)return
        rows.removeAll{it.id==id}
        if(terminalBadge?.id==id)terminalBadge=null
        changed(true)
    }
    private fun schedule(){
        if(polling||!loaded||rows.none{it.dm!=null&&it.phase==DownloadPhase.RUNNING})return
        polling=true
        handler.postDelayed({
            val targets=rows.filter{it.dm!=null&&it.phase==DownloadPhase.RUNNING}
            if(targets.isEmpty()){polling=false;return@postDelayed}
            worker.execute{
                val dm=app.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                val result=targets.mapNotNull{r->runCatching{
                    dm.query(DownloadManager.Query().setFilterById(r.dm!!))?.use{cur->
                        if(!cur.moveToFirst())return@use r.copy(phase=DownloadPhase.FAILED,detail=tr("Dosya bulunamadı","File not found"))
                        val status=cur.getInt(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                        val bytes=cur.getLong(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                        val total=cur.getLong(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                        val phase=when(status){DownloadManager.STATUS_SUCCESSFUL->DownloadPhase.DONE;DownloadManager.STATUS_FAILED->DownloadPhase.FAILED;else->DownloadPhase.RUNNING}
                        val uri=if(phase==DownloadPhase.DONE)dm.getUriForDownloadedFile(r.dm)?.toString()else null
                        val detail=when(status){DownloadManager.STATUS_FAILED->tr("Android indirme hatası: ","Android download error: ")+cur.getInt(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
                            DownloadManager.STATUS_PAUSED->tr("Bağlantı bekleniyor","Waiting for connection");DownloadManager.STATUS_PENDING->tr("Sırada","Queued");else->""}
                        r.copy(phase=phase,bytes=bytes.coerceAtLeast(0),total=total,uri=uri,detail=detail)
                    }
                }.getOrNull()}
                handler.post{
                    for(r in result){
                        if(rows.firstOrNull{it.id==r.id}?.phase==DownloadPhase.RUNNING)
                            update(app,r.id,r.phase,r.detail,r.bytes,r.total,r.uri?.let{Uri.parse(it)},r.media)
                    }
                    polling=false;schedule()
                }
            }
        },1000)
    }
    fun open(c:Context){
        load(c);acknowledgeBadge();runCatching{c.startActivity(Intent(c,DownloadActivity::class.java).addFlags(if(c is android.app.Activity)0 else Intent.FLAG_ACTIVITY_NEW_TASK))}
    }
    fun openFile(c:Context,r:DownloadRow){
        if(r.phase!=DownloadPhase.DONE)return
        val media=r.media
        if(media!=null){
            val e=MediaHistory.entries(c).firstOrNull{it.id==media}
            if(e!=null){
                val resolved=MediaHistory.resolve(c,e)
                if(resolved.uri!=null&&resolved.mime!=null){MediaHistory.open(c,media);return}
            }
        }
        val uri=r.uri?.let{Uri.parse(it)}?:r.dm?.let{(c.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).getUriForDownloadedFile(it)}
        if(uri==null){Toast.makeText(c,tr("Dosya bulunamadı.","File not found."),Toast.LENGTH_SHORT).show();return}
        if(uri.scheme!="content"){Toast.makeText(c,tr("Dosya İndirilenler klasöründe.","File is in Downloads."),Toast.LENGTH_SHORT).show();return}
        runCatching{
            c.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri,r.mime.ifBlank{"application/octet-stream"})
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or if(c is android.app.Activity)0 else Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure{Toast.makeText(c,tr("Bu dosya için uygun uygulama yok.","No app can open this file."),Toast.LENGTH_SHORT).show()}
    }
    fun bytes(n:Long):String=when{
        n<0->"?"
        n<1024->"${n} B"
        n<1024*1024->String.format(Locale.US,"%.1f KB",n/1024.0)
        n<1024L*1024*1024->String.format(Locale.US,"%.1f MB",n/(1024.0*1024))
        else->String.format(Locale.US,"%.2f GB",n/(1024.0*1024*1024))
    }
}
internal class DownloadBar(private val c:Context,private val wm:WindowManager,private val bounds:()->Rect,private val allowed:()->Boolean,private val open:()->Unit){
    private fun dp(n:Int)=(n*c.resources.displayMetrics.density).toInt()
    private val view=TextView(c).apply{
        gravity=Gravity.CENTER;setTextColor(android.graphics.Color.WHITE);textSize=12f
        setPadding(dp(12),dp(5),dp(12),dp(5));maxLines=1
        setOnClickListener{DownloadCenter.acknowledgeBadge();open()}
    }
    private var attached=false
    private var shownKey:String?=null
    private var closed=false
    private val lp=WindowManager.LayoutParams(-2,dp(32),WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,PixelFormat.TRANSLUCENT).apply{
        gravity=Gravity.TOP or Gravity.RIGHT
        if(Build.VERSION.SDK_INT>=30)setFitInsetsTypes(0)
    }
    private val handler=Handler(Looper.getMainLooper())
    private val expire=Runnable{sync()}
    private val listener:()->Unit={sync()}
    init{DownloadCenter.listen(listener);sync()}
    private fun detach(){
        if(attached)runCatching{wm.removeViewImmediate(view)}.onFailure{
            android.util.Log.w("FloatingBrowser","Download badge detach failed",it)
        }
        attached=false;shownKey=null
    }
    fun sync(){
        if(closed)return
        handler.removeCallbacks(expire)
        val rows=DownloadCenter.rows.toList()
        val active=rows.filter{it.phase.active}
        val now=android.os.SystemClock.elapsedRealtime()
        val badge=DownloadCenter.badge(now)
        val r=DownloadBadge.select(rows,badge,now)
        if(badge!=null)handler.postDelayed(expire,(badge.until-now).coerceAtLeast(1L))
        if(r==null||!allowed()){
            detach()
            if(r!=null)handler.postDelayed(expire,500L)
            return
        }
        // Re-add on a new result so it is above the WebView, dock and reply popup.
        // A normal progress update must not repeatedly detach the overlay.
        val key=r.id+":"+r.phase.name
        if(attached&&shownKey!=key)detach()
        val color=when(r.phase){DownloadPhase.RUNNING,DownloadPhase.CANCELLING->0xFF334E7D;DownloadPhase.DONE->0xFF276247;DownloadPhase.FAILED->0xFF803D3D;DownloadPhase.CANCELLED->0xFF555961}
        view.background=GradientDrawable().apply{setColor(color.toInt());cornerRadius=dp(16).toFloat()}
        val progress=if(r.phase==DownloadPhase.CANCELLING)tr("İptal…","Cancel…") else r.fraction?.let{"%${(it*100).toInt()}"}?:DownloadCenter.bytes(r.bytes)
        view.text=if(r.phase.active)"↓ ${if(active.size>1)"${active.size} · " else ""}$progress" else when(r.phase){
            DownloadPhase.DONE->tr("✓ İndirildi · ${DownloadCenter.bytes(r.bytes)}","✓ Downloaded · ${DownloadCenter.bytes(r.bytes)}")
            DownloadPhase.FAILED->tr("! İndirme başarısız","! Download failed")
            DownloadPhase.CANCELLED->tr("× İptal edildi","× Cancelled")
            else->ui(r.phase.label)
        }
        view.contentDescription=tr("İndirmeler: ","Downloads: ")+ui(r.phase.label)+", "+r.name
        val b=bounds();lp.y=b.top+dp(4)
        // Right gravity offsets relative to the physical right edge.
        lp.x=dp(10)
        val result=runCatching{
            if(!attached){wm.addView(view,lp);attached=true}
            else wm.updateViewLayout(view,lp)
            shownKey=key
        }
        if(result.isFailure){
            android.util.Log.w("FloatingBrowser","Download badge show failed",result.exceptionOrNull())
            detach()
            // Recover from temporary window-manager/overlay state; never revive expired history.
            handler.removeCallbacks(expire)
            handler.postDelayed(expire,500L)
        }
    }
    fun raise(){if(closed)return;detach();sync()}
    fun close(){closed=true;handler.removeCallbacks(expire);DownloadCenter.unlisten(listener);detach()}
}
class DownloadActivity:ComponentActivity(){
    override fun onCreate(savedInstanceState:android.os.Bundle?){
        super.onCreate(savedInstanceState);DownloadCenter.load(this);DownloadCenter.acknowledgeBadge()
        setContent{FloatTheme{
            Surface(color=Ink,modifier=Modifier.fillMaxSize()){
                var filter by remember{mutableStateOf("Tümü")}
                var query by remember{mutableStateOf("")}
                val all=DownloadCenter.rows.toList()
                val visible=all.filter{r->(query.isBlank()||r.name.contains(query,true))&&when(filter){
                    "Aktif"->r.phase.active;"Tamamlanan"->r.phase==DownloadPhase.DONE;"Hatalı"->r.phase==DownloadPhase.FAILED;else->true
                }}
                Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding().padding(16.dp)){
                    Row(verticalAlignment=Alignment.CenterVertically){
                        TextButton(onClick={finish()}){Text("‹")}
                        Text(ui("İndirmeler"),style=MaterialTheme.typography.titleLarge,modifier=Modifier.weight(1f))
                        TextButton(onClick={MediaHistory.open(this@DownloadActivity)}){Text(ui("Medya"))}
                    }
                    Text("${all.count{it.phase.active}} aktif · ${all.count{it.phase==DownloadPhase.DONE}} tamamlanan",color=Muted,fontSize=13.sp)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(query,{query=it},singleLine=true,placeholder={Text(tr("Dosyalarda ara","Search files"))},modifier=Modifier.fillMaxWidth(),shape=RoundedCornerShape(14.dp))
                    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        listOf("Tümü","Aktif","Tamamlanan","Hatalı").forEach{tab->FilterChip(selected=filter==tab,onClick={filter=tab},label={Text(ui(tab))})}
                    }
                    if(visible.isEmpty())Text(tr("Bu bölümde indirme yok.","No downloads in this section."),color=Muted,modifier=Modifier.padding(12.dp))
                    LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(8.dp)){
                        items(visible,key={it.id}){r->
                            Surface(shape=RoundedCornerShape(14.dp),color=Panel){
                                Column(Modifier.fillMaxWidth().padding(12.dp)){
                                    Row(verticalAlignment=Alignment.CenterVertically){
                                        Column(Modifier.weight(1f)){
                                            Text(r.name,maxLines=2,overflow=TextOverflow.Ellipsis,fontSize=14.sp,fontWeight=FontWeight.Medium)
                                            Text(ui(r.phase.label)+" · "+DownloadCenter.bytes(r.bytes)+(if(r.total>0)" / "+DownloadCenter.bytes(r.total)else ""),
                                                color=when(r.phase){DownloadPhase.DONE->Color(0xFF6DE1B5);DownloadPhase.FAILED->Color(0xFFFF8189);else->Accent},fontSize=12.sp)
                                        }
                                        if(r.phase==DownloadPhase.RUNNING)TextButton(onClick={DownloadCenter.cancel(this@DownloadActivity,r.id)}){Text(tr("İptal","Cancel"))}
                                        if(r.phase==DownloadPhase.DONE)TextButton(onClick={DownloadCenter.openFile(this@DownloadActivity,r)}){Text(tr("Aç","Open"))}
                                        if(!r.phase.active)TextButton(onClick={DownloadCenter.forget(this@DownloadActivity,r.id)}){Text("×")}
                                    }
                                    if(r.phase.active){val fraction=r.fraction
                                        if(fraction!=null)LinearProgressIndicator(progress={fraction},modifier=Modifier.fillMaxWidth())
                                        else LinearProgressIndicator(Modifier.fillMaxWidth())
                                    }
                                    if(r.detail.isNotBlank())Text(r.detail,fontSize=11.sp,color=Color.Gray)
                                    if(r.diagnostic.isNotBlank()){
                                        var expanded by remember(r.id){mutableStateOf(r.phase==DownloadPhase.FAILED)}
                                        TextButton(onClick={expanded=!expanded}){Text(if(expanded)tr("Tanılamayı gizle","Hide diagnostics") else tr("İndirme tanılama ›","Download diagnostics ›"),fontSize=12.sp)}
                                        if(expanded)Text(r.diagnostic,fontSize=11.sp,color=Muted)
                                    }
                                }
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        TextButton(onClick={finish()}){Text(tr("‹ Geri","‹ Back"))}
                        Text(tr("× yalnızca kayıt siler; dosya kalır.","× removes only the entry; the file stays."),color=Muted,fontSize=11.sp,modifier=Modifier.weight(1f))
                        TextButton(onClick={MediaHistory.open(this@DownloadActivity)}){Text(tr("Medya ›","Media ›"))}
                    }
                }
            }
        }}
    }
}
