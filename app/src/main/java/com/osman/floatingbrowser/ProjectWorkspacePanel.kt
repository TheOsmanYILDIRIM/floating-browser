package com.osman.floatingbrowser

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

private class ProjectReader {
    private data class Cached(val etag:String?,val text:String)
    private val cache=mutableMapOf<String,Cached>()
    @Synchronized fun read(url:String):String {
        val conn=URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout=8000;conn.readTimeout=8000;conn.instanceFollowRedirects=false
        conn.setRequestProperty("Accept","text/plain")
        cache[url]?.etag?.let{conn.setRequestProperty("If-None-Match",it)}
        try{
            if(conn.responseCode==304)return cache[url]?.text?:error("Önbellek yok")
            require(conn.responseCode==200){"GitHub HTTP "+conn.responseCode}
            val text=conn.inputStream.bufferedReader(Charsets.UTF_8).use{reader->
                val out=StringBuilder();val buf=CharArray(4096)
                while(true){val n=reader.read(buf);if(n<0)break;require(out.length+n<=128000){"Dosya fazla büyük"};out.append(buf,0,n)}
                out.toString()
            }
            cache[url]=Cached(conn.getHeaderField("ETag"),text)
            return text
        }finally{conn.disconnect()}
    }
}
private data class ProjectSnapshot(val tasks:ProjectTasks,val results:Map<String,ProjectResult>,val faults:Map<String,String>)
@Composable
internal fun ProjectWorkspacePanel(context:Context,chatUrl:String,onDiagnostics:()->Unit,onContext:()->Unit){
    val prefs=remember(context){context.getSharedPreferences("project_workspace_v3",Context.MODE_PRIVATE)}
    var link by remember(chatUrl){mutableStateOf(prefs.getString("link:"+chatUrl,"").orEmpty())}
    var saved by remember(chatUrl){mutableStateOf(prefs.getString("link:"+chatUrl,"").orEmpty())}
    var mode by remember(chatUrl){mutableStateOf(runCatching{ProjectMode.valueOf(prefs.getString("mode:"+chatUrl,"SEMI")!!)}.getOrDefault(ProjectMode.SEMI))}
    var running by remember(chatUrl){mutableStateOf(false)}
    var refresh by remember(chatUrl){mutableStateOf(0)}
    var snapshot by remember(chatUrl){mutableStateOf<ProjectSnapshot?>(null)}
    var error by remember(chatUrl){mutableStateOf("")}
    var busy by remember(chatUrl){mutableStateOf(false)}
    val location=remember(saved){ProjectMessages.parseLocation(saved)}
    val reader=remember(saved){ProjectReader()}
    fun copy(text:String){
        (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Floating Browser",text))
        Toast.makeText(context,"Mesaj kopyalandı; sohbeti açıp gönder.",Toast.LENGTH_SHORT).show()
    }
    LaunchedEffect(location,mode,running,refresh){
        val project=location?:return@LaunchedEffect
        if(!running&&refresh==0)return@LaunchedEffect
        do{
            busy=true;error=""
            try{
                snapshot=withContext(Dispatchers.IO){
                    val tasks=ProjectMarkdown.tasks(reader.read(project.raw("Gorevler.md")))
                    val results=mutableMapOf<String,ProjectResult>();val faults=mutableMapOf<String,String>()
                    for(a in tasks.assignments){
                        try{results[a.agent]=ProjectMarkdown.result(reader.read(project.raw("Sonuclar/"+a.agent+".md")),a.agent,tasks.round)}
                        catch(e:Exception){faults[a.agent]=e.message.orEmpty().take(100)}
                    }
                    ProjectSnapshot(tasks,results,faults)
                }
            }catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(e:Exception){snapshot=null;error=e.message.orEmpty().take(160)}
            finally{busy=false}
            if(!running||mode==ProjectMode.MANUAL)break
            delay(60000)
        }while(true)
    }
    Column(Modifier.fillMaxWidth().padding(6.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
        Text("Proje hazırlığı",color=Color.White,fontSize=15.sp)
        Text("Mevcut sohbetle planla; görev bağlantısı hazır olduğunda buraya ekle.",color=Color.LightGray,fontSize=11.sp)
        OutlinedButton(onClick={copy(ProjectMessages.setup())}){Text("Başlangıç mesajını kopyala")}
        OutlinedTextField(value=link,onValueChange={link=it},label={Text("GitHub görev dosyası bağlantısı")},singleLine=true,modifier=Modifier.fillMaxWidth())
        Text("Yalnız herkese açık GitHub dosyaları okunur. Özel veri yayınlama.",fontSize=11.sp,color=Color.LightGray)
        OutlinedButton(enabled=ProjectMessages.parseLocation(link)!=null,onClick={
            running=false;refresh=0;saved=link.trim();prefs.edit().putString("link:"+chatUrl,saved).apply();snapshot=null;error=""
        }){Text("Projeyi bağla")}
        if(location!=null){
            for(m in ProjectMode.values())Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){
                RadioButton(selected=mode==m,onClick={mode=m;prefs.edit().putString("mode:"+chatUrl,m.name).apply()})
                Text(m.label,color=Color.White,modifier=Modifier.padding(top=12.dp))
            }
            Text("Otomatik ve yarı otomatik takip panel açıkken çalışır. Sohbet gönderimi manueldir.",fontSize=11.sp,color=Color.LightGray)
            Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){
                OutlinedButton(onClick={running=!running;if(running)refresh++ else refresh=0}){Text(if(running)"Duraklat" else "Başlat")}
                OutlinedButton(onClick={refresh++}){Text("Kontrol et")}
            }
            if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
            if(error.isNotBlank())Text(error,color=Color(0xFFFF7585))
            snapshot?.let{snap->
                Text("Çalışma turu: "+snap.tasks.round,color=Color.White)
                for(a in snap.tasks.assignments){
                    val state=snap.results[a.agent]?.state?:ProjectTaskState.UNKNOWN
                    val tint=when(state){
                        ProjectTaskState.DONE->Color(0xFF72E4CE)
                        ProjectTaskState.ERROR->Color(0xFFFF7585)
                        ProjectTaskState.WORKING->Color(0xFF90BFFF)
                        else->Color(0xFFFFC477)
                    }
                    Column(Modifier.fillMaxWidth().background(tint.copy(alpha=.12f),RoundedCornerShape(8.dp)).padding(8.dp)){
                        Text(a.agent+" · "+state.label,color=tint)
                        Text(a.task,color=Color.White,fontSize=12.sp)
                        Text(snap.faults[a.agent]?:if(state==ProjectTaskState.DONE)"Sonuç kaydı doğrulandı" else "Beklenen: güncel sonuç kaydı",color=Color.LightGray,fontSize=11.sp)
                        TextButton(onClick={copy(ProjectMessages.agent(location,a.agent))}){Text("Görev mesajını kopyala")}
                    }
                }
                if(ProjectMarkdown.allDone(snap.tasks,snap.results))Text("Tüm güncel sonuç kayıtları tamamlandı.",color=Color(0xFF72E4CE))
                OutlinedButton(onClick={copy(ProjectMessages.review(location))}){Text("Değerlendirme mesajını kopyala")}
            }
        }
        TextButton(onClick=onDiagnostics){Text("Mevcut teşhis kaydını dışa aktar")}
        TextButton(onClick=onContext){Text("Sohbet bağlamını taşı")}
    }
}
