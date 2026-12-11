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
import androidx.compose.foundation.layout.*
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

val Ink=Color(0xFF101113)
val Panel=Color(0xFF1C1E23)
val Accent=Color(0xFFA9BDEB)
fun phaseColor(p:Phase)=when(p) {
    Phase.BUSY -> Color(0xFF88AEFF);Phase.READY -> Color(0xFF6DE1B5);Phase.ACTION -> Color(0xFFF2C47B)
    Phase.ERROR -> Color(0xFFFF8189);else -> Color(0xFF8C909A)
}
@Composable fun FloatTheme(content:@Composable ()->Unit) {
    MaterialTheme(colorScheme=darkColorScheme(primary=Accent,background=Ink,surface=Panel,onSurface=Color(0xFFF2F2F5),
        onBackground=Color(0xFFF2F2F5),secondary=Color(0xFFAFB2BE)),content=content)
}
class MainActivity:ComponentActivity() {
    private var allowed by mutableStateOf(false)
    private var pending:String?=null
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        AutomationSettings.load(this)
        ReplySettings.load(this)
        AppearanceSettings.load(this)
        PageLibrary.load(this)
        pending=intent.dataString
        setContent { FloatTheme {
            var address by remember { mutableStateOf("https://chatgpt.com/") }
            var library by remember{mutableStateOf<String?>(null)}
            androidx.activity.compose.BackHandler(library!=null){library=null}
            Surface(color=Ink,modifier=Modifier.fillMaxSize()) {
                if(library!=null){
                    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(16.dp)){
                        Row(verticalAlignment=Alignment.CenterVertically){
                            TextButton(onClick={library=null}){Text("‹ Ana menü")}
                            Text("Kitaplık",fontSize=20.sp,fontWeight=FontWeight.SemiBold)
                        }
                        LibraryPanel(this@MainActivity,Modifier.weight(1f),initial=library?:"Favoriler",
                            onOpen={url->if(allowed){dispatch("library",url);moveTaskToBack(true)}else open(url)},
                            onArchive={PageLibrary.openArchive(this@MainActivity,it)})
                    }
                }else LazyColumn(contentPadding=PaddingValues(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp),
                    modifier=Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
                    item {
                        Text("FLOATING",fontSize=11.sp,letterSpacing=3.sp,color=Accent,fontWeight=FontWeight.SemiBold)
                        Spacer(Modifier.height(8.dp))
                        Text("Çalışma alanı",style=MaterialTheme.typography.headlineLarge,fontWeight=FontWeight.SemiBold)
                        Text("Sohbetlerin yanında kalsın.",color=Color(0xFF9C9FA8),fontSize=14.sp)
                    }
                    item {
                        if(!allowed) ElevatedCard(onClick={ requestOverlay() }) {
                            Column(Modifier.padding(16.dp)){Text("Yüzen pencere izni",fontWeight=FontWeight.SemiBold)
                                Text("Diğer uygulamaların üzerinde çalışmak için etkinleştir.",fontSize=13.sp)}
                        }
                        OutlinedTextField(address,{address=it},singleLine=true,label={Text("Adres veya arama")},modifier=Modifier.fillMaxWidth())
                        Spacer(Modifier.height(8.dp))
                        Button(onClick={open(normalizeUrl(address))},modifier=Modifier.fillMaxWidth(),shape=RoundedCornerShape(16.dp)){
                            Text("Yeni pencere",Modifier.padding(vertical=5.dp))
                        }
                        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            AssistChip(onClick={open("https://chatgpt.com/")},label={Text("ChatGPT")})
                            AssistChip(onClick={open("https://colab.research.google.com/")},label={Text("Colab")})
                            AssistChip(onClick={open("https://github.com/")},label={Text("GitHub")})
                        }
                    }
                    item {
                        Text("KİTAPLIK",fontSize=11.sp,letterSpacing=2.sp,color=Color(0xFF9C9FA8))
                        OutlinedButton(onClick={DownloadCenter.open(this@MainActivity)},modifier=Modifier.fillMaxWidth()){Text("↓ İndirmeler")}
                        Surface(shape=RoundedCornerShape(16.dp),color=Panel){
                            Column {
                                listOf("Favoriler" to "★","Kayıtlı sayfalar" to "▤","Geçmiş" to "◷").forEachIndexed{i,(label,symbol)->
                                    if(i>0)HorizontalDivider(Modifier.padding(horizontal=14.dp),color=Color(0xFF33353B))
                                    Row(Modifier.fillMaxWidth().clickable{library=label}.padding(14.dp),verticalAlignment=Alignment.CenterVertically){
                                        Text(symbol,color=Accent,fontSize=20.sp)
                                        Spacer(Modifier.width(12.dp))
                                        Text(label,Modifier.weight(1f),fontWeight=FontWeight.Medium)
                                        Text("›",color=Accent,fontSize=20.sp)
                                    }
                                }
                                HorizontalDivider(Modifier.padding(horizontal=14.dp),color=Color(0xFF33353B))
                                Row(Modifier.fillMaxWidth().clickable{MediaHistory.open(this@MainActivity)}.padding(14.dp),verticalAlignment=Alignment.CenterVertically){
                                    Text("▶",color=Accent,fontSize=20.sp);Spacer(Modifier.width(12.dp))
                                    Text("Medya / ekler",Modifier.weight(1f),fontWeight=FontWeight.Medium)
                                    Text("›",color=Accent,fontSize=20.sp)
                                }
                                TextButton(onClick={
                                    val url=normalizeUrl(address)
                                    if(LibraryPolicy.recordable(url))PageLibrary.toggleFavorite(this@MainActivity,url,url)
                                }){Text("Adres kutusundaki sayfayı favorile")}
                            }
                        }
                    }
                    item {
                        Text("PENCERE AYARLARI",fontSize=11.sp,letterSpacing=2.sp,color=Color(0xFF9C9FA8))
                        Spacer(Modifier.height(10.dp))
                        Surface(shape=RoundedCornerShape(20.dp),color=Panel) {
                            Column {
                                val a=AutomationSettings.value
                                AutomationToggle("Dışarı dokununca küçült","Pencereyi mini konumuna döndür.",a.minimizeOutside) {
                                    AutomationSettings.save(this@MainActivity,a.copy(minimizeOutside=it))
                                }
                                HorizontalDivider(Modifier.padding(horizontal=16.dp),color=Color(0xFF33353B))
                                ReplyControls(this@MainActivity)
                                HorizontalDivider(Modifier.padding(horizontal=16.dp),color=Color(0xFF33353B))
                                AppearanceControls(this@MainActivity)
                                HorizontalDivider(Modifier.padding(horizontal=16.dp),color=Color(0xFF33353B))
                                Column(Modifier.padding(16.dp)){
                                    Text("Mikrofon ve kamera",fontWeight=FontWeight.Medium,fontSize=14.sp)
                                    Text("Siteye özel tek seferlik veya kalıcı izin.",fontSize=12.sp,color=Color.Gray)
                                    TextButton(onClick={
                                        RememberedMedia.clear(this@MainActivity)
                                        Toast.makeText(this@MainActivity,"Hatırlanan izinler silindi. Açık sayfayı yenile.",Toast.LENGTH_LONG).show()
                                    }){Text("Hatırlanan site izinlerini temizle")}
                                    TextButton(onClick={startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+packageName)))}){Text("Android uygulama izinleri")}
                                }
                            }
                        }
                    }
                    item { Text("AKTİF OTURUMLAR",fontSize=11.sp,letterSpacing=2.sp,color=Color(0xFF9C9FA8)) }
                    if(BrowserState.sessions.isEmpty()) item { Text("Henüz açık pencere yok.",color=Color.Gray) }
                    items(BrowserState.sessions,key={it.id}) { s ->
                        Surface(shape=RoundedCornerShape(20.dp),color=Panel,modifier=Modifier.fillMaxWidth().clickable{
                            dispatch("expand",id=s.id);moveTaskToBack(true)
                        }) {
                            Row(Modifier.padding(16.dp),verticalAlignment=Alignment.CenterVertically) {
                                Box(Modifier.size(10.dp).background(phaseColor(s.phase),RoundedCornerShape(5.dp)))
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)){Text(s.title,maxLines=1,fontWeight=FontWeight.Medium);Text(s.phase.label,color=phaseColor(s.phase),fontSize=12.sp)}
                                TextButton(onClick={dispatch("close",id=s.id)}) { Text("Kapat") }
                            }
                        }
                    }
                    item {
                        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick={if(allowed){dispatch("restore");moveTaskToBack(true)}else requestOverlay()}){Text("Oturumları aç")}
                            TextButton(onClick={if(BrowserState.sessions.isNotEmpty())dispatch("stop")}){Text("Tümünü kapat")}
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
    override fun onResume(){super.onResume();allowed=Settings.canDrawOverlays(this);if(allowed)pending?.let{pending=null;open(normalizeUrl(it))}}
    override fun onNewIntent(intent:Intent){super.onNewIntent(intent);intent.dataString?.let{open(normalizeUrl(it))}}
    private fun requestOverlay(){startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:"+packageName)))}
    private fun open(url:String){if(!Settings.canDrawOverlays(this)){pending=url;requestOverlay();return};dispatch("open",url);moveTaskToBack(true)}
    private fun dispatch(action:String,url:String?=null,id:String?=null){
        startForegroundService(Intent(this,BrowserService::class.java).setAction(action).putExtra("url",url).putExtra("id",id))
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
    AutomationToggle("Araç çubuğu altta","Adres ve pencere kontrollerini alta taşı.",a.bottomBar){
        AppearanceSettings.save(context,AppearanceSettings.value.copy(bottomBar=it))
    }
    var size by remember(a.miniSize){mutableFloatStateOf(a.miniSize.toFloat())}
    var opacity by remember(a.miniOpacity){mutableFloatStateOf(a.miniOpacity)}
    Column(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=8.dp)){
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            Text("Mini boyutu",fontSize=13.sp);Text("${size.toInt()} dp",color=Accent,fontSize=12.sp)
        }
        Slider(value=size,onValueChange={size=it},valueRange=52f..120f,
            onValueChangeFinished={AppearanceSettings.save(context,AppearanceSettings.value.copy(miniSize=size.toInt()))})
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            Text("Mini opaklığı",fontSize=13.sp);Text("${(opacity*100).toInt()}%",color=Accent,fontSize=12.sp)
        }
        Slider(value=opacity,onValueChange={opacity=it},valueRange=.35f..1f,
            onValueChangeFinished={AppearanceSettings.save(context,AppearanceSettings.value.copy(miniOpacity=opacity))})
        Text("Tüm pencereler",fontWeight=FontWeight.Medium,fontSize=13.sp)
        var zoom by remember(a.zoom){mutableFloatStateOf(a.zoom.toFloat())}
        var width by remember(a.width){mutableFloatStateOf(a.width)}
        var height by remember(a.height){mutableFloatStateOf(a.height)}
        var windowOpacity by remember(a.opacity){mutableFloatStateOf(a.opacity)}
        Text("Sayfa ölçeği: ${zoom.toInt()}%",fontSize=12.sp)
        Slider(value=zoom,onValueChange={zoom=it},valueRange=PageZoom.MIN.toFloat()..PageZoom.MAX.toFloat(),
            onValueChangeFinished={AppearanceSettings.save(context,AppearanceSettings.value.copy(zoom=zoom.toInt()))})
        Text("Genişlik: ${(width*100).toInt()}%",fontSize=12.sp)
        Slider(value=width,onValueChange={width=it},valueRange=.65f..1f,
            onValueChangeFinished={AppearanceSettings.save(context,AppearanceSettings.value.copy(width=width))})
        Text("Yükseklik: ${(height*100).toInt()}%",fontSize=12.sp)
        Slider(value=height,onValueChange={height=it},valueRange=.35f.. .95f,
            onValueChangeFinished={AppearanceSettings.save(context,AppearanceSettings.value.copy(height=height))})
        Text("Pencere opaklığı: ${(windowOpacity*100).toInt()}%",fontSize=12.sp)
        Slider(value=windowOpacity,onValueChange={windowOpacity=it},valueRange=.45f..1f,
            onValueChangeFinished={AppearanceSettings.save(context,AppearanceSettings.value.copy(opacity=windowOpacity))})
    }
}
