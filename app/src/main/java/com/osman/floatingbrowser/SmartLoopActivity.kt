package com.osman.floatingbrowser

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.json.JSONObject

private data class LoopDraft(val name:String="Continue task",val message:String="",val trigger:LoopTrigger=LoopTrigger.after_reply,
    val delay:String="15s",val until:String="",val duration:String="2h",val runs:String="30",val at:String=""){
    fun spec():LoopSpec=LoopSchema.parse(JSONObject().put("version",1).put("name",name).put("message",message)
        .put("trigger",trigger.name).put("delay",delay).put("until",until).put("max_duration",duration)
        .put("max_runs",runs.toIntOrNull()?:error("Invalid repeat limit")).apply{if(trigger==LoopTrigger.at)put("at",at)}.toString())
    companion object{
        fun from(s:LoopSpec)=LoopDraft(s.name,s.message,s.trigger,(s.delay/1000).toString()+"s",s.until,(s.maxDuration/1000).toString()+"s",s.maxRuns.toString(),s.at)
    }
}
class SmartLoopActivity:ComponentActivity(){
    companion object{
        fun open(c:Context,id:String?){
            c.startActivity(Intent(c,SmartLoopActivity::class.java).putExtra("session",id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
    private fun copy(text:String){
        (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Smart Loop",text))
        Toast.makeText(this,tr("Kopyalandı","Copied"),Toast.LENGTH_SHORT).show()
    }
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState);SmartLoops.load(this)
        setContent{FloatTheme{Screen()}}
    }
    @Composable private fun Screen(){
        val ctx=this
        val live=orderedSessions(BrowserState.sessions.toList()).filter{recentChatKey(it.url)!=null}
        var selected by remember{mutableStateOf(intent.getStringExtra("session")?:live.firstOrNull()?.id)}
        var draft by remember{mutableStateOf(LoopDraft())}
        var editId by remember{mutableStateOf<String?>(null)}
        var input by remember{mutableStateOf("")}
        var example by remember{mutableStateOf("")}
        var notice by remember{mutableStateOf("")}
        var clock by remember{mutableLongStateOf(SystemClock.elapsedRealtime())}
        LaunchedEffect(Unit){while(true){delay(1000);clock=SystemClock.elapsedRealtime()}}
        val target=live.firstOrNull{it.id==selected}
        fun validate(action:(LoopSpec)->Unit){
            runCatching{draft.spec()}.onSuccess(action).onFailure{notice=it.message?:"Invalid task"}
        }
        Column(Modifier.fillMaxSize().background(Ink).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                Text("Smart Loop",fontSize=26.sp,fontWeight=FontWeight.Bold)
                TextButton(onClick={finish()}){Text(tr("Kapat","Close"))}
            }
            Text(tr("Şablonlar kalıcıdır. Döngüler yalnızca açık sohbetlerde çalışır; kapanınca durur.","Templates are saved. Loops run only in live chats and stop on exit."),color=Muted,fontSize=12.sp)
            Text(tr("Çalışan görevler","Running tasks"),color=Accent,fontWeight=FontWeight.Medium)
            for((id,run) in SmartLoops.runs.toList()){
                val session=live.firstOrNull{it.id==id}
                Surface(color=Panel,modifier=Modifier.fillMaxWidth()){
                    Column(Modifier.padding(10.dp)){
                        Text(run.spec.name+" · "+(session?.title?:tr("Kapalı sohbet","Closed chat")),fontWeight=FontWeight.Medium)
                        Text(run.status.name+" · "+run.count+"/"+run.spec.maxRuns+" · "+((run.deadline-clock).coerceAtLeast(0)/1000)+"s",fontSize=12.sp,color=Muted)
                        if(run.note.isNotEmpty())Text(run.note,fontSize=12.sp)
                        Row{
                            TextButton(enabled=run.status==LoopStatus.RUNNING,onClick={SmartLoops.pause(id)}){Text(tr("Duraklat","Pause"))}
                            TextButton(enabled=run.status==LoopStatus.PAUSED&&!run.pending&&session!=null,onClick={if(session==null||!SmartLoops.resume(session))notice=tr("Süre doldu veya sohbet değişti.","Expired or chat changed.")}){Text(tr("Sürdür","Resume"))}
                            TextButton(enabled=run.status in setOf(LoopStatus.RUNNING,LoopStatus.PAUSED),onClick={SmartLoops.stop(id)}){Text(tr("Durdur","Stop"))}
                        }
                    }
                }
            }
            HorizontalDivider()
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                Text(tr("Şablonlar","Templates"),color=Accent,fontWeight=FontWeight.Medium)
                TextButton(onClick={editId=null;draft=LoopDraft();notice=""}){Text(tr("Yeni","New"))}
            }
            for(template in SmartLoops.templates){
                Surface(color=Panel,modifier=Modifier.fillMaxWidth()){
                    Column(Modifier.padding(10.dp)){
                        Text(template.spec.name,fontWeight=FontWeight.Medium)
                        Text(template.spec.trigger.name+" · "+template.spec.delay/1000+"s · "+template.spec.maxRuns,fontSize=12.sp,color=Muted)
                        Row(Modifier.horizontalScroll(rememberScrollState())){
                            TextButton(onClick={editId=template.id;draft=LoopDraft.from(template.spec);notice=""}){Text(tr("Düzenle","Edit"))}
                            TextButton(onClick={val spec=template.spec.copy(name=(template.spec.name+tr(" kopya"," copy")).take(80));notice=if(SmartLoops.save(ctx,null,spec))tr("Kopyalandı","Duplicated") else tr("Kaydedilemedi","Could not save")}){Text(tr("Çoğalt","Duplicate"))}
                            TextButton(onClick={copy(template.spec.json().toString(2))}){Text("JSON")}
                            TextButton(onClick={if(!SmartLoops.delete(ctx,template.id))notice=tr("Silinemedi","Could not delete")}){Text(tr("Sil","Delete"))}
                        }
                    }
                }
            }
            HorizontalDivider()
            Text(tr("Görevi düzenle","Edit task"),color=Accent,fontWeight=FontWeight.Medium)
            Field(tr("Ad","Name"),draft.name){draft=draft.copy(name=it.take(80))}
            Field(tr("Mesaj","Message"),draft.message,false){draft=draft.copy(message=it.take(4000))}
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(5.dp)){
                LoopTrigger.entries.forEach{trigger->
                    FilterChip(selected=draft.trigger==trigger,onClick={draft=draft.copy(trigger=trigger)},label={Text(when(trigger){
                        LoopTrigger.after_reply->tr("Yanıt sonrası","After reply");LoopTrigger.interval->tr("Aralık","Interval");LoopTrigger.once->tr("Bir kez","Once");LoopTrigger.at->tr("Saat","At time")
                    })})
                }
            }
            if(draft.trigger==LoopTrigger.at)Field("ISO 8601 (+03:00)",draft.at){draft=draft.copy(at=it.take(64))}
            Field(tr("Bekleme (15s, 2m)","Delay (15s, 2m)"),draft.delay){draft=draft.copy(delay=it.take(12))}
            Field(tr("Bitiş regex (isteğe bağlı)","Stop regex (optional)"),draft.until){draft=draft.copy(until=it.take(256))}
            Field(tr("En fazla süre (2h)","Max duration (2h)"),draft.duration){draft=draft.copy(duration=it.take(12))}
            Field(tr("En fazla gönderim","Max sends"),draft.runs){draft=draft.copy(runs=it.take(3))}
            Field(tr("Regex örnek metni","Regex sample text"),example,false){example=it.take(32000)}
            TextButton(onClick={validate{spec->notice=if(spec.pattern?.matcher(example)?.find()==true)tr("Eşleşti","Matched") else tr("Eşleşmedi veya koşul yok","No match or no condition")}}){Text(tr("Regex test et","Test regex"))}
            Row{
                Button(onClick={validate{spec->notice=if(SmartLoops.save(ctx,editId,spec))tr("Şablon kaydedildi","Template saved") else tr("Kaydedilemedi","Could not save");editId=null}}){Text(tr("Kaydet","Save"))}
                TextButton(onClick={validate{copy(it.json().toString(2))}}){Text(tr("JSON kopyala","Copy JSON"))}
            }
            Text(tr("Hedef sohbet","Target chat"),fontWeight=FontWeight.Medium)
            if(live.isEmpty())Text(tr("Önce mevcut bir ChatGPT sohbetini aç.","Open an existing ChatGPT conversation first."),color=Muted)
            else if(target==null)Text(tr("Hedef sohbeti seç.","Select the target conversation."),color=Muted)
            Row(Modifier.horizontalScroll(rememberScrollState())){
                for(session in live)FilterChip(selected=target?.id==session.id,onClick={selected=session.id},label={Text(miniTitle(session.title).take(32))})
            }
            Button(enabled=target!=null,onClick={validate{spec->
                notice=if(target!=null&&SmartLoops.start(target,spec))tr("Görev başlatıldı; tamamlanmış yanıt bekleniyor.","Task started; waiting for a completed reply.") else tr("Başlatılamadı; aktif görev, süre veya sohbeti kontrol et.","Could not start; check active task, time or chat.")
            }},modifier=Modifier.fillMaxWidth()){Text(tr("Bu sohbette başlat","Start in this chat"))}
            HorizontalDivider()
            Text(tr("AI ile kurulum","AI setup"),color=Accent,fontWeight=FontWeight.Medium)
            TextButton(onClick={copy(LoopSchema.aiPrompt)}){Text(tr("AI görev promptunu kopyala","Copy AI task prompt"))}
            TextButton(onClick={validate{copy(LoopSchema.aiPrompt+"\n\nCurrent task:\n"+it.json().toString(2))}}){Text(tr("Prompt + mevcut şablon","Prompt + current template"))}
            Field(tr("JSON yapıştır","Paste JSON"),input,false){input=it.take(24000)}
            TextButton(onClick={
                runCatching{LoopSchema.parse(input.trim())}.onSuccess{draft=LoopDraft.from(it);editId=null;notice=tr("İçe aktarıldı; ayarları kontrol et.","Imported; review the settings.")}.onFailure{notice=it.message?:"Invalid JSON"}
            }){Text(tr("Önizlemeye aktar","Import to preview"))}
            if(notice.isNotEmpty())Text(notice,color=Accent,modifier=Modifier.fillMaxWidth())
            Spacer(Modifier.height(20.dp))
        }
    }
    @Composable private fun Field(label:String,value:String,single:Boolean=true,change:(String)->Unit){
        OutlinedTextField(value,change,label={Text(label)},singleLine=single,minLines=if(single)1 else 3,maxLines=if(single)1 else 7,modifier=Modifier.fillMaxWidth())
    }
}
