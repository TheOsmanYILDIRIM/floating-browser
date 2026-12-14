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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
    context:Context,private val wm:WindowManager,bounds:Rect,initial:List<SessionCard>,
    private val startShortcuts:Boolean,private val canAdd:()->Boolean,
    private val capture:(String)->ImageBitmap?,private val onDismiss:()->Unit,
    private val onSelect:(String)->Unit,private val onRemove:(String)->Unit,private val onNew:(String)->Unit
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
    private var previewsLoaded=!startShortcuts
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
        return runCatching{wm.addView(root,lp);attached=true;true}.getOrDefault(false)
    }
    fun close(){
        if(closed)return
        closed=true
        if(attached)runCatching{wm.removeViewImmediate(root)}
        attached=false;view.disposeComposition();cards.clear();owner.close()
    }
    fun removeCard(id:String){cards.removeAll{it.session.id==id}}
    private fun loadPreviews(){
        if(previewsLoaded)return
        previewsLoaded=true
        for(i in cards.indices){val card=cards[i];cards[i]=card.copy(preview=capture(card.session.id))}
    }
    @Composable private fun Content(){
        var shortcuts by remember{mutableStateOf(startShortcuts)}
        var address by remember{mutableStateOf("")}
        var historyLimit by remember{mutableIntStateOf(30)}
        BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black.copy(alpha=.48f)).imePadding()){
            Box(Modifier.fillMaxSize().clickable(onClickLabel="Paneli kapat",onClick=onDismiss))
            val panelHeight=(maxHeight-24.dp).coerceAtLeast(1.dp)
            Surface(modifier=Modifier.align(if(shortcuts)Alignment.BottomCenter else Alignment.Center)
                .padding(12.dp).widthIn(max=440.dp).fillMaxWidth().heightIn(max=panelHeight),
                color=Panel,shape=RoundedCornerShape(24.dp),tonalElevation=4.dp){
                Column(Modifier.verticalScroll(rememberScrollState()).padding(14.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Text(if(shortcuts)"Yeni sekme" else "Açık pencereler",fontSize=19.sp,fontWeight=FontWeight.SemiBold,modifier=Modifier.weight(1f))
                        TextButton(onClick=onDismiss){Text("Kapat")}
                    }
                    if(shortcuts){
                        if(!canAdd())Text("En fazla $MAX_LIVE_SESSIONS canlı pencere. Yeni sekme için birini kapat.",color=Muted,fontSize=12.sp)
                        else{
                            val defaults=listOf("ChatGPT" to "https://chatgpt.com/","Google" to "https://www.google.com/","GitHub" to "https://github.com/","Colab" to "https://colab.research.google.com/","Drive" to "https://drive.google.com/")
                            val links=(PageLibrary.favorites.map{it.title to it.url}+defaults).distinctBy{it.second}.take(6)
                            links.chunked(3).forEach{row->
                                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                    row.forEach{(title,url)->
                                        Surface(onClick={onNew(url)},modifier=Modifier.weight(1f),shape=RoundedCornerShape(14.dp),color=Ink){
                                            Column(Modifier.padding(12.dp),horizontalAlignment=Alignment.CenterHorizontally){
                                                Text(title.take(1).uppercase(),color=Accent,fontSize=22.sp,fontWeight=FontWeight.Bold)
                                                Text(title,maxLines=1,overflow=TextOverflow.Ellipsis,fontSize=11.sp)
                                            }
                                        }
                                    }
                                    repeat(3-row.size){Spacer(Modifier.weight(1f))}
                                }
                            }
                            OutlinedTextField(address,{address=it},singleLine=true,label={Text("Adres veya arama")},modifier=Modifier.fillMaxWidth(),
                                keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(imeAction=androidx.compose.ui.text.input.ImeAction.Go),
                                keyboardActions=androidx.compose.foundation.text.KeyboardActions(onGo={if(address.isNotBlank())onNew(normalizeUrl(address))}))
                            Button(onClick={onNew(normalizeUrl(address))},enabled=address.isNotBlank(),modifier=Modifier.fillMaxWidth()){Text("Aç")}
                        }
                        TextButton(onClick={loadPreviews();shortcuts=false},modifier=Modifier.fillMaxWidth()){Text("Açık pencereler · ${cards.size}")}
                        HorizontalDivider(color=Muted.copy(alpha=.25f))
                        Text("Geçmiş",fontSize=15.sp,fontWeight=FontWeight.SemiBold)
                        val history=newTabHistory(PageLibrary.history,address,historyLimit)
                        if(history.isEmpty())Text(if(address.isBlank())"Henüz ziyaret yok." else "Eşleşen geçmiş yok.",fontSize=12.sp,color=Muted)
                        history.forEach{entry->
                            Surface(onClick={onNew(entry.url)},enabled=canAdd(),modifier=Modifier.fillMaxWidth(),shape=RoundedCornerShape(10.dp),color=Ink){
                                Column(Modifier.padding(horizontal=12.dp,vertical=9.dp)){
                                    Text(entry.title,fontSize=13.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                                    Text(android.net.Uri.parse(entry.url).host.orEmpty(),fontSize=11.sp,color=Muted,maxLines=1,overflow=TextOverflow.Ellipsis)
                                }
                            }
                        }
                        if(history.size==historyLimit&&historyLimit<LibraryPolicy.MAX_HISTORY)
                            TextButton(onClick={historyLimit=(historyLimit+30).coerceAtMost(LibraryPolicy.MAX_HISTORY)},modifier=Modifier.fillMaxWidth()){Text("Daha fazla geçmiş")}
                    }else{
                        cards.chunked(2).forEach{row->
                            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                row.forEach{card->SessionTile(card,Modifier.weight(1f),card.session.id==cards.firstOrNull()?.session?.id)}
                                if(row.size==1)Spacer(Modifier.weight(1f))
                            }
                        }
                        Button(onClick={shortcuts=true},modifier=Modifier.fillMaxWidth(),enabled=canAdd()){Text("+ Yeni sekme")}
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
                    .clickable(onClickLabel="Pencereyi aç"){onSelect(session.id)},contentAlignment=Alignment.Center){
                    if(card.preview!=null)Image(card.preview,"Sayfa önizlemesi",Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                    else Text("Önizleme yok",color=Muted,fontSize=11.sp,modifier=Modifier.padding(8.dp))
                }
                Row(Modifier.fillMaxWidth().padding(top=7.dp,bottom=3.dp).clickable{onSelect(session.id)},verticalAlignment=Alignment.CenterVertically){
                    Box(Modifier.size(7.dp).background(color,RoundedCornerShape(4.dp)))
                    Spacer(Modifier.width(5.dp))
                    Text(miniPhaseText(session.phase),color=color,fontSize=11.sp,maxLines=1,overflow=TextOverflow.Ellipsis,modifier=Modifier.weight(1f))
                    if(active)Text("Son aktif",fontSize=9.sp,color=Accent)
                }
            }
        }
    }
}
