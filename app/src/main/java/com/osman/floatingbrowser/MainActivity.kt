package com.osman.floatingbrowser

import android.widget.Toast

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val Ink=Color(0xFF10121A)
val Panel=Color(0xFF1D2130)
val Accent=Color(0xFFB7A5FF)
val Muted=Color(0xFFA0A5B6)
val PrimaryFill=Color(0xFF6651B9)
fun phaseColor(p:Phase)=when(p) {
    Phase.BUSY -> Color(0xFF88AEFF);Phase.READY -> Color(0xFF6DE1B5);Phase.ACTION -> Color(0xFFF2C47B)
    Phase.ERROR -> Color(0xFFFF8189);else -> Color(0xFF8C909A)
}
@Composable fun FloatTheme(content:@Composable ()->Unit) {
    MaterialTheme(colorScheme=darkColorScheme(primary=Accent,background=Ink,surface=Panel,onSurface=Color(0xFFF2F2F5),
        onBackground=Color(0xFFF2F2F5),secondary=Muted,primaryContainer=PrimaryFill,onPrimaryContainer=Color.White,surfaceVariant=Color(0xFF292E40),onSurfaceVariant=Muted)){
        androidx.compose.runtime.CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface,content=content)
    }
}
class MainActivity:ComponentActivity() {
    private var allowed by mutableStateOf(false)
    private var pending:String?=null
    private var stored by mutableStateOf<List<Session>>(emptyList())
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        AutomationSettings.load(this)
        ReplySettings.load(this)
        AppearanceSettings.load(this)
        PageLibrary.load(this)
        pending=intent.dataString
        stored=BrowserState.resumeCandidates(this)
        setContent { FloatTheme {
            var address by rememberSaveable{mutableStateOf("")}
            var page by rememberSaveable{mutableStateOf("Ana sayfa")}
            val tabs=listOf("Ana sayfa" to "⌂","Favoriler" to "☆","Oturumlar" to "▣","İndirmeler" to "↓","Ayarlar" to "⚙")
            val live=orderedSessions(BrowserState.sessions.toList())
            val recent=if(live.isNotEmpty())live else stored
            val ctx=this@MainActivity
            androidx.activity.compose.BackHandler(page!="Ana sayfa"){page="Ana sayfa"}
            Scaffold(containerColor=Ink,bottomBar={
                NavigationBar(containerColor=Panel){
                    tabs.forEach{(name,symbol)->
                        NavigationBarItem(selected=page==name,onClick={if(name=="İndirmeler")DownloadCenter.open(ctx)else page=name},
                            icon={Text(symbol,fontSize=23.sp)},label={Text(ui(name),fontSize=10.sp,maxLines=1)},
                            colors=NavigationBarItemDefaults.colors(indicatorColor=PrimaryFill,selectedIconColor=Color.White,selectedTextColor=Accent))
                    }
                }
            }){insets->
                Column(Modifier.fillMaxSize().padding(insets).imePadding().padding(horizontal=16.dp)){
                    when(page){
                        "Ana sayfa"->LazyColumn(Modifier.weight(1f),contentPadding=PaddingValues(top=12.dp,bottom=12.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                            item{
                                Text("FLOATING BROWSER",color=Accent,fontSize=11.sp,letterSpacing=2.sp,fontWeight=FontWeight.SemiBold)
                                Text(tr("Çalışma alanın","Your workspace"),fontSize=24.sp,fontWeight=FontWeight.SemiBold)
                                Text(tr("Kaldığın yerden devam et.","Pick up where you left off."),color=Muted,fontSize=14.sp)
                            }
                            if(!allowed)item{
                                Surface(color=Panel,shape=RoundedCornerShape(18.dp),onClick={requestOverlay()}){
                                    Column(Modifier.fillMaxWidth().padding(16.dp)){Text(tr("Yüzen pencere izni gerekli","Overlay permission required"),fontWeight=FontWeight.SemiBold);Text(tr("Etkinleştirmek için dokun","Tap to enable"),color=Accent,fontSize=13.sp)}
                                }
                            }
                            item{
                                Text(tr("SON OTURUM","LAST SESSION"),color=Muted,fontSize=11.sp,letterSpacing=1.5.sp)
                                Spacer(Modifier.height(8.dp))
                                val last=recent.firstOrNull()
                                Surface(color=Panel,shape=RoundedCornerShape(20.dp),modifier=Modifier.fillMaxWidth()){
                                    Column(Modifier.padding(16.dp)){
                                        Text(last?.let{miniTitle(it.title)}?:tr("Henüz oturum yok","No sessions yet"),fontSize=19.sp,fontWeight=FontWeight.SemiBold,maxLines=1,overflow=TextOverflow.Ellipsis)
                                        Text(if(last==null)tr("İlk pencereni aç","Open your first window") else "${recent.size} pencere · "+(if(live.isNotEmpty())tr("Canlı oturum","Live session") else tr("Kayıtlı oturum","Saved session")),color=Muted,fontSize=13.sp)
                                        Spacer(Modifier.height(6.dp))
                                        Button(onClick={if(last!=null)resumeWorkspace()else open("https://chatgpt.com/")},modifier=Modifier.fillMaxWidth(),
                                            colors=ButtonDefaults.buttonColors(containerColor=PrimaryFill,contentColor=Color.White),shape=RoundedCornerShape(14.dp)){
                                            Text(if(last!=null)tr("▶ Kaldığın yerden devam et","▶ Resume workspace") else tr("+ ChatGPT'yi aç","+ Open ChatGPT"))
                                        }
                                    }
                                }
                            }
                            item{
                                Text(tr("YENİ PENCERE","NEW WINDOW"),color=Muted,fontSize=11.sp,letterSpacing=1.5.sp)
                                Spacer(Modifier.height(8.dp))
                                OutlinedTextField(address,{address=it},singleLine=true,placeholder={Text(tr("Adres gir veya ara","Enter address or search"))},modifier=Modifier.fillMaxWidth(),shape=RoundedCornerShape(16.dp),
                                    keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(imeAction=androidx.compose.ui.text.input.ImeAction.Go),
                                    keyboardActions=androidx.compose.foundation.text.KeyboardActions(onGo={open(normalizeUrl(address.ifBlank{"https://chatgpt.com/"}))}))

                            }
                            item{
                                Row(verticalAlignment=Alignment.CenterVertically){Text(tr("Hızlı erişim","Quick access"),fontSize=19.sp,fontWeight=FontWeight.SemiBold,modifier=Modifier.weight(1f));TextButton(onClick={page="Favoriler"}){Text(tr("Tümü ›","All ›"))}}
                                WorkspaceShortcuts{url,_->openLibrary(url)}
                            }
                            item{
                                var listTab by remember{mutableStateOf(0)}
                                var showAll by remember(listTab){mutableStateOf(false)}
                                Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(5.dp)){
                                    FilterChip(selected=listTab==0,onClick={listTab=0},label={Text(tr("Son sohbetler","Recent chats"))})
                                    FilterChip(selected=listTab==1,onClick={listTab=1},label={Text(ui("Geçmiş"))})
                                    FilterChip(selected=listTab==2,onClick={listTab=2},label={Text(tr("Görevler","Tasks"))})
                                }
                                if(listTab==0){
                                    val items=recentChatRows(RecentChatCache.rows+localRecentChats(PageLibrary.history),address).take(30)
                                    items.take(if(showAll)30 else 5).forEach{entry->WorkspaceListRow(entry.title){openLibrary(entry.url)}}
                                    if(items.size>5)TextButton(onClick={showAll=!showAll}){Text(if(showAll)tr("Daha az","Show less")else tr("Daha fazla","Show more"))}
                                    TextButton(onClick={if(allowed){dispatch("history");moveTaskToBack(true)}else requestOverlay()}){Text(tr("ChatGPT sohbet ara","Search ChatGPT chats"))}
                                }else if(listTab==1){
                                    val history=newTabHistory(PageLibrary.history,address,30)
                                    history.take(if(showAll)30 else 5).forEach{entry->WorkspaceListRow(entry.title){openLibrary(entry.url)}}
                                    if(history.size>5)TextButton(onClick={showAll=!showAll}){Text(if(showAll)tr("Daha az","Show less")else tr("Daha fazla","Show more"))}
                                }else{
                                    TextButton(onClick={SmartLoopActivity.open(ctx,null)}){Text("Smart Loop")}
                                    Text(tr("${SmartLoops.runs.size} görev","${SmartLoops.runs.size} tasks"),color=Muted)
                                }
                            }
                            item{
                                Text(tr("Araçlar","Tools"),fontSize=19.sp,fontWeight=FontWeight.SemiBold)
                                Spacer(Modifier.height(8.dp))
                                Surface(color=Panel,shape=RoundedCornerShape(18.dp)){
                                    Column{
                                        WorkspaceLink("◷","Geçmiş",tr("Son ziyaret edilen sayfalar","Recently visited pages")){page="Geçmiş"}
                                        HorizontalDivider(color=Ink)
                                        WorkspaceLink("▤","Kayıtlı sayfalar",tr("Çevrimdışı arşiv","Offline archive")){page="Kayıtlı sayfalar"}
                                        HorizontalDivider(color=Ink)
                                        WorkspaceLink("▶",tr("Medya ve ekler","Media and attachments"),tr("Görsel, video ve ses","Images, video and audio")){MediaHistory.open(ctx)}
                                    }
                                }
                            }
                        }
                        "Favoriler","Geçmiş","Kayıtlı sayfalar"->{
                            WorkspaceHeading(page,if(page=="Favoriler")tr("Kaydettiğin bağlantılar","Your saved links") else tr("Sayfa kitaplığı","Page library"))
                            if(page=="Favoriler"){
                                var adding by remember{mutableStateOf(false)}
                                var link by remember{mutableStateOf("")}
                                if(adding){
                                    OutlinedTextField(link,{link=it},label={Text(tr("Bağlantı","Link"))},singleLine=true,modifier=Modifier.fillMaxWidth())
                                    Row{TextButton(onClick={adding=false;link=""}){Text(tr("İptal","Cancel"))};Button(onClick={
                                        val url=normalizeUrl(link)
                                        if(LibraryPolicy.recordable(url)&&PageLibrary.favorites.none{it.url==url})PageLibrary.toggleFavorite(ctx,url,url)
                                        adding=false;link=""
                                    },enabled=link.isNotBlank()){Text(tr("Kaydet","Save"))}}
                                }else OutlinedButton(onClick={adding=true},modifier=Modifier.fillMaxWidth()){Text(tr("+ Bağlantı ekle","+ Add link"))}
                            }
                            LibraryPanel(ctx,Modifier.weight(1f),initial=page,fixedTab=true,onOpen={openLibrary(it)},onArchive={PageLibrary.openArchive(ctx,it)})
                        }
                        "Oturumlar"->LazyColumn(Modifier.weight(1f),contentPadding=PaddingValues(vertical=16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                            item{WorkspaceHeading("Oturumlar",tr("${live.size} canlı pencere · ${if(live.isEmpty())stored.size else 0} geri yüklenebilir","${live.size} live windows · ${if(live.isEmpty())stored.size else 0} restorable"))}
                            item{Button(onClick={resumeWorkspace()},enabled=recent.isNotEmpty(),modifier=Modifier.fillMaxWidth()){Text(tr("▶ Son oturumu aç","▶ Open last session"))}}
                            if(recent.isEmpty())item{Text(tr("Henüz kayıtlı oturum yok.","No saved sessions yet."),color=Muted)}
                            items(recent,key={it.id}){s->
                                Surface(color=Panel,shape=RoundedCornerShape(16.dp)){
                                    Row(Modifier.fillMaxWidth().padding(12.dp),verticalAlignment=Alignment.CenterVertically){
                                        Column(Modifier.weight(1f).clickable{resumeWorkspace(s.id)}){
                                            Text(miniTitle(s.title),maxLines=2,overflow=TextOverflow.Ellipsis,fontWeight=FontWeight.Medium)
                                            Text(s.url,color=Muted,fontSize=11.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                                            Text(if(live.isEmpty())tr("Kayıtlı","Saved") else ui(s.phase.label),color=if(live.isEmpty())Accent else phaseColor(s.phase),fontSize=12.sp)
                                            if(live.isNotEmpty())SmartLoops.visibleRun(s)?.let{task->Text(loopGlyph(task.status)+" Smart Loop · "+runStatus(task)+" "+task.count+"/"+task.spec.maxRuns,color=loopColor(task.status),fontSize=11.sp)}
                                        }
                                        TextButton(onClick={resumeWorkspace(s.id)}){Text(tr("Aç","Open"))}
                                        if(live.isNotEmpty())TextButton(onClick={dispatch("close",id=s.id)}){Text("×")}
                                    }
                                }
                            }
                            item{OutlinedButton(onClick={open("https://chatgpt.com/")},modifier=Modifier.fillMaxWidth()){Text(tr("+ Yeni pencere","+ New window"))}}
                            if(live.isNotEmpty())item{
                                OutlinedButton(onClick={BrowserState.saveWorkspace(ctx);stored=BrowserState.resumeCandidates(ctx);Toast.makeText(ctx,tr("Oturum kaydedildi","Session saved"),Toast.LENGTH_SHORT).show()},modifier=Modifier.fillMaxWidth()){Text(tr("Oturumu kaydet","Save session"))}
                                TextButton(onClick={BrowserState.saveWorkspace(ctx);stored=BrowserState.resumeCandidates(ctx);dispatch("stop")}){Text(tr("Kaydet ve tümünü kapat","Save and close all"))}
                            }
                        }
                        "Ayarlar"->LazyColumn(Modifier.weight(1f),contentPadding=PaddingValues(vertical=16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
                            item{WorkspaceHeading("Ayarlar",tr("Tüm pencerelerde ortak tercihler","Shared preferences for all windows"))}
                            item{SettingsCard(tr("Pencere ve görünüm","Window and appearance")){AppearanceControls(ctx)}}
                            item{SettingsCard(tr("Davranış ve hızlı yanıt","Behavior and quick replies")){
                                val a=AutomationSettings.value
                                AutomationToggle(tr("Dışarı dokununca küçült","Minimize on outside tap"),tr("Pencereyi mini konumuna döndür.","Return the window to its mini position."),a.minimizeOutside){AutomationSettings.save(ctx,a.copy(minimizeOutside=it))}
                                HorizontalDivider(color=Ink)
                                ReplyControls(ctx)
                            }}
                            item{SettingsCard(tr("Gizlilik ve izinler","Privacy and permissions")){
                                Column(Modifier.padding(12.dp)){
                                    Text(tr("Mikrofon ve kamera","Microphone and camera"),fontWeight=FontWeight.Medium)
                                    Text(tr("Siteye özel tek seferlik veya kalıcı izin.","One-time or remembered permission per site."),color=Muted,fontSize=12.sp)
                                    TextButton(onClick={RememberedMedia.clear(ctx);Toast.makeText(ctx,tr("Hatırlanan izinler silindi. Açık sayfayı yenile.","Remembered permissions cleared. Reload the open page."),Toast.LENGTH_LONG).show()}){Text(tr("Hatırlanan izinleri temizle","Clear remembered permissions"))}
                                    TextButton(onClick={startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+packageName)))}){Text(tr("Android uygulama izinleri","Android app permissions"))}
                                }
                            }}
                            item{SettingsCard(tr("İndirme ve medya","Downloads and media")){
                                WorkspaceLink("↓","İndirmeler",tr("Aktarım ve hata tanılama","Transfers and diagnostics")){DownloadCenter.open(ctx)}
                                WorkspaceLink("▶",tr("Medya ve ekler","Media and attachments"),tr("Görüntüleyici ve dosya seçici","Viewer and file picker")){MediaHistory.open(ctx)}
                            }}
                        }
                    }
                }
            }
        } }
        if(Build.VERSION.SDK_INT>=33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),2)
        if(Build.VERSION.SDK_INT<=28 && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE),3)
    }
    override fun onResume(){super.onResume();stored=BrowserState.resumeCandidates(this);allowed=Settings.canDrawOverlays(this);if(allowed)pending?.let{pending=null;open(normalizeUrl(it))}}
    override fun onNewIntent(intent:Intent){super.onNewIntent(intent);intent.dataString?.let{open(normalizeUrl(it))}}
    private fun requestOverlay(){startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:"+packageName)))}
    private fun open(url:String){if(!Settings.canDrawOverlays(this)){pending=url;requestOverlay();return};dispatch("open",url);moveTaskToBack(true)}
    private fun resumeWorkspace(id:String?=null){
        if(!Settings.canDrawOverlays(this)){requestOverlay();return}
        dispatch("resume",id=id);moveTaskToBack(true)
    }
    private fun openLibrary(url:String){
        if(!Settings.canDrawOverlays(this)){open(url);return}
        dispatch("library",url);moveTaskToBack(true)
    }
    private fun dispatch(action:String,url:String?=null,id:String?=null){
        startForegroundService(Intent(this,BrowserService::class.java).setAction(action).putExtra("url",url).putExtra("id",id))
    }
}

