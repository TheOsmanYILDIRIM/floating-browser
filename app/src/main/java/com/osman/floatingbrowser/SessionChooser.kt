package com.osman.floatingbrowser

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.view.Gravity
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.*
import androidx.savedstate.*

internal fun shouldOpenMiniOnRelease(moved:Boolean,longPressed:Boolean,released:Boolean):Boolean =
    released&&!moved&&!longPressed

internal fun newTabHistory(entries:List<LibraryEntry>,query:String,limit:Int=30):List<LibraryEntry>{
    val q=query.trim()
    return entries.asSequence().filter{LibraryPolicy.recordable(it.url)}
        .filter{q.isEmpty()||it.title.contains(q,ignoreCase=true)||it.url.contains(q,ignoreCase=true)}
        .distinctBy{it.url}.take(limit.coerceIn(0,LibraryPolicy.MAX_HISTORY)).toList()
}

internal fun recentChatKey(url:String):String?{
    val u=runCatching{java.net.URI(url)}.getOrNull()?:return null
    if(u.scheme!="https"||u.host !in setOf("chatgpt.com","chat.openai.com")||
        u.rawUserInfo!=null||u.port !in listOf(-1,443)||!LibraryPolicy.recordable(url))return null
    val match=Regex("^/(?:g/[A-Za-z0-9_-]+/)?c/([A-Za-z0-9_-]+)/?$").matchEntire(u.rawPath.orEmpty())?:return null
    return match.groupValues[1].takeUnless{it=="new"}
}
internal data class RecentChat(val title:String,val url:String)
internal data class RecentChatSnapshot(val rows:List<RecentChat> = emptyList(),val sourceId:String?=null,val fresh:Boolean=false,val failure:Boolean=false)
internal fun localRecentChats(history:List<LibraryEntry>):List<RecentChat> =
    recentChatRows(history.map{RecentChat(it.title,it.url)},"")
internal fun recentChatRows(entries:List<RecentChat>,query:String):List<RecentChat> =
    entries.asSequence().filter{recentChatKey(it.url)!=null}
        .filter{query.isBlank()||it.title.contains(query.trim(),true)||it.url.contains(query.trim(),true)}
        .distinctBy{recentChatKey(it.url)}.take(30).toList()
internal object RecentChatCache {
    var rows by mutableStateOf(emptyList<RecentChat>())
        private set
    fun update(items:List<RecentChat>){if(items.isNotEmpty())rows=recentChatRows(items,"")}
    fun clear(){rows=emptyList()}
}
@Composable internal fun WorkspaceShortcuts(enabled:Boolean=true,editing:Boolean=false,selected:String?=null,onClick:(String,String)->Unit){
    val defaults=listOf("ChatGPT" to "https://chatgpt.com/","Google" to "https://www.google.com/","GitHub" to "https://github.com/","Colab" to "https://colab.research.google.com/","Drive" to "https://drive.google.com/")
    val links=(PageLibrary.favorites.map{it.title to it.url}+defaults).distinctBy{it.second}
    LazyRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
        items(links,key={it.second}){(title,url)->
            val label=PageLibrary.shortcutName(url,title)
            Surface(onClick={onClick(url,label)},enabled=enabled||editing,modifier=Modifier.width(82.dp),shape=RoundedCornerShape(10.dp),color=if(editing&&selected==url)Accent.copy(alpha=.22f) else Ink){
                Column(Modifier.padding(horizontal=6.dp,vertical=6.dp),horizontalAlignment=Alignment.CenterHorizontally){
                    Text(if(editing)"✎" else label.take(1).uppercase(),color=Accent,fontSize=21.sp,fontWeight=FontWeight.Bold)
                    Text(label,maxLines=1,overflow=TextOverflow.Ellipsis,fontSize=11.sp)
                }
            }
        }
    }
}
internal data class SessionCard(val session:Session,val preview:ImageBitmap?)
private class ChooserOwner:LifecycleOwner,ViewModelStoreOwner,SavedStateRegistryOwner{
    private val life=LifecycleRegistry(this)
    private val saved=SavedStateRegistryController.create(this)
    override val lifecycle:Lifecycle get()=life
    override val viewModelStore=ViewModelStore()
    override val savedStateRegistry get()=saved.savedStateRegistry
    init{saved.performAttach();saved.performRestore(null);life.currentState=Lifecycle.State.RESUMED}
    fun close(){life.currentState=Lifecycle.State.DESTROYED;viewModelStore.clear()}
}

