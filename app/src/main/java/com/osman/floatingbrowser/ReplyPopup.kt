package com.osman.floatingbrowser

import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.view.Gravity
import android.view.WindowManager
import android.view.WindowInsets
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.*
import androidx.savedstate.*
import kotlinx.coroutines.delay
import org.json.JSONArray
import kotlin.math.roundToInt

enum class ReplyMode(val label:String){POPUP("Yanıt popup"),EXPAND("Genişlet"),INDICATOR("Sadece renk")}
data class ReplyPreferences(val mode:ReplyMode=ReplyMode.POPUP,val quick:List<String> = if(isTurkishUi())listOf("Devam et","Tamam, yap","Tekrar dene","Kontrol et","Düzelt") else listOf("Continue","Okay, do it","Try again","Check it","Fix it"))
object ReplySettings{
    var value by mutableStateOf(ReplyPreferences())
        private set
    fun clean(lines:List<String>)=lines.map{it.trim().take(100)}.filter{it.isNotBlank()}.distinct().take(12)
    fun load(c:Context){
        val p=c.getSharedPreferences("reply_popup",0)
        val fallback=if(AutomationSettings.value.expandOnReady)ReplyMode.POPUP else ReplyMode.INDICATOR
        val mode=runCatching{ReplyMode.valueOf(p.getString("mode",fallback.name)!!)}.getOrDefault(fallback)
        val replies=runCatching{
            val a=JSONArray(p.getString("quick","[]"))
            clean((0 until a.length()).map{a.getString(it)})
        }.getOrDefault(emptyList())
        value=ReplyPreferences(mode,if(p.contains("quick"))replies else ReplyPreferences().quick)
    }
    fun save(c:Context,p:ReplyPreferences){
        value=p.copy(quick=clean(p.quick))
        c.getSharedPreferences("reply_popup",0).edit().putString("mode",value.mode.name)
            .putString("quick",JSONArray(value.quick).toString()).apply()
        AutomationSettings.save(c,AutomationSettings.value.copy(expandOnReady=value.mode==ReplyMode.EXPAND))
    }
}
data class CompletedReply(val url:String,val revision:Int,val text:String,val truncated:Boolean,val attachments:List<String> = emptyList(),val userMessageId:String="")
@Composable internal fun ReplyControls(c:Context){
    val p=ReplySettings.value
    Column(Modifier.fillMaxWidth().padding(horizontal=12.dp,vertical=8.dp)){
        Text(tr("Yanıt tamamlandığında","When a reply finishes"),fontWeight=FontWeight.Medium,fontSize=14.sp)
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
            ReplyMode.entries.forEach{mode->FilterChip(selected=p.mode==mode,onClick={ReplySettings.save(c,ReplySettings.value.copy(mode=mode))},label={Text(ui(mode.label))})}
        }
        var editing by remember{mutableStateOf(false)}
        if(!editing)TextButton(onClick={editing=true}){Text(tr("Hazır cevapları düzenle","Edit quick replies"))}
        else{
            var lines by remember{mutableStateOf(p.quick.joinToString("\n"))}
            OutlinedTextField(value=lines,onValueChange={lines=it.take(1600)},label={Text(tr("Her satıra bir hazır cevap","One quick reply per line"))},modifier=Modifier.fillMaxWidth(),minLines=3,maxLines=6)
            Row{
                TextButton(onClick={ReplySettings.save(c,ReplySettings.value.copy(quick=lines.lines()));editing=false}){Text(tr("Kaydet","Save"))}
                TextButton(onClick={editing=false}){Text(tr("İptal","Cancel"))}
                TextButton(onClick={lines=ReplyPreferences().quick.joinToString("\n")}){Text(tr("Varsayılan","Default"))}
            }
        }
    }
}
private class ReplyOwner:LifecycleOwner,ViewModelStoreOwner,SavedStateRegistryOwner{
    private val life=LifecycleRegistry(this)
    private val saved=SavedStateRegistryController.create(this)
    override val lifecycle:Lifecycle get()=life
    override val viewModelStore=ViewModelStore()
    override val savedStateRegistry get()=saved.savedStateRegistry
    init{saved.performAttach();saved.performRestore(null);life.currentState=Lifecycle.State.RESUMED}
    fun destroy(){life.currentState=Lifecycle.State.DESTROYED;viewModelStore.clear()}
}
internal class ReplyPopup(private val context:Context,private val wm:WindowManager,private val bounds:Rect,
    private val reply:CompletedReply,private val title:String,
    private val onClose:()->Unit,private val onOpen:()->Unit,private val onMedia:()->Unit,private val onAttachment:(Int)->Unit,private val onSend:(String,(String)->Unit)->Unit){
    private val owner=ReplyOwner()
    private val view=ComposeView(context)
    private var attached=false
    private var closed=false
    private fun dp(n:Int)=(n*context.resources.displayMetrics.density).roundToInt()
    private val width=(bounds.width()-dp(28)).coerceIn(1,dp(440))
    private val height=(bounds.height()*.56f).roundToInt().coerceIn(1,dp(480))
    private val lp=WindowManager.LayoutParams(width,height,WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,PixelFormat.TRANSLUCENT).apply{
        gravity=Gravity.TOP or Gravity.LEFT
        x=bounds.left+(bounds.width()-width)/2;y=bounds.top+dp(24)
        softInputMode=WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        if(Build.VERSION.SDK_INT>=30)setFitInsetsTypes(0)
    }
    fun show():Boolean{
        view.setViewTreeLifecycleOwner(owner);view.setViewTreeViewModelStoreOwner(owner);view.setViewTreeSavedStateRegistryOwner(owner)
        view.setContent{FloatTheme{PanelContent()}}
        return runCatching{wm.addView(view,lp);attached=true;true}.getOrDefault(false)
    }
    fun close(){
        if(closed)return
        closed=true
        if(attached)runCatching{wm.removeViewImmediate(view)}
        attached=false;view.disposeComposition();owner.destroy()
    }
    private fun editFocus(){
        if(!attached)return
        lp.flags=lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        lp.height=minOf(height,(bounds.height()*.43f).roundToInt().coerceAtLeast(1))
        runCatching{wm.updateViewLayout(view,lp)}
    }
    @Composable private fun PanelContent(){
        var busy by remember{mutableStateOf(false)}
        var error by remember{mutableStateOf("")}
        var editing by remember{mutableStateOf(false)}
        var message by remember{mutableStateOf("")}
        val requester=remember{FocusRequester()}
        val keyboard=LocalSoftwareKeyboardController.current
        fun send(text:String){
            if(busy||text.isBlank())return
            busy=true;error=""
            onSend(text.trim()){err->
                if(!closed){busy=false;error=err}
            }
        }
        LaunchedEffect(editing){if(editing){delay(160);requester.requestFocus();keyboard?.show()}}
        Surface(shape=RoundedCornerShape(24.dp),color=Color(0xFF202229),tonalElevation=6.dp,modifier=Modifier.fillMaxSize()){
            Column(Modifier.fillMaxSize().padding(12.dp)){
                Row(verticalAlignment=Alignment.CenterVertically){
                    Box(Modifier.size(9.dp).background(Color(0xFF6DE1B5),RoundedCornerShape(8.dp)))
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)){
                        Text(miniTitle(title),fontWeight=FontWeight.SemiBold,fontSize=14.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                        Text(tr("Yanıt tamamlandı","Reply completed"),color=Color(0xFF6DE1B5),fontSize=11.sp)
                    }
                    TextButton(onClick=onOpen,enabled=!busy){Text(tr("Sohbet","Chat"))}
                    TextButton(onClick=onClose){Text("×",fontSize=22.sp)}
                }
                HorizontalDivider()
                SelectionContainer(Modifier.weight(1f)){
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical=10.dp)){
                        Text(reply.text,fontSize=13.sp,lineHeight=20.sp)
                        if(reply.truncated)Text(tr("Yanıtın devamı sohbet içinde.","More of the reply is in the chat."),color=Accent,fontSize=11.sp)
                        if(reply.attachments.isNotEmpty()){
                            Text(tr("Medya ekleri","Media attachments"),fontWeight=FontWeight.SemiBold,fontSize=12.sp,color=Accent)
                            reply.attachments.forEachIndexed{i,name->
                                TextButton(onClick={onAttachment(i)},enabled=!busy){Text("▶ "+name,maxLines=2,overflow=TextOverflow.Ellipsis)}
                            }
                        }
                    }
                }
                HorizontalDivider()
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    ReplySettings.value.quick.forEach{label->AssistChip(onClick={send(label)},enabled=!busy,label={Text(label,maxLines=1)})}
                }
                if(error.isNotBlank())Text(error,color=Color(0xFFFFAB91),fontSize=11.sp,maxLines=3)
                if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                Row(verticalAlignment=Alignment.CenterVertically){
                    if(editing){
                        OutlinedTextField(value=message,onValueChange={message=it.take(4000)},modifier=Modifier.weight(1f).focusRequester(requester),placeholder={Text(tr("Yanıt yaz…","Write a reply…"))},maxLines=2,enabled=!busy)
                        TextButton(onClick={keyboard?.hide();send(message)},enabled=!busy&&message.isNotBlank()){Text(tr("Gönder","Send"))}
                    }else{
                        OutlinedButton(onClick={editFocus();editing=true},enabled=!busy,modifier=Modifier.weight(1f)){Text(tr("Yanıt yaz","Write reply"))}
                        TextButton(onClick=onMedia,enabled=!busy){Text(tr("Ekler","Attachments"))}
                        TextButton(onClick={
                            (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(tr("Yanıt","Reply"),reply.text))
                        }){Text(tr("Kopyala","Copy"))}
                    }
                }
            }
        }
    }
}