@Composable private fun WorkspaceHeading(title:String,subtitle:String){
    Column(Modifier.fillMaxWidth().padding(vertical=14.dp)){
        Text(ui(title),fontSize=26.sp,fontWeight=FontWeight.SemiBold)
        Text(subtitle,color=Muted,fontSize=13.sp)
    }
}
@Composable private fun WorkspaceLink(symbol:String,title:String,subtitle:String,action:()->Unit){
    Row(Modifier.fillMaxWidth().clickable(onClick=action).padding(14.dp),verticalAlignment=Alignment.CenterVertically){
        Box(Modifier.size(40.dp).background(PrimaryFill.copy(alpha=.25f),RoundedCornerShape(12.dp)),contentAlignment=Alignment.Center){Text(symbol,color=Accent,fontSize=22.sp)}
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)){Text(ui(title),fontWeight=FontWeight.Medium);Text(subtitle,color=Muted,fontSize=12.sp)}
        Text("›",color=Accent,fontSize=22.sp)
    }
}
@Composable private fun SettingsCard(title:String,content:@Composable ()->Unit){
    Surface(color=Panel,shape=RoundedCornerShape(18.dp),modifier=Modifier.fillMaxWidth()){
        Column{Text(title,fontWeight=FontWeight.SemiBold,color=Accent,modifier=Modifier.padding(16.dp));HorizontalDivider(color=Ink);content()}
    }
}
@Composable internal fun AutomationToggle(title:String,description:String,checked:Boolean,onChange:(Boolean)->Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=12.dp),verticalAlignment=Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title,fontWeight=FontWeight.Medium,fontSize=14.sp)
            Text(description,color=Color(0xFF9C9FA8),fontSize=12.sp)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked=checked,onCheckedChange=onChange)
    }
}