/** One transient native overlay. Existing WebViews remain attached and untouched. */
internal class SessionChooser(
    private val context:Context,private val wm:WindowManager,bounds:Rect,initial:List<SessionCard>,
    private val startShortcuts:Boolean,private val canAdd:()->Boolean,
    private val capture:(String)->ImageBitmap?,private val onDismiss:()->Unit,
    private val onSelect:(String)->Unit,private val onRemove:(String)->Unit,private val onNew:(String)->Unit,
    private val recoverySlot:String?=null,private val onRecover:(()->Unit)?=null
){
    private val owner=ChooserOwner()
    private val cards=mutableStateListOf<SessionCard>().apply{addAll(initial)}
    private val view=ComposeView(context)
    private val root=object:FrameLayout(context){
        override fun dispatchKeyEvent(event:KeyEvent):Boolean{
            if(event.keyCode==KeyEvent.KEYCODE_BACK&&event.action==KeyEvent.ACTION_UP){onDismiss();return true}
            return super.dispatchKeyEvent(event)
        }
    }
    private var attached=false
    private var closed=false
    private var previewsLoaded=false
    private var previewTask:Runnable?=null
    private val lp=WindowManager.LayoutParams(bounds.width().coerceAtLeast(1),bounds.height().coerceAtLeast(1),
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT).apply{
        gravity=Gravity.TOP or Gravity.LEFT;x=bounds.left;y=bounds.top
        softInputMode=WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        if(Build.VERSION.SDK_INT>=30)setFitInsetsTypes(0)
    }
    fun show():Boolean{
        root.setViewTreeLifecycleOwner(owner);root.setViewTreeViewModelStoreOwner(owner);root.setViewTreeSavedStateRegistryOwner(owner)
        root.addView(view,FrameLayout.LayoutParams(-1,-1))
        view.setContent{FloatTheme{Content()}}
        return runCatching{wm.addView(root,lp);attached=true;if(!startShortcuts)loadPreviews();true}.getOrDefault(false)
    }
    fun close(){
        if(closed)return
        closed=true
        previewTask?.let{root.removeCallbacks(it)};previewTask=null
         if(attached)runCatching{wm.removeViewImmediate(root)}
        attached=false;view.disposeComposition();cards.clear();owner.close()
    }
    fun removeCard(id:String){cards.removeAll{it.session.id==id}}
    private fun loadPreviews(){
        if(previewsLoaded)return
        previewsLoaded=true
        val ids=cards.map{it.session.id}
        var next=0
        val task=object:Runnable{
            override fun run(){
                if(closed||!attached||next>=ids.size){previewTask=null;return}
                val id=ids[next++]
                val i=cards.indexOfFirst{it.session.id==id}
                if(i>=0)cards[i]=cards[i].copy(preview=capture(id))
                // At most one UI-thread draw per frame. Never draw a WebView
                // from a worker thread or touch it after the chooser closes.
                if(next<ids.size)root.postOnAnimation(this)else previewTask=null
            }
        }
        previewTask=task;root.postOnAnimation(task)
    }
    @Composable private fun Content(){
        var shortcuts by remember{mutableStateOf(startShortcuts)}
        var tasks by remember{mutableStateOf(false)}
        var address by remember{mutableStateOf("")}
        var historyLimit by remember{mutableIntStateOf(30)}
        var editingNames by remember{mutableStateOf(false)}
        var renameUrl by remember{mutableStateOf<String?>(null)}
        var renameText by remember{mutableStateOf("")}
        var renameError by remember{mutableStateOf(false)}
        if(tasks){
            Surface(color=Ink,modifier=Modifier.fillMaxSize().imePadding()){
                LoopQuickPanel(context,cards.map{it.session}.filter{recentChatKey(it.url)!=null},null,onClose={tasks=false})
            }
            return
        }
        BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black.copy(alpha=.48f)).imePadding()){
            Box(Modifier.fillMaxSize().clickable(onClickLabel=tr("Paneli kapat","Close panel"),onClick=onDismiss))
            val inset=if(maxHeight<300.dp)4.dp else 10.dp
            val panelHeight=(maxHeight-inset*2).coerceAtLeast(1.dp)
            Surface(modifier=Modifier.align(if(shortcuts)Alignment.BottomCenter else Alignment.Center)
                .padding(inset).widthIn(max=440.dp).fillMaxWidth().then(if(shortcuts)Modifier.height(panelHeight) else Modifier.heightIn(max=panelHeight)),
                color=Panel,shape=RoundedCornerShape(24.dp),tonalElevation=4.dp){
                Column(Modifier.then(if(shortcuts)Modifier.fillMaxHeight() else Modifier.verticalScroll(rememberScrollState())).padding(if(panelHeight<280.dp)6.dp else 10.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Text(if(shortcuts)tr("Yeni sekme","New tab") else tr("Açık pencereler","Open windows"),fontSize=19.sp,fontWeight=FontWeight.SemiBold,modifier=Modifier.weight(1f))
                        if(shortcuts&&(panelHeight>=280.dp||editingNames))TextButton(onClick={editingNames=!editingNames;renameUrl=null;renameError=false},contentPadding=PaddingValues(horizontal=6.dp)){Text(if(editingNames)tr("Bitti","Done") else tr("Düzenle","Edit"),fontSize=12.sp)}
                        TextButton(onClick=onDismiss){Text(tr("Kapat","Close"))}
                    }
                    if(shortcuts){
                        if(panelHeight>=280.dp||editingNames&&renameUrl==null){
                            WorkspaceShortcuts(canAdd(),editingNames,renameUrl){url,label->
                                if(editingNames){renameUrl=url;renameText=label;renameError=false}else onNew(url)
                            }
                        }
                        if(editingNames){
                            val selected=renameUrl
                            if(selected==null)Text(tr("Adını değiştirmek istediğin kısayola dokun.","Tap the shortcut to rename."),color=Muted,fontSize=12.sp)
                            else{
                                fun saveName(name:String){
                                    if(PageLibrary.renameShortcut(context,selected,name)){renameUrl=null;renameError=false}
                                    else renameError=true
                                }
                                OutlinedTextField(renameText,{renameText=it.take(80);renameError=false},singleLine=true,label={Text(tr("Kısayol adı","Shortcut name"))},isError=renameError,modifier=Modifier.fillMaxWidth(),
                                    keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(imeAction=androidx.compose.ui.text.input.ImeAction.Done),
                                    keyboardActions=androidx.compose.foundation.text.KeyboardActions(onDone={if(renameText.isNotBlank())saveName(renameText)}))
                                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End){
                                    TextButton(onClick={saveName("")}){Text(tr("Sıfırla","Reset"))}
                                    TextButton(onClick={renameUrl=null;renameError=false}){Text(tr("İptal","Cancel"))}
                                    TextButton(onClick={saveName(renameText)},enabled=renameText.isNotBlank()){Text(tr("Kaydet","Save"))}
                                }
                                if(renameError)Text(tr("Ad kaydedilemedi.","Could not save name."),fontSize=11.sp,color=Muted)
                            }
                        }else{
                        OutlinedTextField(address,{address=it},singleLine=true,placeholder={Text(tr("Adres gir veya ara","Enter address or search"))},modifier=Modifier.fillMaxWidth(),
                            enabled=canAdd(),
                            keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(imeAction=androidx.compose.ui.text.input.ImeAction.Go),
                            keyboardActions=androidx.compose.foundation.text.KeyboardActions(onGo={if(address.isNotBlank()&&canAdd())onNew(normalizeUrl(address))}))
                        }
                        if(!editingNames)Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                            Text(ui("Geçmiş"),fontWeight=FontWeight.SemiBold,modifier=Modifier.weight(1f))
                            TextButton(onClick={tasks=true}){Text(tr("Görevler","Tasks"),fontSize=12.sp)}
                        }
                        if(!canAdd()&&!editingNames)Text(tr("Pencere sınırı dolu.","Window limit reached."),fontSize=11.sp,color=Muted)
                        if(editingNames){Spacer(Modifier.weight(1f))}else{
                            val history=newTabHistory(PageLibrary.history,address,historyLimit)
                            key("history"){
                                LazyColumn(Modifier.weight(1f).fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(6.dp)){
                                    if(history.isEmpty())item{Text(if(address.isBlank())tr("Henüz ziyaret yok.","No visits yet.") else tr("Eşleşen geçmiş yok.","No matching history."),fontSize=12.sp,color=Muted)}
                                    items(history,key={it.url}){entry->
                                        Surface(onClick={onNew(entry.url)},enabled=canAdd(),modifier=Modifier.fillMaxWidth(),shape=RoundedCornerShape(10.dp),color=Ink){
                                            Column(Modifier.padding(horizontal=12.dp,vertical=9.dp)){
                                                Text(entry.title,fontSize=13.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                                                Text(android.net.Uri.parse(entry.url).host.orEmpty(),fontSize=11.sp,color=Muted,maxLines=1,overflow=TextOverflow.Ellipsis)
                                            }
                                        }
                                    }
                                    if(history.size==historyLimit&&historyLimit<LibraryPolicy.MAX_HISTORY)item{
                                        TextButton(onClick={historyLimit=(historyLimit+30).coerceAtMost(LibraryPolicy.MAX_HISTORY)},modifier=Modifier.fillMaxWidth()){Text(tr("Daha fazla geçmiş","More history"))}
                                    }
                                }
                            }
                        }
                    }else{
                        if(recoverySlot!=null&&onRecover!=null){
                            Surface(color=Ink,shape=RoundedCornerShape(12.dp),modifier=Modifier.fillMaxWidth()){
                                Column(Modifier.padding(10.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                                    Text(recoverySlot+" · "+tr("Gönderim kurtarma","Send recovery"),fontSize=14.sp,fontWeight=FontWeight.SemiBold)
                                    Text(tr("Doğru görev mesajının bu sohbete ulaştığını gördüysen onayla. Mesaj tekrar gönderilmez; görev tamamlanmış sayılmaz.","Confirm only if you saw the correct assignment arrive in this chat. No resend; the task is not marked done."),fontSize=12.sp,color=Muted)
                                    Button(onClick=onRecover,modifier=Modifier.fillMaxWidth()){
                                        Text(tr("Görev mesajı ulaştı","Assignment received"))
                                    }
                                }
                            }
                        }
                        cards.chunked(2).forEach{row->
                            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                row.forEach{card->SessionTile(card,Modifier.weight(1f),card.session.id==cards.firstOrNull()?.session?.id)}
                                if(row.size==1)Spacer(Modifier.weight(1f))
                            }
                        }
                        Button(onClick={shortcuts=true},modifier=Modifier.fillMaxWidth(),enabled=canAdd()){Text(tr("+ Yeni sekme","+ New tab"))}
                    }
                }
            }
        }
    }
    @Composable private fun SessionTile(card:SessionCard,modifier:Modifier,active:Boolean){
        val session=card.session
        val color=phaseColor(session.phase)
        Surface(modifier=modifier.border(if(active)2.dp else 1.dp,if(active)Accent else color.copy(alpha=.6f),RoundedCornerShape(16.dp)),
            color=Ink,shape=RoundedCornerShape(16.dp)){
            Column(Modifier.padding(6.dp)){
                Row(verticalAlignment=Alignment.CenterVertically){
                    val icon=session.siteIcon
                    if(icon!=null)Image(icon.image,null,Modifier.size(18.dp).clip(RoundedCornerShape(5.dp)))
                    else Box(Modifier.size(18.dp).background(Panel,RoundedCornerShape(5.dp)),contentAlignment=Alignment.Center){Text("●",fontSize=10.sp,color=Accent)}
                    Spacer(Modifier.width(5.dp))
                    Text(miniTitle(session.title),modifier=Modifier.weight(1f).clickable{onSelect(session.id)},fontSize=11.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                    TextButton(onClick={onRemove(session.id)},modifier=Modifier.width(44.dp),contentPadding=PaddingValues(0.dp)){Text("×",fontSize=20.sp)}
                }
                Box(Modifier.fillMaxWidth().height(135.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFF202530))
                    .clickable(onClickLabel=tr("Pencereyi aç","Open window")){onSelect(session.id)},contentAlignment=Alignment.Center){
                    if(card.preview!=null)Image(card.preview,tr("Sayfa önizlemesi","Page preview"),Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                    else Text(tr("Önizleme yok","No preview"),color=Muted,fontSize=11.sp,modifier=Modifier.padding(8.dp))
                }
                Row(Modifier.fillMaxWidth().padding(top=7.dp,bottom=3.dp).clickable{onSelect(session.id)},verticalAlignment=Alignment.CenterVertically){
                    Box(Modifier.size(7.dp).background(color,RoundedCornerShape(4.dp)))
                    Spacer(Modifier.width(5.dp))
                    Text(miniPhaseText(session.phase),color=color,fontSize=11.sp,maxLines=1,overflow=TextOverflow.Ellipsis,modifier=Modifier.weight(1f))
                    SmartLoops.visibleRun(session)?.let{task->Text(loopGlyph(task.status)+" "+task.count+"/"+task.spec.maxRuns,color=loopColor(task.status),fontSize=10.sp,modifier=Modifier.padding(end=4.dp).semantics{contentDescription="Smart Loop: "+runStatus(task)})}
                    if(active)Text(tr("Son aktif","Last active"),fontSize=9.sp,color=Accent)
                }
            }
        }
    }
}
