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
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

private fun copyLoop(c:Context,text:String){
    (c.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Smart Loop",text))
    Toast.makeText(c,tr("Kopyalandı","Copied"),Toast.LENGTH_SHORT).show()
}
private fun clipboardLoop(c:Context):String =
    (c.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip?.let{
        if(it.itemCount>0)it.getItemAt(0).text?.toString() else null
    }.orEmpty()
private fun readLoop(text:String):LoopSpec{
    val value=text.trim()
    // Accept a single JSON code fence, never arbitrary surrounding prose.
    val plain=if(value.startsWith("\u0060\u0060\u0060json")&&value.endsWith("\u0060\u0060\u0060"))value.removePrefix("\u0060\u0060\u0060json").removeSuffix("\u0060\u0060\u0060").trim() else value
    return LoopSchema.parse(plain)
}
private fun humanDuration(ms:Long):String=when{
    ms%3600000L==0L->(ms/3600000L).toString()+"h"
    ms%60000L==0L->(ms/60000L).toString()+"m"
    else->(ms/1000L).toString()+"s"
}
private fun triggerLabel(t:LoopTrigger)=when(t){
    LoopTrigger.after_reply->tr("Yanıt sonrası","After reply")
    LoopTrigger.interval->tr("Aralıkla","At intervals")
    LoopTrigger.once->tr("Bir kez","Once")
    LoopTrigger.at->tr("Belirli saatte","At time")
}
private fun fieldLabel(key:String)=when(key){
    "message"->tr("Gönderilecek mesaj","Message to send")
    "delay"->tr("Bekleme süresi","Delay")
    "until"->tr("Bitiş koşulu (regex)","Stop condition (regex)")
    "max_duration"->tr("Azami çalışma süresi","Maximum duration")
    "max_runs"->tr("Azami gönderim","Maximum sends")
    "at"->tr("Başlangıç saati (ISO 8601)","Start time (ISO 8601)")
    else->key
}
private fun fieldValue(s:LoopSpec,key:String)=when(key){
    "message"->s.message;"delay"->humanDuration(s.delay);"until"->s.until
    "max_duration"->humanDuration(s.maxDuration);"max_runs"->s.maxRuns.toString();"at"->s.at
    else->""
}
internal fun runStatus(r:LoopRun)=when(r.status){
    LoopStatus.RUNNING->tr("Çalışıyor","Running")
    LoopStatus.PAUSED->tr("Duraklatıldı","Paused")
    LoopStatus.DONE->tr("Tamamlandı","Completed")
    LoopStatus.STOPPED->tr("Durduruldu","Stopped")
}
internal fun loopColor(status:LoopStatus)=when(status){
    LoopStatus.RUNNING->Color(0xFFC4A5FF)
    LoopStatus.PAUSED->Color(0xFFFFC477)
    LoopStatus.DONE->Color(0xFF72E4CE)
    LoopStatus.STOPPED->Color(0xFFB5BBC9)
}
internal fun loopGlyph(status:LoopStatus)=when(status){
    LoopStatus.RUNNING->"▶"
    LoopStatus.PAUSED->"Ⅱ"
    LoopStatus.DONE->"✓"
    LoopStatus.STOPPED->"■"
}
private fun runNote(note:String)=when(note){
    "Time limit"->tr("Süre doldu","Time limit reached")
    "Agent waiting for setup"->tr("AI kurulum mesajı ve yanıtı bekleniyor","Waiting for AI setup message and reply")
    "Agent waiting for user reply"->tr("Aynı anahtarla yeni AI yanıtı bekleniyor","Waiting for a new AI reply with the same key")
    "Agent wake scheduled"->tr("AI uyanma planlandı","AI wake scheduled")
    "Agent command missing or invalid"->tr("AI komutu eksik veya geçersiz","AI command missing or invalid")
    "Agent needs user"->tr("AI kullanıcı bilgisi/onayı bekliyor","AI needs user input or approval")
    "Agent completed"->tr("AI görevi tamamladı","AI completed task")
    "Agent stopped"->tr("AI döngüyü durdurdu","AI stopped the loop")
    "Task completed by user"->tr("Görev kullanıcı tarafından tamamlandı","Task completed by user")
    "Agent reply truncated"->tr("AI yanıtı güvenle okunamadı","AI reply could not be read safely")
    "Chat error"->tr("Sohbet hatası","Chat error")
    "Approval required"->tr("Onay gerekiyor","Approval required")
    "Reply too long to check condition safely"->tr("Yanıt koşulu güvenle kontrol etmek için çok uzun","Reply too long to check safely")
    "Stop condition matched"->tr("Bitiş koşulu eşleşti","Stop condition matched")
    "Sending"->tr("Gönderiliyor","Sending")
    "Send limit reached"->tr("Gönderim sınırına ulaşıldı","Send limit reached")
    "Send confirmed"->tr("Gönderim doğrulandı","Send confirmed")
    "Paused by user"->tr("Kullanıcı duraklattı","Paused by user")
    "Resumed"->tr("Sürdürüldü","Resumed")
    "Stopped by user"->tr("Kullanıcı durdurdu","Stopped by user")
    "Page changed; verify chat before restarting"->tr("Sayfa değişti; sohbeti kontrol et","Page changed; verify the chat")
    else->note
}
private fun timing(r:LoopRun,phase:Phase,now:Long):String=when{
    r.status!=LoopStatus.RUNNING->runStatus(r)
    r.pending->tr("Gönderiliyor…","Sending…")
    r.note=="Agent waiting for setup"->tr("Kurulum bekleniyor","Waiting for setup")
    r.note=="Agent waiting for user reply"->tr("Yeni yanıt bekleniyor","Waiting for new reply")
    now>=r.deadline->tr("Süre doluyor","Time limit")
    phase!=Phase.READY||r.seen<0||r.seen<=r.sent->tr("Yanıt bekleniyor","Waiting for reply")
    else->tr("Sonraki: ","Next: ")+((r.due-now).coerceAtLeast(0)+999)/1000+"s"
}
@Composable internal fun LoopToolbarStatus(run:LoopRun,phase:Phase,onClick:()->Unit){
    var now by remember{mutableLongStateOf(SystemClock.elapsedRealtime())}
    LaunchedEffect(run.token,run.status){while(run.status==LoopStatus.RUNNING){now=SystemClock.elapsedRealtime();delay(1000)}}
    Surface(color=Ink,modifier=Modifier.fillMaxWidth().clickable(onClick=onClick)){
        Row(Modifier.padding(horizontal=10.dp,vertical=5.dp),verticalAlignment=Alignment.CenterVertically){
            Text(if(run.status==LoopStatus.PAUSED)"Ⅱ" else "▶",color=Accent,fontSize=12.sp)
            Spacer(Modifier.width(6.dp))
            Text(loopCountLabel(run)+" · "+timing(run,phase,now),fontSize=11.sp,color=MaterialTheme.colorScheme.onSurface,modifier=Modifier.weight(1f),maxLines=1,overflow=TextOverflow.Ellipsis)
            Text("Smart Loop ›",color=Accent,fontSize=11.sp)
        }
    }
}
@Composable private fun LoopTextField(label:String,value:String,onChange:(String)->Unit,lines:Int=1){
    OutlinedTextField(value,onChange,label={Text(label)},singleLine=lines==1,minLines=lines,maxLines=if(lines==1)1 else 5,modifier=Modifier.fillMaxWidth(),textStyle=MaterialTheme.typography.bodyMedium)
}
@Composable private fun ValueField(key:String,value:String,change:(String)->Unit){
    if(key=="delay"||key=="max_duration"){
        val parsed=Regex("^([0-9]*)([smh])$").matchEntire(value)
        val number=parsed?.groupValues?.get(1)?:value.filter{it.isDigit()}
        val unit=parsed?.groupValues?.get(2)?:"s"
        var menu by remember{mutableStateOf(false)}
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
            OutlinedTextField(number,{change(it.filter{ch->ch.isDigit()}.take(6)+unit)},label={Text(fieldLabel(key))},singleLine=true,modifier=Modifier.weight(1f),
                keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(keyboardType=androidx.compose.ui.text.input.KeyboardType.Number))
            Box{
                OutlinedButton(onClick={menu=true}){Text(when(unit){"h"->tr("Saat","Hours");"m"->tr("Dakika","Minutes");else->tr("Saniye","Seconds")}+" ▾")}
                DropdownMenu(expanded=menu,onDismissRequest={menu=false}){
                    listOf("s" to tr("Saniye","Seconds"),"m" to tr("Dakika","Minutes"),"h" to tr("Saat","Hours")).forEach{(u,label)->
                        DropdownMenuItem(text={Text(label)},onClick={change(number+u);menu=false})
                    }
                }
            }
        }
    }else LoopTextField(fieldLabel(key),value,{change(it.take(if(key=="message")4000 else if(key=="until")256 else if(key=="max_runs")3 else 64))},if(key=="message")2 else 1)
}
@Composable private fun TemplateSummary(s:LoopSpec){
    Text(triggerLabel(s.trigger)+" · "+humanDuration(s.delay)+" · "+s.maxRuns+tr(" gönderim"," sends"),fontSize=12.sp,color=Muted)
    Text(s.message,fontSize=13.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
    if(s.ask.isNotEmpty())Text(s.ask.size.toString()+tr(" başlangıç ayarı"," launch settings"),fontSize=11.sp,color=Accent)
}
@Composable private fun GlobalAgentSwitch(context:Context,onNotice:(String)->Unit){
    Surface(color=Panel,shape=RoundedCornerShape(12.dp),modifier=Modifier.fillMaxWidth()){
        Row(Modifier.fillMaxWidth().padding(10.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Column(Modifier.weight(1f)){
                Text(tr("AI Smart Loop · Genel","AI Smart Loop · Global"),fontWeight=FontWeight.SemiBold,color=Accent)
                Text(tr("Açıkken tüm sohbetlerde gönderdiğin mesajlara döngü protokolü otomatik eklenir. AI gerektiğinde başlatır; kapatınca AI döngüleri durur.","When enabled, the loop protocol is appended to messages in every chat. AI starts as needed; disabling stops AI loops."),fontSize=12.sp,color=Muted)
            }
            Switch(checked=SmartLoops.agentEnabled,onCheckedChange={enabled->
                if(!SmartLoops.setAgentEnabled(context,enabled))onNotice(tr("Ayar kaydedilemedi.","Could not save setting."))
            })
        }
    }
}
@Composable private fun RunCard(session:Session?,run:LoopRun,id:String,onNotice:(String)->Unit){
    val context=androidx.compose.ui.platform.LocalContext.current
    var clock by remember{mutableLongStateOf(SystemClock.elapsedRealtime())}
    LaunchedEffect(run.token,run.status,run.deadline){
        clock=SystemClock.elapsedRealtime()
        while(run.status in setOf(LoopStatus.RUNNING,LoopStatus.PAUSED)&&clock<run.deadline){
            delay(1000);clock=SystemClock.elapsedRealtime()
        }
    }
    Surface(color=Panel,shape=RoundedCornerShape(12.dp),modifier=Modifier.fillMaxWidth()){
        Column(Modifier.padding(10.dp),verticalArrangement=Arrangement.spacedBy(3.dp)){
            Text(run.spec.name,fontWeight=FontWeight.SemiBold)
            Text(loopGlyph(run.status)+" "+runStatus(run)+" · "+loopCountLabel(run)+" · "+timing(run,session?.phase?:Phase.UNKNOWN,clock),fontSize=12.sp,color=loopColor(run.status))
            if(run.note.isNotBlank())Text(runNote(run.note),fontSize=12.sp,color=Muted)
            if(run.agentKey.isNotBlank()){
                val remainingMinutes=((run.deadline-clock).coerceAtLeast(0L)+59999L)/60000L
                Text(tr("Kalan süre: ","Time left: ")+remainingMinutes+tr(" dk · adet sınırı yok"," min · no send limit"),fontSize=12.sp,color=Muted)
                if(session!=null&&run.canExtendAgentTime(session.url)&&SmartLoops.agentEnabled)
                    OutlinedButton(onClick={
                        if(SmartLoops.extendTime(session,run.token))onNotice(tr("2 saat eklendi; mevcut görev ve sayaç korundu.","Added 2 hours; task and count preserved."))
                        else onNotice(tr("Görev veya sohbet değişti.","Task or chat changed."))
                    },modifier=Modifier.fillMaxWidth()){Text(tr("+2 saat uzat","+2 hours"))}
            }
            if(run.waitingForUser())Text(tr("Gereken bilgiyi sohbette yanıtla. Otomatik devam algılanmazsa Sürdür’e dokun.","Answer in the chat. If automatic continuation is not detected, tap Resume."),fontSize=11.sp,color=Muted)
            Row(Modifier.horizontalScroll(rememberScrollState())){
                if(run.status==LoopStatus.RUNNING)TextButton(onClick={SmartLoops.pause(id)}){Text(tr("Duraklat","Pause"))}
                if(run.status==LoopStatus.PAUSED)TextButton(enabled=session!=null&&!run.pending,onClick={
                    if(session==null||!SmartLoops.resume(session))onNotice(tr("Süre doldu veya sohbet değişti.","Expired or chat changed."))
                    else if(run.waitingForUser())onNotice(tr("Aynı anahtarla devam ediliyor. Gereken bilgiyi sohbette yanıtla.","Continuing with the same key. Answer the request in the chat."))
                    else if(run.agentKey.isNotEmpty()){
                        SmartLoops.agentPrompt(session)?.let{copyLoop(context,it)}
                        onNotice(tr("Yeni prompt kopyalandı; gereken bilgiyle birlikte sohbete gönder.","New prompt copied; send it with the required information."))
                    }
                }){Text(tr("Sürdür","Resume"))}
                if(run.status==LoopStatus.STOPPED&&run.agentKey.isNotBlank()&&!run.pending&&
                    session!=null&&run.url==session.url&&SmartLoops.agentEnabled)
                    TextButton(enabled=session.phase in setOf(Phase.READY,Phase.IDLE),onClick={
                        val prompt=SmartLoops.restartStopped(session,run.token)
                        if(prompt==null)onNotice(tr("Sohbet hazır değil veya görev değişti.","Chat not ready or task changed."))
                        else{
                            copyLoop(context,prompt)
                            onNotice(tr("Yeni yetki hazır (+2 saat). Kopyalanan devam mesajını sohbete gönder. Eski gönderim tekrarlanmaz.","New authorization ready (+2 hours). Send the copied continuation in the chat. No old send is replayed."))
                        }
                    }){Text(tr("Yeniden başlat","Restart"))}
                if(run.awaitingAgentCommand()&&session!=null)TextButton(onClick={SmartLoops.agentPrompt(session)?.let{copyLoop(context,it)}}){Text(tr("Promptu kopyala","Copy prompt"))}
                if(run.status in setOf(LoopStatus.RUNNING,LoopStatus.PAUSED)||run.timeResumeStatus!=null)TextButton(onClick={SmartLoops.stop(id)}){Text(tr("Durdur","Stop"),color=Color(0xFFFFA0A7))}
            }
        }
    }
}

/** Native overlay content: exact chat target, only declared launch fields, no Activity switch. */
@Composable internal fun LoopQuickPanel(context:Context,sessions:List<Session>,fixedId:String?,onClose:()->Unit){
    val eligible=sessions.filter{recentChatKey(it.url)!=null}
    var selectedId by remember(fixedId){mutableStateOf(fixedId?:eligible.singleOrNull()?.id)}
    var selectedUrl by remember(fixedId){mutableStateOf(eligible.firstOrNull{it.id==selectedId}?.url)}
    val target=eligible.firstOrNull{it.id==selectedId&&it.url==selectedUrl}
    var chosen by remember{mutableStateOf<LoopSpec?>(null)}
    var values by remember{mutableStateOf<Map<String,String>>(emptyMap())}
    var imported by remember{mutableStateOf<LoopSpec?>(null)}
    var manual by remember{mutableStateOf(false)}
    var json by remember{mutableStateOf("")}
    var notice by remember{mutableStateOf("")}
    var details by remember{mutableStateOf(false)}
    var edit by remember{mutableStateOf<EditLoop?>(null)}
    var editId by remember{mutableStateOf<String?>(null)}
    var deleteId by remember{mutableStateOf<String?>(null)}
    val editing=edit
    val deleting=SmartLoops.templates.firstOrNull{it.id==deleteId}
    val selected=chosen
    val pendingImport=imported
    fun choose(spec:LoopSpec){chosen=spec;values=spec.ask.associateWith{fieldValue(spec,it)};notice="";details=false}
    fun importText(text:String){
        runCatching{readLoop(text)}.onSuccess{imported=it;manual=false;notice=""}.onFailure{manual=true;notice=tr("JSON okunamadı: ","Invalid JSON: ")+(it.message?:"")}
    }
    Column(Modifier.fillMaxSize().background(Ink).padding(8.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            if(selected!=null||pendingImport!=null||manual||editing!=null||deleteId!=null)TextButton(onClick={chosen=null;imported=null;manual=false;edit=null;editId=null;deleteId=null;notice=""},contentPadding=PaddingValues(4.dp)){Text("‹",fontSize=22.sp)}
            Text(if(editing!=null)tr("Şablonu düzenle","Edit template")else if(deleteId!=null)tr("Şablonu sil","Delete template")else selected?.name?:"Smart Loop",color=Color.White,fontSize=17.sp,fontWeight=FontWeight.SemiBold,modifier=Modifier.weight(1f),maxLines=1,overflow=TextOverflow.Ellipsis)
            TextButton(onClick=onClose,contentPadding=PaddingValues(horizontal=6.dp)){Text(tr("Kapat","Close"))}
        }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(5.dp)){
        if(fixedId==null){
            if(eligible.isEmpty())Text(tr("Önce bir ChatGPT sohbeti aç.","Open a ChatGPT conversation first."),color=Muted,fontSize=12.sp)
            else if(eligible.size>1)Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(5.dp)){
                eligible.forEach{session->FilterChip(selected=session.id==selectedId,onClick={selectedId=session.id;selectedUrl=session.url;chosen=null;imported=null;notice=""},label={Text(miniTitle(session.title).take(28),maxLines=1)})}
            }
        }
        Text(tr("Hedef: ","Target: ")+(target?.let{miniTitle(it.title)}?:if(fixedId!=null)tr("Sohbet değişti; paneli yeniden aç.","Chat changed; reopen this panel.")else tr("Sohbet seç","Select chat")),color=Muted,fontSize=12.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
            if(editing!=null){
                TemplateEditor(editing,{edit=it},{notice=it})
            }else if(deleteId!=null){
                Text(deleting?.spec?.name?:tr("Şablon bulunamadı","Template not found"),fontWeight=FontWeight.Bold)
                Text(tr("Şablon silinsin mi? Çalışan görevler etkilenmez.","Delete this template? Running tasks are unaffected."),fontSize=13.sp,color=Muted)
            }else if(selected!=null){
                Text(tr("Başlangıç ayarları","Launch settings"),color=Accent,fontWeight=FontWeight.Medium)
                if(selected.ask.isEmpty())Text(tr("Bu şablon ek ayar gerektirmiyor.","No additional settings needed."),color=Muted,fontSize=12.sp)
                for(field in selected.ask)key(field){ValueField(field,values[field].orEmpty()){values=values+(field to it)}}
                TextButton(onClick={details=!details}){Text(if(details)tr("▾ Görev ayrıntıları","▾ Task details")else tr("▸ Görev ayrıntıları","▸ Task details"))}
                if(details){
                    val effective=runCatching{LoopSchema.withOverrides(selected,values)}.getOrNull()
                    TemplateSummary(effective?:selected)
                    if((effective?:selected).until.isNotBlank())Text(tr("Bitiş: ","Stop: ")+(effective?:selected).until,fontSize=12.sp,color=Muted)
                    Text(tr("En fazla: ","Maximum: ")+humanDuration((effective?:selected).maxDuration),fontSize=12.sp,color=Muted)
                }
            }else if(pendingImport!=null){
                Text(tr("Yeni şablon","New template"),color=Accent,fontWeight=FontWeight.Medium)
                Text(pendingImport.name,fontWeight=FontWeight.Bold)
                TemplateSummary(pendingImport)
                Text(tr("Kaydetmek görev başlatmaz.","Saving does not start a task."),fontSize=12.sp,color=Muted)
            }else if(manual){
                LoopTextField(tr("JSON yapıştır","Paste JSON"),json,{json=it.take(24000)},3)
                Button(onClick={importText(json)}){Text(tr("Önizle","Preview"))}
            }else{
                target?.let{session->SmartLoops.runs[session.id]?.let{RunCard(session,it,session.id){notice=it}}}
                GlobalAgentSwitch(context){notice=it}
                if(SmartLoops.agentEnabled&&target!=null){
                    val diagnostic=SmartLoops.agentDiagnostics[target.id]
                    val detail=when(diagnostic){
                        "started"->tr("Başlangıç komutu kabul edildi","Start command accepted")
                        "no-start-command"->tr("Yanıt okundu; geçerli START komutu yok","Reply read; no valid START command")
                        "grant:matched"->tr("Anahtar eşleşti","Key matched")
                        "grant:no-grant"->tr("Kullanıcı mesajında anahtar eşleşmedi","User message key did not match")
                        "grant:no-user","grant:no-id","grant:no-paired-reply"->tr("Kullanıcı/yanıt eşleşmesi bulunamadı","User/reply pairing not found")
                        "blocked:chat-or-run"->tr("Sohbet veya mevcut görev başlangıcı engelledi","Chat or current run blocked start")
                        "reply-not-readable"->tr("Tamamlanan yanıt okunamadı","Completed reply could not be read")
                        "already-consumed"->tr("Bu kullanıcı mesajı zaten işlendi","User turn already consumed")
                        else->diagnostic?:tr("Tamamlanmış yanıt bekleniyor","Waiting for completed reply")
                    }
                    Text(tr("Loop tanısı: ","Loop diagnostic: ")+detail+" · "+target.phase.name,fontSize=11.sp,color=Muted)
                }
                Text(tr("Şablon seç","Choose template"),color=Accent,fontWeight=FontWeight.Medium)
                if(SmartLoops.templates.isEmpty())Text(tr("Henüz şablon yok. AI'dan aldığın JSON'u aktar.","No templates yet. Import JSON from AI."),color=Muted,fontSize=12.sp)
                if(SmartLoops.templates.isNotEmpty())Text(tr("Düzenlemek için şablona basılı tut.","Hold a template to edit it."),fontSize=11.sp,color=Muted)
                for(template in SmartLoops.templates)key(template.id){
                    TemplateActions(template,onSelect={choose(template.spec)},
                        onEdit={edit=EditLoop.from(template.spec);editId=template.id;notice=""},
                        onDuplicate={edit=EditLoop.from(template.spec.copy(name=(template.spec.name+tr(" kopya"," copy")).take(80)));editId=null;notice=""},
                        onDelete={deleteId=template.id;notice=""},context=context,compact=true)
                }
                OutlinedButton(onClick={importText(runCatching{clipboardLoop(context)}.getOrDefault(""))},modifier=Modifier.fillMaxWidth()){Text(tr("+ Panodan JSON aktar","+ Import clipboard JSON"))}
                TextButton(onClick={manual=true;notice=""}){Text(tr("JSON'u elle yapıştır","Paste JSON manually"))}
                TextButton(onClick={copyLoop(context,LoopSchema.aiPrompt)}){Text(tr("AI kurulum promptunu kopyala","Copy AI setup prompt"))}
            }
        }
        if(notice.isNotBlank())Text(notice,color=Accent,fontSize=11.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
        if(editing!=null){
            Button(onClick={runCatching{editing.spec()}.onSuccess{spec->
                if(SmartLoops.save(context,editId,spec)){edit=null;editId=null;notice=tr("Şablon kaydedildi","Template saved")}
                else notice=tr("Şablon kaydedilemedi","Could not save template")
            }.onFailure{notice=it.message?:"Invalid task"}},modifier=Modifier.fillMaxWidth()){Text(tr("Şablonu kaydet","Save template"))}
        }else if(deleteId!=null){
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                OutlinedButton(onClick={deleteId=null;notice=""},modifier=Modifier.weight(1f)){Text(tr("İptal","Cancel"))}
                Button(enabled=deleting!=null,onClick={val id=deleteId;if(id!=null&&SmartLoops.delete(context,id)){deleteId=null;notice=tr("Şablon silindi","Template deleted")}else notice=tr("Silinemedi","Could not delete")},modifier=Modifier.weight(1f)){Text(tr("Sil","Delete"))}
            }
        }else if(selected!=null){
            val occupied=target?.let{SmartLoops.runs[it.id]}?.let{it.pending||it.status==LoopStatus.RUNNING}==true
            if(occupied)Text(tr("Önce çalışan görevi durdur.","Stop the running task first."),color=Muted,fontSize=12.sp)
            Button(enabled=target!=null&&!occupied,onClick={
                runCatching{LoopSchema.withOverrides(selected,values)}.onSuccess{spec->
                    if(target!=null&&target.url==selectedUrl&&SmartLoops.start(target,spec)){
                        Toast.makeText(context,tr("Görev başlatıldı","Task started"),Toast.LENGTH_SHORT).show()
                        onClose()
                    }else notice=tr("Başlatılamadı. Sohbeti ve süreyi kontrol et.","Could not start. Check chat and time.")
                }.onFailure{notice=it.message?:"Invalid task"}
            },modifier=Modifier.fillMaxWidth()){Text(tr("▶ Başlat","▶ Start"))}
        }else if(pendingImport!=null){
            Button(onClick={
                if(SmartLoops.save(context,null,pendingImport)){imported=null;choose(pendingImport)}
                else notice=tr("Şablon kaydedilemedi.","Could not save template.")
            },modifier=Modifier.fillMaxWidth()){Text(tr("Şablonu kaydet","Save template"))}
        }
    }
}

private data class EditLoop(val name:String="",val message:String="",val trigger:LoopTrigger=LoopTrigger.after_reply,
    val delay:String="15s",val until:String="",val maxDuration:String="2h",val maxRuns:String="30",val at:String="",val ask:List<String> = emptyList()){
    fun get(k:String)=when(k){"message"->message;"delay"->delay;"until"->until;"max_duration"->maxDuration;"max_runs"->maxRuns;"at"->at;else->""}
    fun set(k:String,v:String)=when(k){"message"->copy(message=v);"delay"->copy(delay=v);"until"->copy(until=v);"max_duration"->copy(maxDuration=v);"max_runs"->copy(maxRuns=v);"at"->copy(at=v);else->this}
    fun spec()=LoopSchema.parse(JSONObject().put("version",2).put("name",name).put("message",message).put("trigger",trigger.name)
        .put("delay",delay).put("until",until).put("max_duration",maxDuration).put("max_runs",maxRuns.toIntOrNull()?:error("Invalid repeat limit"))
        .put("ask",JSONArray(ask)).apply{if(trigger==LoopTrigger.at)put("at",at)}.toString())
    companion object{fun from(s:LoopSpec)=EditLoop(s.name,s.message,s.trigger,humanDuration(s.delay),s.until,humanDuration(s.maxDuration),s.maxRuns.toString(),s.at,s.ask)}
}

@Composable private fun TemplateEditor(editing:EditLoop,onChange:(EditLoop)->Unit,onNotice:(String)->Unit){
    var advanced by remember{mutableStateOf(false)}
    var sample by remember{mutableStateOf("")}
    LoopTextField(tr("Şablon adı","Template name"),editing.name,{onChange(editing.copy(name=it.take(80)))})
    ValueField("message",editing.message){onChange(editing.set("message",it))}
    var triggerMenu by remember{mutableStateOf(false)}
    Box{
        OutlinedButton(onClick={triggerMenu=true},modifier=Modifier.fillMaxWidth()){Text(triggerLabel(editing.trigger)+" ▾")}
        DropdownMenu(triggerMenu,{triggerMenu=false}){LoopTrigger.entries.forEach{trigger->DropdownMenuItem(text={Text(triggerLabel(trigger))},onClick={onChange(editing.copy(trigger=trigger,ask=editing.ask.filter{it!="at"||trigger==LoopTrigger.at}));triggerMenu=false})}}
    }
    ValueField("delay",editing.delay){onChange(editing.set("delay",it))}
    if(editing.trigger==LoopTrigger.at)ValueField("at",editing.at){onChange(editing.set("at",it))}
    Text(tr("Başlatırken sor","Ask at launch"),fontWeight=FontWeight.Medium,color=Accent)
    for(field in LoopSchema.adjustable.filter{it!="at"||editing.trigger==LoopTrigger.at}){
        Row(Modifier.fillMaxWidth().clickable{onChange(editing.copy(ask=if(field in editing.ask)editing.ask-field else editing.ask+field))},verticalAlignment=Alignment.CenterVertically){
            Checkbox(field in editing.ask,onCheckedChange=null,modifier=Modifier.padding(end=8.dp))
            Text(fieldLabel(field),fontSize=13.sp)
        }
    }
    TextButton(onClick={advanced=!advanced}){Text(if(advanced)tr("▾ Gelişmiş ayarlar","▾ Advanced settings")else tr("▸ Gelişmiş ayarlar","▸ Advanced settings"))}
    if(advanced){
        for(field in listOf("until","max_duration","max_runs"))ValueField(field,editing.get(field)){onChange(editing.set(field,it))}
        LoopTextField(tr("Regex örnek metni","Regex sample"),sample,{sample=it.take(32000)},2)
        TextButton(onClick={runCatching{editing.spec()}.onSuccess{onNotice(if(it.pattern?.matcher(sample)?.find()==true)tr("Eşleşti","Matched")else tr("Eşleşmedi","No match"))}.onFailure{onNotice(it.message?:"Invalid task")}}){Text(tr("Regex test et","Test regex"))}
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable private fun TemplateActions(template:LoopTemplate,onSelect:()->Unit,onEdit:()->Unit,onDuplicate:()->Unit,onDelete:()->Unit,context:Context,compact:Boolean=false){
    var menu by remember(template.id){mutableStateOf(false)}
    val shape=RoundedCornerShape(if(compact)10.dp else 14.dp)
    Box(Modifier.fillMaxWidth()){
        Surface(color=Panel,shape=shape,modifier=Modifier.fillMaxWidth().clip(shape).combinedClickable(
            onClick=onSelect,onLongClick={menu=true},onLongClickLabel=tr("Şablon işlemleri","Template actions"))){
            Row(Modifier.padding(if(compact)10.dp else 12.dp),verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){
                    Text(template.spec.name,fontWeight=FontWeight.Medium,maxLines=2,overflow=TextOverflow.Ellipsis)
                    if(compact)Text(triggerLabel(template.spec.trigger)+" · "+humanDuration(template.spec.delay)+(if(template.spec.ask.isEmpty())"" else " · "+template.spec.ask.size+tr(" ayar"," settings")),fontSize=12.sp,color=Muted)
                    else TemplateSummary(template.spec)
                }
                TextButton(onClick={menu=true},modifier=Modifier.width(44.dp),contentPadding=PaddingValues(4.dp)){Text("⋮",fontSize=22.sp,color=Accent)}
            }
        }
        DropdownMenu(expanded=menu,onDismissRequest={menu=false}){
            DropdownMenuItem(text={Text(tr("Düzenle","Edit"))},onClick={menu=false;onEdit()})
            DropdownMenuItem(text={Text(tr("Çoğalt","Duplicate"))},onClick={menu=false;onDuplicate()})
            DropdownMenuItem(text={Text(tr("JSON kopyala","Copy JSON"))},onClick={menu=false;copyLoop(context,template.spec.json().toString(2))})
            DropdownMenuItem(text={Text(tr("AI ile düzenle","Edit with AI"))},onClick={menu=false;copyLoop(context,LoopSchema.aiPrompt+"\n\nCurrent template:\n"+template.spec.json().toString(2))})
            DropdownMenuItem(text={Text(tr("Sil","Delete"),color=Color(0xFFFFA0A7))},onClick={menu=false;onDelete()})
        }
    }
}

class SmartLoopActivity:ComponentActivity(){
    companion object{fun open(c:Context,id:String?){c.startActivity(Intent(c,SmartLoopActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))}}
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState);SmartLoops.load(this)
        setContent{FloatTheme{Surface(color=Ink,modifier=Modifier.fillMaxSize()){Library()}}}
    }
    override fun onResume(){super.onResume();LoopLibraryVisibility.set(true)}
    override fun onPause(){LoopLibraryVisibility.set(false);super.onPause()}
    @Composable private fun Library(){
        val ctx=this
        var edit by remember{mutableStateOf<EditLoop?>(null)}
        var editId by remember{mutableStateOf<String?>(null)}
        var importPreview by remember{mutableStateOf<LoopSpec?>(null)}
        var manual by remember{mutableStateOf(false)}
        var input by remember{mutableStateOf("")}
        var notice by remember{mutableStateOf("")}
        var deleteId by remember{mutableStateOf<String?>(null)}
        val editing=edit
        val preview=importPreview
        fun reset(){edit=null;editId=null;importPreview=null;manual=false;notice=""}
        fun parse(text:String){runCatching{readLoop(text)}.onSuccess{importPreview=it;manual=false;notice=""}.onFailure{manual=true;notice=tr("JSON okunamadı: ","Invalid JSON: ")+(it.message?:"")}}
        BackHandler(editing!=null||preview!=null||manual){reset()}
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal=16.dp,vertical=10.dp),verticalArrangement=Arrangement.spacedBy(9.dp)){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                if(editing!=null||preview!=null||manual)TextButton(onClick={reset()},contentPadding=PaddingValues(5.dp)){Text("‹",fontSize=24.sp)}
                Column(Modifier.weight(1f)){
                    Text(if(editing!=null)tr("Şablonu düzenle","Edit template")else if(preview!=null)tr("Yeni şablon","New template")else "Smart Loop",color=Color.White,fontSize=24.sp,fontWeight=FontWeight.Bold)
                    if(editing==null&&preview==null&&!manual)Text(tr("Şablon kütüphanesi","Template library"),color=Muted,fontSize=12.sp)
                }
                TextButton(onClick={finish()}){Text(tr("Kapat","Close"))}
            }
            if(editing==null&&preview==null&&!manual){
                GlobalAgentSwitch(ctx){notice=it}
                Button(onClick={parse(runCatching{clipboardLoop(ctx)}.getOrDefault(""))},modifier=Modifier.fillMaxWidth()){Text(tr("+ JSON'u panodan aktar","+ Import clipboard JSON"))}
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                    TextButton(onClick={copyLoop(ctx,LoopSchema.aiPrompt)}){Text(tr("AI promptunu kopyala","Copy AI prompt"))}
                    TextButton(onClick={manual=true;notice=""}){Text(tr("Elle yapıştır","Paste manually"))}
                }
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Text(tr("Şablonlar","Templates")+" · "+SmartLoops.templates.size,color=Accent,fontWeight=FontWeight.SemiBold,modifier=Modifier.weight(1f))
                    TextButton(onClick={edit=EditLoop();editId=null;notice=""}){Text(tr("+ Yeni","+ New"))}
                }
                LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(8.dp)){
                    if(SmartLoops.templates.isEmpty())item{Text(tr("AI promptunu kopyala, görevini tarif et ve üretilen JSON'u aktar. Şablonlar yüzen pencereden başlatılır.","Copy the AI prompt, describe a task and import its JSON. Launch templates from the floating window."),color=Muted,fontSize=13.sp)}
                    items(SmartLoops.templates,key={it.id}){template->
                        TemplateActions(template,
                            onSelect={edit=EditLoop.from(template.spec);editId=template.id;notice=""},
                            onEdit={edit=EditLoop.from(template.spec);editId=template.id;notice=""},
                            onDuplicate={edit=EditLoop.from(template.spec.copy(name=(template.spec.name+tr(" kopya"," copy")).take(80)));editId=null;notice=""},
                            onDelete={deleteId=template.id},context=ctx)
                    }
                }
                Text(tr("Başlatmak için yüzen pencerede Smart Loop'u aç.","To start a task, open Smart Loop in a floating window."),fontSize=12.sp,color=Muted)
            }else{
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
                    if(preview!=null){
                        Text(preview.name,fontWeight=FontWeight.Bold,fontSize=19.sp)
                        TemplateSummary(preview)
                        Text(tr("Başlarken sorulacak: ","Ask at launch: ")+preview.ask.joinToString(", "){fieldLabel(it)}.ifBlank{tr("Yok","None")},color=Muted,fontSize=13.sp)
                        Text(tr("Kaydetmek görev başlatmaz.","Saving does not start a task."),color=Muted,fontSize=12.sp)
                        TextButton(onClick={edit=EditLoop.from(preview);importPreview=null;editId=null}){Text(tr("Önce düzenle","Edit first"))}
                    }else if(editing!=null){
                        TemplateEditor(editing,{edit=it},{notice=it})
                    }else{
                        LoopTextField(tr("JSON yapıştır","Paste JSON"),input,{input=it.take(24000)},4)
                        OutlinedButton(onClick={parse(runCatching{clipboardLoop(ctx)}.getOrDefault(""))}){Text(tr("Panodan al","Read clipboard"))}
                    }
                }
                Button(onClick={
                    if(preview!=null||editing!=null){
                        runCatching{preview?:editing!!.spec()}.onSuccess{spec->
                            if(SmartLoops.save(ctx,editId,spec)){reset();notice=tr("Şablon kaydedildi","Template saved")}
                            else notice=tr("Şablon kaydedilemedi","Could not save template")
                        }.onFailure{notice=it.message?:"Invalid task"}
                    }else parse(input)
                },modifier=Modifier.fillMaxWidth()){Text(if(preview!=null||editing!=null)tr("Şablonu kaydet","Save template")else tr("Önizle","Preview"))}
            }
            if(notice.isNotBlank())Text(notice,color=Accent,fontSize=12.sp,maxLines=4,overflow=TextOverflow.Ellipsis)
        }
        if(deleteId!=null)AlertDialog(onDismissRequest={deleteId=null},title={Text(tr("Şablon silinsin mi?","Delete template?"))},text={Text(tr("Çalışan görevler etkilenmez.","Running tasks are unaffected."))},confirmButton={TextButton(onClick={val id=deleteId;deleteId=null;if(id!=null&&!SmartLoops.delete(ctx,id))notice=tr("Silinemedi","Could not delete")}){Text(tr("Sil","Delete"))}},dismissButton={TextButton(onClick={deleteId=null}){Text(tr("İptal","Cancel"))}})
    }
}