@Composable internal fun AppearanceControls(context:android.content.Context) {
    val a=AppearanceSettings.value
    AutomationToggle(tr("Araç çubuğu altta","Bottom toolbar"),tr("Adres ve pencere kontrollerini alta taşı.","Move address and window controls to the bottom."),a.bottomBar){
        AppearanceSettings.save(context,AppearanceSettings.value.copy(bottomBar=it))
    }
    var size by remember(a.miniSize){mutableFloatStateOf(a.miniSize.toFloat())}
    var opacity by remember(a.miniOpacity){mutableFloatStateOf(a.miniOpacity)}
    Column(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=8.dp)){
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            Text(tr("Mini boyutu","Mini size"),fontSize=13.sp);Text("${size.toInt()} dp",color=Accent,fontSize=12.sp)
        }
        Slider(value=size,onValueChange={size=it},valueRange=52f..120f,
            onValueChangeFinished={AppearanceSettings.save(context,AppearanceSettings.value.copy(miniSize=size.toInt()))})
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            Text(tr("Mini opaklığı","Mini opacity"),fontSize=13.sp);Text("${(opacity*100).toInt()}%",color=Accent,fontSize=12.sp)
        }
        Slider(value=opacity,onValueChange={opacity=it},valueRange=.10f..1f,
            onValueChangeFinished={AppearanceSettings.save(context,AppearanceSettings.value.copy(miniOpacity=opacity))})
        Text(tr("Tüm pencereler","All windows"),fontWeight=FontWeight.Medium,fontSize=13.sp)
        var zoom by remember(a.zoom){mutableFloatStateOf(a.zoom.toFloat())}
        var width by remember(a.width){mutableFloatStateOf(a.width)}
        var height by remember(a.height){mutableFloatStateOf(a.height)}
        var windowOpacity by remember(a.opacity){mutableFloatStateOf(a.opacity)}
        Text(tr("Sayfa ölçeği: ${zoom.toInt()}%","Page zoom: ${zoom.toInt()}%"),fontSize=12.sp)
        Slider(value=zoom,onValueChange={zoom=it},valueRange=PageZoom.MIN.toFloat()..PageZoom.MAX.toFloat(),
            onValueChangeFinished={AppearanceSettings.save(context,AppearanceSettings.value.copy(zoom=zoom.toInt()))})
        Text(tr("Genişlik: ${(width*100).toInt()}%","Width: ${(width*100).toInt()}%"),fontSize=12.sp)
        Slider(value=width,onValueChange={width=it},valueRange=.65f..1f,
            onValueChangeFinished={AppearanceSettings.save(context,AppearanceSettings.value.copy(width=width))})
        Text(tr("Yükseklik: ${(height*100).toInt()}%","Height: ${(height*100).toInt()}%"),fontSize=12.sp)
        Slider(value=height,onValueChange={height=it},valueRange=.35f.. .95f,
            onValueChangeFinished={AppearanceSettings.save(context,AppearanceSettings.value.copy(height=height))})
        Text(tr("Pencere opaklığı: ${(windowOpacity*100).toInt()}%","Window opacity: ${(windowOpacity*100).toInt()}%"),fontSize=12.sp)
        Slider(value=windowOpacity,onValueChange={windowOpacity=it},valueRange=.45f..1f,
            onValueChangeFinished={AppearanceSettings.save(context,AppearanceSettings.value.copy(opacity=windowOpacity))})
    }
}

@Composable private fun WorkspaceListRow(title:String,onClick:()->Unit){
    Surface(onClick=onClick,color=Panel,shape=RoundedCornerShape(8.dp),modifier=Modifier.fillMaxWidth().padding(vertical=2.dp)){
        Row(Modifier.heightIn(min=42.dp).padding(horizontal=10.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically){
            Text(title,modifier=Modifier.weight(1f),maxLines=1,overflow=TextOverflow.Ellipsis,fontSize=13.sp)
            Text("›",color=Accent,fontSize=18.sp)
        }
    }
}
