package com.osman.floatingbrowser

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.compose.runtime.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.util.Locale

object LibraryPolicy {
    const val MAX_HISTORY=300
    const val MAX_FAVORITES=500
    const val MAX_ARCHIVES=40
    const val MAX_ARCHIVE_BYTES=100L*1024*1024
    const val MAX_TOTAL_BYTES=300L*1024*1024
    fun recordable(url:String):Boolean{
        if(url.length>8192)return false
        val u=runCatching{URI(url)}.getOrNull()?:return false
        val host=u.host?.lowercase(Locale.ROOT)?:return false
        if(u.scheme!="https"||u.rawUserInfo!=null)return false
        if(host in setOf("auth.openai.com","auth0.openai.com","accounts.google.com","login.microsoftonline.com","login.live.com","appleid.apple.com"))return false
        if(u.path.orEmpty().split('/').any{it.lowercase(Locale.ROOT) in setOf("auth","oauth","oauth2","login","logout","callback","signin","sign-in")})return false
        val sensitive=setOf("token","access_token","id_token","refresh_token","code","state","session_token","password","signature","sig","key","api_key")
        return u.query.orEmpty().split('&').none{it.substringBefore('=').lowercase(Locale.ROOT) in sensitive}&&
            u.fragment.orEmpty().split('&').none{it.substringBefore('=').lowercase(Locale.ROOT) in sensitive}
    }
    fun validId(id:String)=id.matches(Regex("[a-f0-9-]{36}"))
}
data class LibraryEntry(val id:String,val url:String,val title:String,val time:Long)
internal fun cleanShortcutName(name:String):String = name.trim().take(80)
object PageLibrary {
    // User labels are independent of webpage titles and apply to built-in links too.
    private val shortcutNames=mutableStateMapOf<String,String>()
    private const val SHORTCUT_NAMES="shortcut_names"
    fun shortcutName(url:String,fallback:String):String=shortcutNames[url]?:fallback
    fun renameShortcut(c:Context,url:String,name:String):Boolean{
        load(c)
        if(!LibraryPolicy.recordable(url))return false
        val label=cleanShortcutName(name)
        if(label.isEmpty())shortcutNames.remove(url)
        else{
            if(url !in shortcutNames&&shortcutNames.size>=LibraryPolicy.MAX_FAVORITES+5)return false
            shortcutNames[url]=label
        }
        val data=JSONObject()
        shortcutNames.forEach{(k,v)->data.put(k,v)}
        prefs(c).edit().putString(SHORTCUT_NAMES,data.toString()).apply()
        return true
    }
    val favorites=mutableStateListOf<LibraryEntry>()
    val history=mutableStateListOf<LibraryEntry>()
    val archives=mutableStateListOf<LibraryEntry>()
    private var loaded=false
    private fun prefs(c:Context)=c.getSharedPreferences("page_library",0)
    fun load(c:Context){
        if(loaded)return
        loaded=true
        fun read(key:String,target:MutableList<LibraryEntry>,limit:Int){
            runCatching{
                val a=JSONArray(prefs(c).getString(key,"[]"))
                for(i in 0 until minOf(a.length(),limit)){
                    val o=a.optJSONObject(i)?:continue
                    val url=o.optString("url");val id=o.optString("id")
                    if(LibraryPolicy.recordable(url)&&(key!="archives"||LibraryPolicy.validId(id)&&archiveFile(c,id)?.isFile==true))
                        target.add(LibraryEntry(id,url,o.optString("title",url).take(180),o.optLong("time")))
                }
            }
        }
        read("favorites",favorites,LibraryPolicy.MAX_FAVORITES);read("history",history,LibraryPolicy.MAX_HISTORY)
        read("archives",archives,LibraryPolicy.MAX_ARCHIVES)
        runCatching{
            val names=JSONObject(prefs(c).getString(SHORTCUT_NAMES,"{}")?:"{}")
            val keys=names.keys()
            while(keys.hasNext()&&shortcutNames.size<LibraryPolicy.MAX_FAVORITES+5){
                val url=keys.next();val label=cleanShortcutName(names.optString(url))
                if(LibraryPolicy.recordable(url)&&label.isNotEmpty())shortcutNames[url]=label
            }
        }
    }
    private fun persist(c:Context,key:String,entries:List<LibraryEntry>){
        val a=JSONArray()
        entries.forEach{e->a.put(JSONObject().put("id",e.id).put("url",e.url).put("title",e.title).put("time",e.time))}
        prefs(c).edit().putString(key,a.toString()).apply()
    }
    private fun entry(url:String,title:String,id:String=url)=LibraryEntry(id,url,title.trim().take(180).ifBlank{url},System.currentTimeMillis())
    fun visit(c:Context,url:String,title:String){
        load(c);if(!LibraryPolicy.recordable(url))return
        val old=history.firstOrNull{it.url==url}
        if(history.firstOrNull()?.url==url&&old!=null){
            if(title.isNotBlank()&&old.title!=title)updateTitle(c,url,title)
            return
        }
        history.removeAll{it.url==url};history.add(0,entry(url,title))
        while(history.size>LibraryPolicy.MAX_HISTORY)history.removeAt(history.lastIndex)
        persist(c,"history",history)
    }
    fun updateTitle(c:Context,url:String,title:String){
        if(title.isBlank())return
        for((key,list) in listOf("history" to history,"favorites" to favorites)){
            val i=list.indexOfFirst{it.url==url}
            if(i>=0&&list[i].title!=title.take(180)){
                list[i]=list[i].copy(title=title.take(180));persist(c,key,list)
            }
        }
    }
    fun toggleFavorite(c:Context,url:String,title:String){
        load(c);if(!LibraryPolicy.recordable(url))return
        val removed=favorites.removeAll{it.url==url}
        if(!removed){
            if(favorites.size>=LibraryPolicy.MAX_FAVORITES){Toast.makeText(c,tr("Favori sınırı dolu.","Favorite limit reached."),Toast.LENGTH_SHORT).show();return}
            favorites.add(0,entry(url,title))
        }
        persist(c,"favorites",favorites)
        Toast.makeText(c,if(removed)tr("Favoriden çıkarıldı.","Removed from favorites.") else tr("Favorilere eklendi.","Added to favorites."),Toast.LENGTH_SHORT).show()
    }
    fun archiveFile(c:Context,id:String):File?{
        if(!LibraryPolicy.validId(id))return null
        val dir=File(c.filesDir,"saved_pages")
        if(!dir.isDirectory&&!dir.mkdirs())return null
        return File(dir,id+".mht")
    }
    private fun archiveBytes(c:Context)=archives.sumOf{archiveFile(c,it.id)?.length()?:0L}
    fun canSave(c:Context):Boolean {load(c);return archives.size<LibraryPolicy.MAX_ARCHIVES&&archiveBytes(c)<LibraryPolicy.MAX_TOTAL_BYTES}
    fun addArchive(c:Context,id:String,url:String,title:String):Boolean{
        val file=archiveFile(c,id)?:return false
        val length=file.length()
        if(!LibraryPolicy.recordable(url)||!canSave(c)||length !in 1..LibraryPolicy.MAX_ARCHIVE_BYTES||length>LibraryPolicy.MAX_TOTAL_BYTES-archiveBytes(c))return false
        archives.add(0,entry(url,title,id));persist(c,"archives",archives);return true
    }
    fun remove(c:Context,tab:String,e:LibraryEntry){
        when(tab){
            "Favoriler"->{favorites.removeAll{it.id==e.id};persist(c,"favorites",favorites)}
            "Geçmiş"->{history.removeAll{it.id==e.id};persist(c,"history",history)}
            "Kayıtlı sayfalar"->{archiveFile(c,e.id)?.delete();archives.removeAll{it.id==e.id};persist(c,"archives",archives)}
        }
    }
    fun clearHistory(c:Context){history.clear();persist(c,"history",history)}
    fun exportArchive(c:Context,id:String){
        val entry=archives.firstOrNull{it.id==id}?:return
        val file=archiveFile(c,id)
        if(file==null||!file.isFile){Toast.makeText(c,tr("Kayıtlı dosya bulunamadı.","Saved file not found."),Toast.LENGTH_SHORT).show();return}
        Downloads.exportArchive(c.applicationContext,file,entry.title)
        Toast.makeText(c,tr("Downloads'a aktarılıyor. Sonucu İndirmeler'den kontrol et.","Exporting to Downloads. Check the result in Downloads."),Toast.LENGTH_SHORT).show()
    }
    fun openArchive(c:Context,id:String){
        if(archives.none{it.id==id}||archiveFile(c,id)?.isFile!=true)return
        runCatching{c.startActivity(Intent(c,ArchiveActivity::class.java).putExtra("id",id).addFlags(if(c is Activity)0 else Intent.FLAG_ACTIVITY_NEW_TASK))}
            .onFailure{Toast.makeText(c,tr("Kayıt açılamadı.","Could not open archive."),Toast.LENGTH_SHORT).show()}
    }
}
@Composable internal fun LibraryPanel(context:Context,modifier:Modifier=Modifier,initial:String="Favoriler",fixedTab:Boolean=false,onOpen:(String)->Unit,onArchive:(String)->Unit){
    var tab by remember(initial){mutableStateOf(initial)}
    var clear by remember{mutableStateOf(false)}
    var query by remember{mutableStateOf("")}
    val entries=when(tab){"Geçmiş"->PageLibrary.history;"Kayıtlı sayfalar"->PageLibrary.archives;else->PageLibrary.favorites}
    Column(modifier.fillMaxWidth()){
        if(!fixedTab)Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
            listOf("Favoriler","Kayıtlı sayfalar","Geçmiş").forEach{name->FilterChip(selected=tab==name,onClick={tab=name;query=""},label={Text(ui(name))})}
        }
        OutlinedTextField(value=query,onValueChange={query=it},singleLine=true,label={Text(tr("Ara","Search"))},modifier=Modifier.fillMaxWidth())
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Text(tr("${entries.size} kayıt","${entries.size} entries"),fontSize=12.sp,color=Color.Gray,modifier=Modifier.weight(1f))
            if(tab=="Geçmiş")TextButton(onClick={clear=true},enabled=entries.isNotEmpty()){Text(tr("Geçmişi temizle","Clear history"))}
        }
        LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(6.dp)){
            val filtered=entries.filter{query.isBlank()||it.title.contains(query,true)||it.url.contains(query,true)}
            if(filtered.isEmpty())item{Text(tr("Henüz kayıt yok.","No entries yet."),color=Color.Gray,modifier=Modifier.padding(12.dp))}
            items(filtered,key={it.id}){e->
                Surface(color=Panel,shape=RoundedCornerShape(12.dp)){
                    Row(Modifier.fillMaxWidth().padding(8.dp),verticalAlignment=Alignment.CenterVertically){
                        Column(Modifier.weight(1f).clickable{if(tab=="Kayıtlı sayfalar")onArchive(e.id)else onOpen(e.url)}.padding(6.dp)){
                            Text(e.title,fontWeight=FontWeight.Medium,maxLines=2,overflow=TextOverflow.Ellipsis,fontSize=13.sp)
                            Text(e.url,maxLines=1,overflow=TextOverflow.Ellipsis,fontSize=11.sp,color=Color.Gray)
                            if(tab!="Favoriler")Text(java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT,java.text.DateFormat.SHORT).format(java.util.Date(e.time)),fontSize=10.sp,color=Color.Gray)
                        }
                        if(tab=="Kayıtlı sayfalar")TextButton(onClick={PageLibrary.exportArchive(context,e.id)},contentPadding=PaddingValues(horizontal=6.dp)){Text(tr("Dışa aktar","Export"),fontSize=11.sp)}
                        TextButton(onClick={PageLibrary.remove(context,tab,e)}){Text(tr("Sil","Delete"))}
                    }
                }
            }
        }
    }
    if(clear)AlertDialog(onDismissRequest={clear=false},title={Text(tr("Geçmiş temizlensin mi?","Clear history?"))},text={Text(tr("Favoriler ve kayıtlı sayfalar korunacak.","Favorites and saved pages will be kept."))},
        confirmButton={TextButton(onClick={PageLibrary.clearHistory(context);clear=false}){Text(tr("Temizle","Clear"))}},
        dismissButton={TextButton(onClick={clear=false}){Text(tr("İptal","Cancel"))}})
}
// Separate offline viewer: no JavaScript, network, content-provider access or navigation.
class ArchiveActivity:Activity(){
    private var browser:WebView?=null
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState);PageLibrary.load(this)
        val id=intent.getStringExtra("id").orEmpty()
        val e=PageLibrary.archives.firstOrNull{it.id==id}
        val file=PageLibrary.archiveFile(this,id)
        if(e==null||file==null||!file.isFile){finish();return}
        val archiveUrl=Uri.fromFile(file).toString()
        val root=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
        root.addView(TextView(this).apply{
            text="‹  ${e.title}  ·  "+tr("Çevrimdışı","Offline");setPadding(24,24,24,24);setOnClickListener{finish()}
        },LinearLayout.LayoutParams(-1,-2))
        val w=WebView(this);browser=w
        w.settings.apply{
            javaScriptEnabled=false;blockNetworkLoads=true;allowContentAccess=false;allowFileAccess=true
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs=false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs=false
            builtInZoomControls=true;displayZoomControls=false
        }
        w.webViewClient=object:WebViewClient(){
            override fun shouldOverrideUrlLoading(view:WebView,request:WebResourceRequest)=true
            override fun shouldInterceptRequest(view:WebView,request:WebResourceRequest):WebResourceResponse? =
                if(request.url.toString()==archiveUrl||request.url.scheme in setOf("data","cid","about"))null
                else WebResourceResponse("text/plain","UTF-8",java.io.ByteArrayInputStream(byteArrayOf()))
        }
        root.addView(w,LinearLayout.LayoutParams(-1,0,1f));setContentView(root);w.loadUrl(archiveUrl)
    }
    override fun onDestroy(){browser?.let{(it.parent as? android.view.ViewGroup)?.removeView(it);it.destroy()};browser=null;super.onDestroy()}
}
