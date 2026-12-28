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
import kotlinx.coroutines.delay

@Composable
internal fun ProjectWorkspacePanel(context:Context,root:String,rootUrl:String,tabs:()->List<ProjectTab>,onOpen:(String)->Unit,onDiagnostics:()->Unit,onContext:()->Unit,onPrepare:(String,String,String)->Unit,onNewTab:()->Unit,onChanged:()->Unit,onLaunch:(Int,String)->Unit,onTransfer:(ProjectTab)->Boolean,canStart:Boolean){
    val board=ProjectTrackStore.boards[root]
    var live by remember(root){mutableStateOf(tabs())}
    var link by remember(root,board?.link){mutableStateOf(board?.link.orEmpty())}
    var binding by remember(root){mutableStateOf("")}
    var verify by remember(root){mutableStateOf("")}
    var removeConfirm by remember(root){mutableStateOf(false)}
    var autoConfirm by remember(root){mutableStateOf(false)}
    var nextRoundConfirm by remember(root){mutableStateOf(false)}
    var transferOpen by remember(root){mutableStateOf(false)}
    var transferTarget by remember(root){mutableStateOf("")}
    LaunchedEffect(root){while(true){live=tabs();delay(1000)}}
    fun copy(text:String){
        (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Floating Browser",text))
        Toast.makeText(context,"Mesaj hazır; sohbetten sen gönder.",Toast.LENGTH_SHORT).show()
    }
    fun save(b:ProjectBoard){ProjectTrackStore.set(context,b);onChanged()}
    Column(Modifier.fillMaxWidth().padding(6.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
        if(board?.safetyStopped==true)Text("Güvenlik bildirimi nedeniyle otomasyon durduruldu. Bu proje kaydı otomatik gönderim için yeniden kullanılamaz.",color=Color(0xFFFF7585),fontSize=12.sp)
        if(board==null){
            Text("Normal sohbeti proje olarak takip et. Önce hedefi birlikte planla.",color=Color.White,fontSize=13.sp)
            if(!canStart)Text("Önce eski otomasyonun çalışmasını durdur.",color=Color(0xFFFFC477))
            OutlinedButton(enabled=canStart,onClick={save(ProjectBoard(root,rootUrl));onPrepare(root,rootUrl,ProjectMessages.setup())}){Text("Proje başlat · rehberi hazırla")}
        }else if(board.url!=rootUrl){
            Text("Ana sohbet değişti. Eski proje korunuyor; yeni sohbete manuel aktarım gerekir.",color=Color(0xFFFFC477))
            TextButton(onClick={if(removeConfirm){ProjectTrackStore.remove(context,root);onChanged();removeConfirm=false}else removeConfirm=true}){Text(if(removeConfirm)"Eski takibi kaldırmayı onayla" else "Takibi kaldır")}
        }else{
            val latest=live.firstOrNull{it.id==root}?.reply.orEmpty()
            val suggested=ProjectMessages.find(latest)
            val proposal=ProjectMessages.proposedCount(latest)
            val planLink=suggested?:board.link
            Text("Proje · Tur "+board.round,color=Color.White,fontSize=15.sp)
            Text("GitHub erişimi gerekmez. Durumlar ajan beyanıdır; GitHub doğrulamasını orkestratör yapar.",color=Color.LightGray,fontSize=11.sp)
            TextButton(onClick={onPrepare(root,rootUrl,ProjectMessages.setup())}){Text("Orkestratör rehberini hazırla")}
            if(suggested!=null&&suggested!=board.link)OutlinedButton(onClick={save(board.copy(link=suggested));link=suggested}){Text("Sohbetteki görev bağlantısını kullan")}
            OutlinedTextField(value=link,onValueChange={link=it},label={Text("Görev bağlantısı (isteğe bağlı)")},singleLine=true,modifier=Modifier.fillMaxWidth())
            TextButton(enabled=ProjectMessages.valid(link),onClick={save(board.copy(link=link.trim()))}){Text("Bağlantıyı kaydet")}
            for(mode in ProjectMode.values())Row{
                RadioButton(selected=board.mode==mode,onClick={if(mode==ProjectMode.AUTO&&board.mode!=mode)autoConfirm=true else {autoConfirm=false;save(board.copy(mode=mode))}})
                Text(mode.label,color=Color.White,modifier=Modifier.padding(top=12.dp))
            }
            if(autoConfirm)OutlinedButton(onClick={save(board.copy(mode=ProjectMode.AUTO));autoConfirm=false}){Text("Otomatik proje bildirimine izin ver")}
            Text(when(board.mode){ProjectMode.AUTO->"Bu mod, tüm ajanlar sonuç bildirdiğinde hazır orkestratör sohbetine bir kez otomatik değerlendirme bildirimi gönderir.";ProjectMode.SEMI->"Ajanlar sonuç bildirdiğinde sana haber verilir; orkestratöre bildirimi sen başlatırsın.";ProjectMode.MANUAL->"Durumları ve bildirimleri sen yönetirsin."},color=Color.LightGray,fontSize=11.sp)
            if(proposal!=null&&board.members.isEmpty()&&!board.paused&&board.mode!=ProjectMode.MANUAL&&ProjectMessages.valid(planLink))OutlinedButton(onClick={onLaunch(proposal,planLink)}){Text("$proposal ajanı aç ve görevleri otomatik gönder · onayla")}
            if(board.review!=ProjectReview.NONE)Text("Değerlendirme: "+when(board.review){ProjectReview.SENDING->"Gönderiliyor";ProjectReview.SENT->"Gönderildi";ProjectReview.UNCERTAIN->"Belirsiz · sohbeti kontrol et";else->""},fontSize=12.sp,color=if(board.review==ProjectReview.UNCERTAIN)Color(0xFFFF7585)else Color.LightGray)
            Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){
                OutlinedButton(enabled=!board.safetyStopped,onClick={save(board.copy(paused=!board.paused))}){Text(if(board.paused)"Devam" else "Duraklat")}
                OutlinedButton(enabled=board.members.size<12,onClick={
                    val i=(1..12).first{n->board.members.none{it.alias=="A"+n}}
                    save(board.copy(members=board.members+ProjectMember("A"+i),notified=false))
                }){Text("Ajan ekle")}
            }
            TextButton(onClick=onNewTab){Text("Yeni ajan sekmesi aç")}
            for(m in board.members){
                val t=live.firstOrNull{it.id==m.tab&&it.url==m.url}
                val observed=ProjectMessages.reported(t?.reply.orEmpty())
                val tint=when{
                    m.mark==ProjectMark.ERROR||m.tab.isNotEmpty()&&t==null->Color(0xFFFF7585)
                    m.mark in setOf(ProjectMark.VERIFIED,ProjectMark.REPORTED)->Color(0xFF72E4CE)
                    m.mark==ProjectMark.WORKING->Color(0xFF65ADFF)
                    m.mark==ProjectMark.APPROVAL->Color(0xFFFFC477)
                    else->Color(0xFF8996AA)
                }
                var flash by remember(m.alias){mutableStateOf(false)}
                LaunchedEffect(m.mark,t==null){if(m.mark in setOf(ProjectMark.ERROR,ProjectMark.APPROVAL)||m.tab.isNotBlank()&&t==null){repeat(2){flash=true;delay(220);flash=false;delay(220)}}else flash=false}
                Column(Modifier.fillMaxWidth().background(tint.copy(alpha=if(flash) .42f else .12f),RoundedCornerShape(8.dp)).padding(8.dp)){
                    Text(m.alias+" · "+m.mark.label,color=tint)
                    Text("Görev iletimi: "+when(m.dispatch){ProjectDispatch.MANUAL->"Manuel";ProjectDispatch.QUEUED->"Sırada";ProjectDispatch.SENDING->"Gönderiliyor";ProjectDispatch.SENT->"Gönderildi";ProjectDispatch.UNCERTAIN->"Belirsiz · kontrol et"},fontSize=11.sp,color=if(m.dispatch==ProjectDispatch.UNCERTAIN)Color(0xFFFF7585)else Color.LightGray)
                    Text("Son durum: "+(t?.phase?:if(m.tab.isBlank())"Sekme atanmadı" else "Sekme yok / değişti"),fontSize=11.sp,color=Color.LightGray)
                    Text("Beklenen: "+if(m.mark in setOf(ProjectMark.REPORTED,ProjectMark.VERIFIED))"Orkestratör doğrulaması" else "Güncel görev sonucu",fontSize=11.sp,color=Color.LightGray)
                    if(observed!=null&&observed!=m.mark)Text("Son cevapta durum bildirimi var: "+observed.label,fontSize=11.sp,color=Color(0xFFFFC477))
                    if(t!=null)TextButton(onClick={onOpen(t.id)}){Text("Sohbeti aç")}
                    TextButton(enabled=m.dispatch!=ProjectDispatch.SENDING,onClick={binding=if(binding==m.alias)"" else m.alias}){Text("Sekme bağla / değiştir")}
                    if(binding==m.alias)for(candidate in live.filter{it.id!=root}.take(20)){
                        TextButton(onClick={
                            if(ProjectTrackStore.bind(context,board,m.alias,candidate))binding=""
                            else Toast.makeText(context,"Sekme başka proje veya ajana bağlı.",Toast.LENGTH_SHORT).show()
                        }){Text(candidate.title.ifBlank{"Sohbet"}.take(55))}
                    }
                    if(ProjectMessages.valid(board.link))TextButton(onClick={if(t!=null)onPrepare(t.id,t.url,ProjectMessages.agent(board.link,m.alias))else copy(ProjectMessages.agent(board.link,m.alias))}){Text("Görev mesajını hazırla")}
                    if(t!=null&&observed!=null&&t.turn.isNotBlank())TextButton(onClick={
                        save(board.copy(members=board.members.map{if(it.alias==m.alias)it.copy(mark=observed,lastTurn=t.turn)else it},notified=false))
                    }){Text("Son cevabı yeniden değerlendir")}
                    TextButton(onClick={
                        if(verify==m.alias){save(board.copy(members=board.members.map{if(it.alias==m.alias)it.copy(mark=ProjectMark.VERIFIED)else it}));verify=""}
                        else verify=m.alias
                    }){Text(if(verify==m.alias)"GitHub sonucunu kontrol ettim · onayla" else "Manuel doğrula")}
                    TextButton(onClick={save(board.copy(members=board.members.map{if(it.alias==m.alias)it.copy(mark=ProjectMark.WAITING,lastTurn=t?.turn.orEmpty())else it},notified=false))}){Text("Beklemeye al")}
                }
            }
            if(projectAllReported(board))Text("Bütün ajanlar sonuç bildirdi. GitHub doğrulaması bekleniyor.",color=Color(0xFF72E4CE))
            if(ProjectMessages.valid(board.link))OutlinedButton(onClick={onPrepare(root,rootUrl,ProjectMessages.review(board.link))}){Text("Orkestratöre değerlendirme hazırla")}
            TextButton(enabled=board.review!=ProjectReview.SENDING&&board.members.none{it.dispatch==ProjectDispatch.SENDING||it.dispatch==ProjectDispatch.UNCERTAIN},onClick={if(nextRoundConfirm){save(board.copy(round=board.round+1,notified=false,review=ProjectReview.NONE,members=board.members.map{m->m.copy(mark=ProjectMark.WAITING,lastTurn=live.firstOrNull{it.id==m.tab&&it.url==m.url}?.turn.orEmpty(),dispatch=if(board.mode==ProjectMode.AUTO&&live.any{it.id==m.tab&&it.url==m.url})ProjectDispatch.QUEUED else ProjectDispatch.MANUAL)}));nextRoundConfirm=false}else nextRoundConfirm=true}){Text(if(nextRoundConfirm)"Yeni görevleri başlatmayı onayla" else "Yeni tur başlat")}
            TextButton(onClick={if(removeConfirm){ProjectTrackStore.remove(context,root);onChanged();removeConfirm=false}else removeConfirm=true}){Text(if(removeConfirm)"Takibi kaldırmayı onayla" else "Projeyi takipten çıkar")}
        }
        if(board!=null&&!board.safetyStopped){
            TextButton(onClick={if(!board.paused)save(board.copy(paused=true));transferOpen=!transferOpen;transferTarget=""}){Text("Proje kaydını yeni sohbete taşı")}
            if(transferOpen){
                Text("Önce eski sohbetin bağlamını kopyala ve yeni sohbete aktar. Burada yalnızca takip kaydı taşınır; otomasyon duraklatılmış kalır.",color=Color.LightGray,fontSize=11.sp)
                for(candidate in live.filter{projectTransferRoute(board.url,it.url)&&it.phase=="READY"&&it.turn.isNotBlank()&&!board.members.any{m->m.tab==it.id}}.take(20)){
                    TextButton(onClick={if(transferTarget==candidate.id){if(onTransfer(candidate)){transferOpen=false;transferTarget="";onOpen(candidate.id)}else Toast.makeText(context,"Aktarım yapılamadı; açık gönderimleri ve hedef sohbeti kontrol et.",Toast.LENGTH_LONG).show()}else transferTarget=candidate.id}){Text(if(transferTarget==candidate.id)"Bu sohbete taşımayı onayla" else candidate.title.ifBlank{"Sohbet"}.take(55))}
                }
            }
        }
        TextButton(onClick=onDiagnostics){Text("Mevcut teşhis kaydını dışa aktar")}
        TextButton(onClick=onContext){Text("Sohbet bağlamını taşı")}
    }
}
