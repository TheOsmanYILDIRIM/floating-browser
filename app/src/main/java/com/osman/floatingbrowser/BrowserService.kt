package com.osman.floatingbrowser

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.view.*
import android.view.WindowInsets as AndroidInsets
import android.view.inputmethod.InputMethodManager
import android.webkit.*
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.geometry.Rect as ComposeRect
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.*
import androidx.savedstate.*
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import org.json.JSONArray
import kotlin.math.roundToInt

// The scroll strip owns the whole touch sequence from DOWN to UP.
internal fun toolbarOwnsDrag(x:Float,y:Float,width:Int,height:Int,strip:ComposeRect?):Boolean =
    x>=0f&&x<width&&y>=0f&&y<height&&strip?.contains(Offset(x,y))!=true

private class WindowOwner:LifecycleOwner,ViewModelStoreOwner,SavedStateRegistryOwner {
    private val life=LifecycleRegistry(this)
    private val saved=SavedStateRegistryController.create(this)
    override val lifecycle:Lifecycle get()=life
    override val viewModelStore=ViewModelStore()
    override val savedStateRegistry get()=saved.savedStateRegistry
    init {saved.performAttach();saved.performRestore(null);life.currentState=Lifecycle.State.RESUMED}
    fun dispose(){life.currentState=Lifecycle.State.DESTROYED;viewModelStore.clear()}
}
class BrowserService:Service() {
    private val windows=LinkedHashMap<String,BrowserWindow>()
    private val diagnosticLog=GroupDiagnosticLog()
    private var diagnosticExporting=false
    private fun diagnostic(id:String,event:String,code:String=""){
        val session=windows[id]?.s
        val rootId=session?.agentParent?.takeIf{it.isNotBlank()}?:id
        diagnosticLog.add(rootId,id,event,code,System.currentTimeMillis())
    }
    private fun exportGroupDiagnostics(source:BrowserWindow){
        if(diagnosticExporting)return
        val rootId=source.s.agentParent.ifBlank{source.s.id}
        val parent=windows[rootId]?:source
        val project=AgentProject.fromChat(parent.s.url)
        val group=windows.values.filter{it.s.id==parent.s.id||it.s.agentParent==parent.s.id}.take(16)
        diagnosticExporting=true
        val started=System.currentTimeMillis()
        val tabs=linkedMapOf<String,JSONObject>()
        val native=JSONObject().put("schema",2).put("createdAt",started)
            .put("appVersion",runCatching{packageManager.getPackageInfo(packageName,0).versionName}.getOrNull()?:"unknown")
            .put("androidApi",Build.VERSION.SDK_INT).put("root",parent.s.id)
            .put("scope","selected coordinator and direct children only")
            .put("privacy","Manual export includes latest user and assistant messages (up to 32000 characters each) from scoped chats. Messages may contain private information; review before sharing. No drafts, raw page URLs, cookies, credentials from storage or network bodies.")
        val orch=orchestrators[parent.s.id]
        native.put("orchestrator",JSONObject().put("present",orch!=null).put("active",orch?.active(parent.s.url)==true)
            .put("notice",orch?.stage?.notice?.name.orEmpty())
            .put("workers",JSONArray(orch?.stage?.workers.orEmpty().map{w->JSONObject().put("tab",w.tab).put("slot",w.assignment.slot)
                .put("state",w.state.name).put("online",w.online).put("bound",diagnosticRoute(w.boundUrl))})))
        fun finish(){
            native.put("tabs",JSONArray(tabs.values.toList()))
            native.put("events",diagnosticLog.snapshot(parent.s.id))
            // File IO does not run on the main thread.
            Thread{
                val result=runCatching{saveDiagnosticDownload(this@BrowserService,native,started)}
                Handler(Looper.getMainLooper()).post{
                    diagnosticExporting=false
                    if(shuttingDown)return@post
                    result.onSuccess{name->
                        Toast.makeText(this,tr("Kaydedildi: ","Saved: ")+"Download/"+name,Toast.LENGTH_LONG).show()
                    }.onFailure{Toast.makeText(this,tr("Tanılama dosyası Downloads klasörüne kaydedilemedi","Could not save diagnostic file to Downloads"),Toast.LENGTH_LONG).show()}
                }
            }.start()
        }
        if(group.isEmpty()){finish();return}
        group.forEach{child->
            val permitted=child===parent||project!=null&&AgentProject.same(project,child.s.url)
            child.captureDiagnostics(permitted){data->
                tabs[child.s.id]=data
                if(tabs.size==group.size)finish()
            }
        }
    }
    private val orchestrators=mutableStateMapOf<String,OrchestratorSession>()
    private val agentOutbox=AgentOutbox(changed={persistAgentRuntime()})
    private val archivedLoops=mutableMapOf<String,ArchivedLoop>()
    private var runtimeLoaded=false
    private var runtimeWriteWarning=false
    private fun persistAgentRuntime(){
        if(!runtimeLoaded)return
        val loops=archivedLoops.toMutableMap()
        SmartLoops.runs.forEach{(id,run)->loops[id]=ArchivedLoop(id,run.url,run.count,run.status.name)}
        val ok=runCatching{
            val encoded=AgentRuntimeCodec.encode(emptyList(),agentOutbox.snapshot(),loops.values.toList())
            getSharedPreferences("agent_runtime_v1",0).edit().putString("snapshot",encoded).apply()
        }.isSuccess
        if(!ok&&!runtimeWriteWarning){
            runtimeWriteWarning=true
            Toast.makeText(this,"Smart Agents: local recovery record could not be saved.",Toast.LENGTH_LONG).show()
        }
    }
    private fun restoreAgentRuntime(){
        val prefs=getSharedPreferences("agent_runtime_v1",0)
        val raw=prefs.getString("snapshot",null)
        if(raw!=null){
            val result=runCatching{AgentRuntimeCodec.decode(raw)}
            result.onSuccess{record->
                // Preserve the pre-migration audit snapshot; never restore old agent commands.
                if(record.teams.isNotEmpty()&&!prefs.contains("legacy_agents_backup")&&!prefs.edit().putString("legacy_agents_backup",raw).commit())return
                agentOutbox.restore(record.outbox)
                record.loops.forEach{archivedLoops[it.tab]=it}
                if(record.teams.isNotEmpty()||record.loops.any{it.state=="PAUSED"})
                    Toast.makeText(this,"Eski ajan gönderimleri tekrar başlatılmadı. Mevcut sekmelerden devam edebilirsin.",Toast.LENGTH_LONG).show()
            }.onFailure{
                // Preserve the damaged snapshot before replacing it.
                if(!prefs.edit().putString("corrupt_backup",raw).commit()){
                    Toast.makeText(this,"Smart Agents: recovery record unreadable; storage left untouched.",Toast.LENGTH_LONG).show()
                    return
                }
                Toast.makeText(this,"Smart Agents: recovery record unreadable; backup retained.",Toast.LENGTH_LONG).show()
            }
        }
        runtimeLoaded=true
    }
    private fun orchestratorRoot(session:Session)=session.agentParent.ifBlank{session.id}
    private fun orchestratorFor(session:Session):OrchestratorSession?{
        val root=orchestratorRoot(session)
        val o=orchestrators[root]?:return null
        val rootWindow=windows[root]?:return null
        if(!o.active(rootWindow.s.url))return null
        return if(root==session.id||AgentProject.same(o.project,session.url))o else null
    }
    private fun toggleOrchestrator(window:BrowserWindow){
        val id=window.s.id
        if(window.s.agentParent.isNotBlank())return
        val project=AgentProject.fromChat(window.s.url)?:return
        if(orchestrators.remove(id)==null){
            orchestrators[id]=OrchestratorSession(window.s.url,project,java.util.UUID.randomUUID().toString())
            Toast.makeText(this,"0-Orkestratör açık. Bir sonraki mesajınla görev dağıtabilirsin.",Toast.LENGTH_SHORT).show()
        }else Toast.makeText(this,"Orkestratör kapalı. Sekmeler ve Smart Loop korunuyor.",Toast.LENGTH_SHORT).show()
        windows.values.filter{orchestratorRoot(it.s)==id}.forEach{it.syncPromptHook(true)}
        refreshDock()
    }
    private fun updateOrchestratorWorker(root:String,stageId:String,w:OrchestratorWorker){
        val o=orchestrators[root]?:return
        val stage=o.stage?.takeIf{it.id==stageId}?:return
        orchestrators[root]=o.copy(stage=stage.replace(w))
        diagnostic(w.tab.ifBlank{root},"orchestrator_worker",w.state.name)
    }
    private fun orchestratorError(window:BrowserWindow,message:String){
        diagnostic(window.s.id,"orchestrator","manual_check")
        Toast.makeText(this,message.take(220),Toast.LENGTH_LONG).show()
    }
    private fun startOrchestratorStage(window:BrowserWindow,reply:CompletedReply,assignments:List<OrchestratorProtocol.Assignment>){
        val root=window.s.id
        val o=orchestratorFor(window.s)?:return
        if(root!=orchestratorRoot(window.s)||!o.active(reply.url)||!o.canStart(reply.userMessageId)){
            orchestratorError(window,"Önce mevcut aşamayı kontrol et; yeni görev dağıtılmadı.");return
        }
        val children=windows.values.filter{it.s.agentParent==root}
        val selected=assignments.map{a->a to children.filter{it.s.agentAlias==a.slot}}
        if(selected.any{it.second.size>1||it.second.any{child->!AgentProject.same(o.project,child.s.url)||AgentProject.sameConversation(child.s.url,o.rootUrl)}}||
            liveTabCapacity().groupAgents(root)+selected.count{it.second.isEmpty()}>MAX_AGENT_SESSIONS){
            orchestratorError(window,"Ajan sekmesi veya kapasite çakışması. Sekmeleri elle kontrol et.");return
        }
        val stageId=java.util.UUID.randomUUID().toString()
        val stage=OrchestratorStage(stageId,selected.map{(a,existing)->
            val child=existing.singleOrNull()
            OrchestratorWorker(a,tab=child?.s?.id.orEmpty(),
                boundUrl=child?.s?.url?.takeIf{AgentProject.fromChat(it)==o.project}.orEmpty(),
                baseline=child?.observedOrchestratorUser().orEmpty(),baselineKnown=child==null||
                    child.orchestratorObservationReady()&&(AgentProject.fromChat(child.s.url)==null||child.observedOrchestratorUser().isNotBlank()))
        })
        orchestrators[root]=o.copy(stage=stage,consumed=o.consumed+reply.userMessageId)
        for(w in stage.workers.filter{it.tab.isEmpty()}){
            if(!liveTabCapacity().canOpenAgent(root)){
                updateOrchestratorWorker(root,stageId,w.copy(state=AgentWork.BLOCKED,note="Sekme sınırı"));continue
            }
            val child=Session(start=o.project).apply{mode=Mode.MINI;lastUsed=0;agentParent=root;agentAlias=w.assignment.slot;agentRole=""}
            val opening=w.copy(tab=child.id)
            updateOrchestratorWorker(root,stageId,opening)
            if(add(child,restoring=true)==null)updateOrchestratorWorker(root,stageId,opening.copy(tab="",state=AgentWork.BLOCKED,note="Sekme açılamadı"))
        }
        windows.values.filter{orchestratorRoot(it.s)==root}.forEach{it.syncPromptHook(true)}
        BrowserState.store(this);refreshDock()
    }
    private fun readOrchestratorReply(window:BrowserWindow,reply:CompletedReply,o:JSONObject){
        val context=orchestratorFor(window.s)?:return
        val root=orchestratorRoot(window.s)
        if(window.s.id==root){
            if(reply.truncated||!o.optBoolean("orchestratorSafe"))return
            val identity=o.optString("replyIdentity").ifBlank{reply.userMessageId}
            if(identity.isBlank()||identity in context.consumed)return
            val plan=OrchestratorProtocol.parse(reply.text)
            if(plan!=null)startOrchestratorStage(window,reply.copy(userMessageId=identity),plan)
            else if(OrchestratorProtocol.hasPlan(reply.text))orchestratorError(window,"Görev dağılımı biçimi geçersiz. İstekleri ve GitHub bağlantılarını kontrol et.")
            return
        }
        val stage=context.stage?:return
        val w=stage.worker(window.s.id)?:return
        if(w.state !in setOf(AgentWork.OPENING,AgentWork.WORKING,AgentWork.BLOCKED,AgentWork.HANDSHAKE))return
        if(AgentProject.fromChat(reply.url)!=context.project||AgentProject.sameConversation(reply.url,context.rootUrl)||
            w.boundUrl.isNotBlank()&&!AgentProject.sameConversation(w.boundUrl,reply.url))return
        val exact=o.optBoolean("orchestratorExpected")||o.optBoolean("orchestratorAssignmentMatch")
        if(windows.values.any{it!==window&&AgentProject.sameConversation(it.s.url,reply.url)})return
        if(reply.truncated||!o.optBoolean("orchestratorSafe")||!w.acceptsDelivery(reply.userMessageId,exact,o.optBoolean("orchestratorFresh"))){
            if(w.expected.isNotBlank()&&w.state in setOf(AgentWork.HANDSHAKE,AgentWork.WORKING,AgentWork.BLOCKED)){
                val alert=if(!reply.truncated&&o.optBoolean("orchestratorSafe"))
                    OrchestratorProtocol.workerAlert(reply.text,o.optBoolean("relaySafe"))?:WorkerAlert.UNVERIFIED_REPLY
                    else WorkerAlert.UNVERIFIED_REPLY
                updateOrchestratorWorker(root,stage.id,w.copy(boundUrl=reply.url,replyAlert=alert,
                    observedReply=orchestratorReplyExcerpt(reply.text),note="Yanıt gözlendi; teslim teyitsiz"))
            }
            return
        }
        if(!OrchestratorProtocol.workerDone(reply.text)){
            val run=SmartLoops.visibleRun(window.s)?.takeIf{it.agentKey.isNotBlank()&&it.seen==reply.revision&&it.url==reply.url}
            val alert=OrchestratorProtocol.workerAlert(reply.text,o.optBoolean("relaySafe"))
                ?:if(run?.status==LoopStatus.RUNNING)null else WorkerAlert.UNVERIFIED_REPLY
            val updated=w.bindAssignment(reply.userMessageId,exact).copy(
                boundUrl=reply.url,replyAlert=alert,loopToken=run?.token?:w.loopToken,observedReply=orchestratorReplyExcerpt(reply.text))
            if(updated!=w)updateOrchestratorWorker(root,stage.id,updated)
            return
        }
        // A validated completion is also a late receipt for the active child.
        // Manual intervention can resolve the send lock without rewriting the uncertain audit.
        window.reconcileOrchestratorCompletion(reply.url,reply.userMessageId,o.optString("nativeReceiptId"))
        updateOrchestratorWorker(root,stage.id,w.bindAssignment(reply.userMessageId,exact).copy(boundUrl=reply.url,state=AgentWork.DONE,note="Teslim bildirildi",observedReply=orchestratorReplyExcerpt(reply.text)))
    }
    private fun currentOrchestratorAlerts(stage:OrchestratorStage):Map<String,WorkerAlert> =
        stage.workers.mapNotNull{w->
            val child=windows[w.tab]
            val run=child?.let{SmartLoops.visibleRun(it.s)}
            workerAlert(w,run,child?.teamFault().orEmpty())?.let{w.assignment.slot to it}
        }.toMap()
    private fun tickOrchestrator(window:BrowserWindow,url:String,ready:Boolean,draftClear:Boolean,userId:String,assignmentMatch:Boolean){
        val context=orchestratorFor(window.s)?:return
        val root=orchestratorRoot(window.s)
        val stage=context.stage?:return
        if(window.s.id==root){
            if(!stage.delivered()){
                val alerts=currentOrchestratorAlerts(stage)
                val observed=stage.observeAlerts(alerts)
                if(observed!=stage)orchestrators[root]=context.copy(stage=observed)
                val next=observed.nextAlerts(alerts)
                if(next.isEmpty()||!ready||!draftClear||!window.orchestratorCanSend()||!context.active(url))return
                val details=observed.workers.associate{w->
                    val child=windows[w.tab]
                    w.assignment.slot to ("Aşama: "+w.state.name+"; sohbet: "+(child?.s?.phase?.name?:"UNKNOWN")+
                        "; "+w.note.take(100)+if(w.observedReply.isBlank())"" else
                        "; son ajan yanıtı: "+JSONObject.quote(w.observedReply))
                }
                val claimed=observed.claimAlerts(next,details)
                orchestrators[root]=context.copy(stage=claimed)
                fun current()=orchestrators[root]?.let{live->
                    live.generation==context.generation&&live.active(window.s.url)&&live.stage?.let{wave->
                        wave.id==stage.id&&wave.alertNotice==claimed.alertNotice&&!wave.delivered()&&
                            next.all{(slot,kind)->currentOrchestratorAlerts(wave)[slot]==kind}
                    }==true
                }==true
                window.sendOrchestratorMessage(claimed.alertNotice!!.message(),::current){state,error->
                    val live=orchestrators[root]?.takeIf{it.generation==context.generation&&it.stage?.id==stage.id}?:return@sendOrchestratorMessage
                    val wave=live.stage!!
                    if(wave.alertNotice!=claimed.alertNotice)return@sendOrchestratorMessage
                    orchestrators[root]=live.copy(stage=wave.copy(alertNotice=claimed.alertNotice.copy(state=state)))
                    if(error.isNotBlank()&&!wave.delivered())orchestratorError(window,"Durum bildirimi teyit edilmedi. Sohbeti kontrol et veya mesajı elle kopyala.")
                }
                return
            }
            if(!stage.canNotify())return
            if(ready&&draftClear&&window.orchestratorHasUncertain()){
                orchestrators[root]=context.copy(stage=stage.copy(notice=OutboxState.UNCERTAIN))
                orchestratorError(window,"Tamamlanma bildirimi önceki teyitsiz gönderim nedeniyle engellendi. Mesajı elle kopyalayabilirsin.")
                return
            }
            if(!ready||!draftClear||!window.orchestratorCanSend())return
            if(!context.active(url))return
            orchestrators[root]=context.copy(stage=stage.copy(notice=OutboxState.PENDING))
            fun current()=orchestrators[root]?.let{it.generation==context.generation&&it.stage?.id==stage.id&&it.stage?.notice==OutboxState.PENDING&&it.active(window.s.url)}==true
            window.sendOrchestratorMessage(stage.message(),::current){state,error->
                val live=orchestrators[root]?.takeIf{it.generation==context.generation&&it.stage?.id==stage.id}?:return@sendOrchestratorMessage
                orchestrators[root]=live.copy(stage=live.stage!!.copy(notice=state))
                if(error.isNotBlank())orchestratorError(window,"Aşama bildirimi teyit edilmedi. Sohbeti kontrol et veya mesajı elle kopyala.")
            }
            return
        }
        var w=stage.worker(window.s.id)?:return
        if(w.state==AgentWork.DONE||w.state==AgentWork.STOPPED)return
        val valid=AgentProject.same(context.project,url)&&!AgentProject.sameConversation(url,context.rootUrl)&&
            windows.values.none{it!==window&&AgentProject.sameConversation(it.s.url,url)}&&
            (w.boundUrl.isBlank()||AgentProject.sameConversation(w.boundUrl,url))
        if(!valid){if(w.state!=AgentWork.BLOCKED)updateOrchestratorWorker(root,stage.id,w.copy(state=AgentWork.BLOCKED,note="Sohbet değişti; elle kontrol et"));return}
        if(!w.baselineKnown){
            if(!ready||!draftClear||AgentProject.fromChat(url)!=null&&userId.isBlank())return
            w=w.copy(baseline=userId,baselineKnown=true)
            updateOrchestratorWorker(root,stage.id,w)
        }
        if(w.freshTurn(userId)&&AgentProject.fromChat(url)==context.project&&w.assignmentTurn.isBlank()){
            if(assignmentMatch){
                updateOrchestratorWorker(root,stage.id,w.bindAssignment(userId,true).copy(boundUrl=url,state=AgentWork.WORKING,note="Görev turu doğrulandı"))
                return
            }
            if(w.state==AgentWork.OPENING){
                updateOrchestratorWorker(root,stage.id,w.copy(state=AgentWork.BLOCKED,note="Başka kullanıcı mesajı; görevi elle gönder"))
                orchestratorError(window,"Yeni mesaj bu aşamanın görevi değil. Görev bağlantısını kontrol et; otomatik gönderim yapılmadı.")
                return
            }
        }
        if(w.state==AgentWork.WORKING||w.state==AgentWork.HANDSHAKE||w.state==AgentWork.BLOCKED){
            // Even if ChatGPT has not rendered a readable response, report
            // a settled stop instead of keeping the coordinator waiting.
            if(w.expected.isNotBlank()&&w.state==AgentWork.WORKING&&window.unreadableSettledReply()&&
                w.replyAlert==null){
                updateOrchestratorWorker(root,stage.id,w.copy(replyAlert=WorkerAlert.UNVERIFIED_REPLY,
                    note="Üretim durdu; okunabilir yanıt henüz bulunamadı"))
            }
            return
        }
        if(w.boundUrl.isBlank()&&AgentProject.fromHome(url)!=context.project){
            updateOrchestratorWorker(root,stage.id,w.copy(state=AgentWork.BLOCKED,note="Görev bağlantısını elle gönder"));return
        }
        if(ready&&draftClear&&window.orchestratorHasUncertain()){
            updateOrchestratorWorker(root,stage.id,w.copy(state=AgentWork.BLOCKED,note="Önceki gönderim teyitsiz"))
            orchestratorError(window,"Önceki gönderim teyitsiz. Ajan sohbetini kontrol et; görev otomatik tekrar gönderilmedi.")
            return
        }
        if(!ready||!draftClear||!window.orchestratorCanSend())return
        val message=window.orchestratorAssignmentMessage(w.assignment)
        val sending=w.copy(expected=message,state=AgentWork.HANDSHAKE,note="Gönderiliyor")
        updateOrchestratorWorker(root,stage.id,sending)
        fun current()=orchestrators[root]?.let{it.generation==context.generation&&it.stage?.id==stage.id&&it.stage?.worker(window.s.id)?.state==AgentWork.HANDSHAKE&&it.active(windows[root]?.s?.url.orEmpty())}==true
        window.sendOrchestratorMessage(message,::current){state,error->
            val live=orchestrators[root]?.takeIf{it.generation==context.generation&&it.stage?.id==stage.id}?:return@sendOrchestratorMessage
            val worker=live.stage?.worker(window.s.id)?.takeIf{it.state==AgentWork.HANDSHAKE}?:return@sendOrchestratorMessage
            val bound=window.s.url.takeIf{AgentProject.fromChat(it)==live.project&&!AgentProject.sameConversation(it,live.rootUrl)}.orEmpty()
            updateOrchestratorWorker(root,stage.id,worker.copy(boundUrl=bound.ifBlank{worker.boundUrl},
                state=if(state==OutboxState.CONFIRMED)AgentWork.WORKING else AgentWork.BLOCKED,
                note=if(error.isBlank())"Gönderildi" else "Gönderim teyitsiz; elle kontrol et"))
            if(error.isNotBlank())orchestratorError(window,"Görev mesajı teyit edilmedi. Sohbeti kontrol et; otomatik tekrar yok.")
        }
    }
    private fun orchestratorRecoveryMessage(session:Session):String?{
        val context=orchestratorFor(session)?:return null
        val stage=context.stage?:return null
        if(session.id==orchestratorRoot(session))return stage.message().takeIf{stage.delivered()&&(stage.notice==null||stage.notice in setOf(OutboxState.DROPPED,OutboxState.UNCERTAIN))}
            ?:stage.alertRecovery(currentOrchestratorAlerts(stage))?.message()
        val w=stage.worker(session.id)?:return null
        return OrchestratorProtocol.assignmentMessage(w.assignment).takeIf{w.state==AgentWork.BLOCKED}
    }
    private val contextTransfer=ChatContextTransfer()
    private val contextHandler=Handler(Looper.getMainLooper())
    private val contextExpiry=object:Runnable{
        override fun run(){scheduleContextExpiry()}
    }
    private fun scheduleContextExpiry(){
        contextHandler.removeCallbacks(contextExpiry)
        contextTransfer.nextExpiry(SystemClock.elapsedRealtime())?.let{contextHandler.postDelayed(contextExpiry,it)}
    }
    private lateinit var wm:WindowManager
    private var downloadBar:DownloadBar?=null
    private fun showDownloads(){
        closeSessionChooser();closeReplyPopup()
        windows.values.toList().filter{it.s.mode!=Mode.MINI}.forEach{it.change(Mode.MINI)}
        DownloadCenter.open(this)
    }
    private lateinit var overlayContext:Context
    private val appearanceListener=SharedPreferences.OnSharedPreferenceChangeListener{_,_->windows.values.toList().forEach{it.applyAppearance()}}
    private var switching=false
    private var sessionChooser:SessionChooser?=null
    private fun closeSessionChooser(){
        val old=sessionChooser;sessionChooser=null;old?.close()
    }
    private fun showSessionChooser(shortcuts:Boolean){
        if(shuttingDown||Picker.active||MediaPermissionFlow.current!=null||windows.isEmpty()||windows.values.any{it.s.mode!=Mode.MINI})return
        closeSessionChooser();closeReplyPopup()
        val cards=dockSessions().mapNotNull{session->windows[session.id]?.let{SessionCard(session,null)}}
        val chooser=SessionChooser(overlayContext,wm,bounds(),cards,shortcuts,
            canAdd={liveTabCapacity().canOpenNormal},
            capture={id->windows[id]?.capturePreview()},
            onDismiss={closeSessionChooser()},
            onSelect={id->closeSessionChooser();selectWindow(id)},
            onRemove={id->windows[id]?.let{remove(it)}},
            onNew={url->closeSessionChooser();add(Session(start=url))})
        sessionChooser=chooser
        if(!chooser.show())closeSessionChooser() else downloadBar?.raise()
    }
    private var replyPopup:ReplyPopup?=null
    private var replyPopupId:String?=null
    private fun closeReplyPopup(){
        val old=replyPopup;replyPopup=null;replyPopupId=null
        old?.close()
    }
    private fun showReplyPopup(id:String,reply:CompletedReply,automatic:Boolean){
        val target=windows[id]?:return
        if(shuttingDown||LoopLibraryVisibility.visible||Picker.active||MediaPermissionFlow.current!=null||
            windows.values.any{it.s.mode!=Mode.MINI}||!target.matchesReply(reply))return
        if(sessionChooser!=null||automatic&&(replyPopup!=null||windows.values.any{it.isDockGestureActive()}))return
        closeReplyPopup()
        val popup=ReplyPopup(overlayContext,wm,bounds(),reply,target.s.title,
            onClose={closeReplyPopup()},
            onOpen={closeReplyPopup();selectWindow(id)},
            onMedia={closeReplyPopup();MediaHistory.open(this)},
            onAttachment={index->target.previewAttachment(reply,index)},
            onSend={message,done->target.sendQuickReply(reply,message,done)})
        replyPopup=popup;replyPopupId=id
        if(!popup.show()){closeReplyPopup();Toast.makeText(this,tr("Yanıt penceresi açılamadı.","Could not open reply window."),Toast.LENGTH_SHORT).show()}
        else {target.acknowledgeDock();downloadBar?.raise()}
    }
    private fun openDockSession(id:String){
        val target=windows[id]?:return
        val reply=target.completedReply
        if(ReplySettings.value.mode==ReplyMode.POPUP&&reply!=null&&target.matchesReply(reply))
            showReplyPopup(id,reply,false)
        else selectWindow(id)
    }
    private val mediaSessions=mutableMapOf<String,Int>()
    private var foregroundTypes:Int?=null
    private var shuttingDown=false
    private fun updateCaptureTypes(id:String,resources:Array<String>):Boolean {
        val previous=mediaSessions[id]
        var mask=previous?:0
        if(resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE))mask=mask or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        if(resources.contains(PermissionRequest.RESOURCE_VIDEO_CAPTURE))mask=mask or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        mediaSessions[id]=mask
        return try{notifyForeground();true}catch(e:Exception){
            if(previous==null)mediaSessions.remove(id)else mediaSessions[id]=previous
            android.util.Log.w("FloatingBrowser","Media foreground promotion denied",e)
            false
        }
    }
    private fun restoreCaptureTypes(id:String,previous:Int?){
        if(previous==null)mediaSessions.remove(id)else mediaSessions[id]=previous
        if(!shuttingDown)runCatching{notifyForeground()}
    }
    private fun clearCaptureTypes(id:String){
        if(mediaSessions.remove(id)!=null&&!shuttingDown)
            runCatching{notifyForeground()}.onFailure{android.util.Log.w("FloatingBrowser","Media foreground update failed",it)}
    }
    private fun recent()=orderedSessions(BrowserState.sessions.toList())
    private fun groupRoot(session:Session)=agentGroupRoot(session,BrowserState.sessions.toList())
    private fun dockSessions()=recent().map{session->windows[groupRoot(session)]?.s?:session}.distinctBy{it.id}
    private fun dockHost(id:String)=!switching&&windows.isNotEmpty()&&windows.values.all{it.s.mode==Mode.MINI}&&dockSessions().firstOrNull()?.id==id
    private fun refreshDock(){if(Picker.active||MediaPermissionFlow.current!=null)closeSessionChooser();if(!switching){windows.values.toList().forEach{it.layout()};downloadBar?.sync()}}
    private fun selectWindow(id:String,requestFocus:Boolean=true){
        val target=windows[id]?:return
        diagnostic(id,"tab_selected")
        closeSessionChooser();closeReplyPopup()
        switching=true
        try{
            windows.values.toList().filter{it!==target&&it.s.mode!=Mode.MINI}.forEach{it.change(Mode.MINI)}
            target.s.lastUsed=maxOf(System.currentTimeMillis(),(recent().firstOrNull()?.lastUsed?:0L)+1)
            target.activate(requestFocus)
            BrowserState.store(this)
        }finally{switching=false;refreshDock()}
    }
    private fun autoExpand(id:String){
        if(LoopLibraryVisibility.visible||sessionChooser!=null||MediaPermissionFlow.current!=null||Picker.active||windows.values.any{it.s.mode!=Mode.MINI})return
        val host=dockSessions().firstOrNull()?.id?.let{windows[it]}
        if(host?.deferDockExpansion(id)==true)return
        selectWindow(id,false)
    }
    override fun onBind(intent:Intent?)=null
    override fun onCreate(){super.onCreate();PromptHooks.load(this);PromptHooks.changed={windows.values.toList().forEach{it.syncPromptHook()}};SmartLoops.load(this);SmartLoops.agentSettingChanged={windows.values.toList().forEach{it.refreshAgentSetting()}};SmartLoops.agentRunChanged={id->windows[id]?.syncPromptHook();persistAgentRuntime()};SmartLoops.agentTimeExtended={id->windows[id]?.refreshExtendedLoop()};LoopLibraryVisibility.changed={if(LoopLibraryVisibility.visible){closeSessionChooser();closeReplyPopup()};refreshDock()};AutomationSettings.load(this);ReplySettings.load(this);AppearanceSettings.load(this);BrowserState.loadDock(this);PageLibrary.load(this);restoreAgentRuntime()
        getSharedPreferences(AppearanceSettings.PREFS,0).registerOnSharedPreferenceChangeListener(appearanceListener)
        overlayContext=if(Build.VERSION.SDK_INT>=30) {
            val display=(getSystemService(DISPLAY_SERVICE) as android.hardware.display.DisplayManager).getDisplay(android.view.Display.DEFAULT_DISPLAY)
            createDisplayContext(requireNotNull(display)).createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,null)
        }else this
        wm=overlayContext.getSystemService(WINDOW_SERVICE) as WindowManager
        DownloadCenter.load(this)
        downloadBar=DownloadBar(overlayContext,wm,{bounds()},{!shuttingDown&&!LoopLibraryVisibility.visible&&MediaPermissionFlow.current==null&&!Picker.active},{showDownloads()})
        val nm=getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel("live",tr("Canlı tarayıcı","Live browser"),NotificationManager.IMPORTANCE_LOW))
        notifyForeground()
    }
    private fun notifyForeground(){
        val pi=PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop=PendingIntent.getService(this,1,Intent(this,BrowserService::class.java).setAction("stop"),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val media=mediaSessions.values.fold(0){acc,value->acc or value}
        val allowed=buildList {
            if(media and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE!=0)add(tr("Mikrofon","Microphone"))
            if(media and ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA!=0)add(tr("Kamera","Camera"))
        }
        val summary=tr("Canlı oturumlar: ","Live sessions: ")+windows.size+if(allowed.isEmpty())"" else " · "+allowed.joinToString(" / ")+tr(" izinli"," allowed")
        val n=Notification.Builder(this,"live").setContentTitle("Floating Browser").setContentText(summary)
            .setSmallIcon(com.osman.floatingbrowser.R.drawable.ic_float).setContentIntent(pi).setOngoing(true).addAction(Notification.Action.Builder(null,tr("Kapat","Close"),stop).build()).build()
        // Never implicitly start every manifest-declared foreground-service type.
        val types=(if(Build.VERSION.SDK_INT>=34)ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0) or
            (if(Build.VERSION.SDK_INT>=30)media else 0)
        if(foregroundTypes!=types){
            if(Build.VERSION.SDK_INT>=29)startForeground(12,n,types)else startForeground(12,n)
            foregroundTypes=types
        }else (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(12,n)
    }
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        if(!Settings.canDrawOverlays(this)){stopSelf();return START_NOT_STICKY}
        when(intent?.action){
            "open"->{if(windows.isEmpty())restoreWindows()
                add(Session(start=intent.getStringExtra("url")?:"https://chatgpt.com/"))}
            "library"->{if(windows.isEmpty())restoreWindows()
                intent.getStringExtra("url")?.let(::openLibraryLink)}
            "restore"->if(windows.isEmpty())restoreWindows()
            "resume"->{
                if(windows.isEmpty())restoreWindows(BrowserState.resumeCandidates(this))
                val requested=intent.getStringExtra("id")
                if(requested!=null&&!windows.containsKey(requested)){
                    BrowserState.pending(requested)?.let{saved->
                        if(saved.mode!=Mode.MINI){saved.restoreMode=saved.mode;saved.mode=Mode.MINI}
                        add(saved,restoring=true)
                    }
                }
                val target=requested?.takeIf{windows.containsKey(it)}?:recent().firstOrNull()?.id
                target?.let{selectWindow(it)}
            }
            "expand"->intent.getStringExtra("id")?.let(::selectWindow)
            "close"->windows[intent.getStringExtra("id")]?.let{remove(it)}
            "stop"->{if(saveAndCloseApplication())return START_NOT_STICKY}
            else -> if(windows.isEmpty())restoreWindows()
        }
        if(windows.isEmpty())stopSelf() else notifyForeground()
        return if(windows.isEmpty()) START_NOT_STICKY else START_STICKY
    }
    private fun saveAndCloseApplication():Boolean{
        if(shuttingDown)return true
        if(!BrowserState.saveAndClearWorkspace(this)){
            Toast.makeText(this,tr("Oturum kaydedilemedi; uygulama açık bırakıldı.","Could not save workspace; the app remains open."),Toast.LENGTH_LONG).show()
            return false
        }
        persistAgentRuntime()
        shuttingDown=true
        closeSessionChooser();closeReplyPopup()
        // Preserve the saved snapshot, not live renderer memory. No process kill.
        BrowserState.sessions.clear()
        downloadBar?.close();downloadBar=null
        windows.values.toList().forEach{it.dispose()};windows.clear()
        runCatching{CookieManager.getInstance().flush()}
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        // Remove only this application's tasks, including an already open dashboard.
        runCatching{(getSystemService(ACTIVITY_SERVICE) as ActivityManager).appTasks.forEach{it.finishAndRemoveTask()}}
        return true
    }
    private fun openLibraryLink(url:String){
        if(!LibraryPolicy.recordable(url))return
        val existing=windows.values.firstOrNull{it.s.url==url}
        if(existing!=null)selectWindow(existing.s.id)else add(Session(start=url))
    }
    private fun restoreWindows(restored:List<Session> = BrowserState.restore(this)){
        val ordered=orderedSessions(restored)
        val active=ordered.firstOrNull{it.mode!=Mode.MINI}?.id
        BrowserState.rememberRestore(ordered)
        switching=true
        try{ordered.sortedBy{if(it.id==active)0 else 1}.forEachIndexed{index,session->
            if(session.mode!=Mode.MINI&&session.id!=active){session.restoreMode=session.mode;session.mode=Mode.MINI}
            add(session,restoring=true,restoreDelayMs=(index*300L).coerceAtMost(1800L))
        }}finally{switching=false;refreshDock();BrowserState.store(this)}
    }
    private fun liveTabCapacity()=localTabCapacity(windows.values.map{it.s})
    private fun add(s:Session,load:Boolean=true,restoring:Boolean=false,restoreDelayMs:Long=0L):BrowserWindow? {
        // Restoring preserves existing saved tabs; only fresh allocations
        // are limited. Agents are checked separately in driveTeam.
        if(!restoring&&!liveTabCapacity().canOpenNormal){Toast.makeText(this,tr("Normal pencere sınırı: $MAX_LIVE_SESSIONS. Ajanlar ayrı sayılır.","Normal window limit: $MAX_LIVE_SESSIONS. Agents count separately."),Toast.LENGTH_SHORT).show();return null}
        AppearanceSettings.value.applyTo(s)
        val previouslySaved=BrowserState.pending(s.id)!=null
        val w=try{BrowserWindow(s)}catch(e:Exception){
            // Saved records stay in the restore queue. A constructor failure
            // must not crash the service or replace the saved workspace.
            BrowserState.store(this);Toast.makeText(this,tr("Pencere açılamadı; kayıt korundu","Could not open window; saved record retained"),Toast.LENGTH_SHORT).show()
            return null
        }
        windows[s.id]=w;BrowserState.sessions.add(s)
        return try{
            w.attach(load,restoreDelayMs)
            BrowserState.restored(s.id)
            downloadBar?.raise()
            if(!restoring)selectWindow(s.id)
            BrowserState.store(this);notifyForeground();refreshDock();w
        }catch(e:Exception){
            windows.remove(s.id);BrowserState.sessions.remove(s);if(previouslySaved)BrowserState.rememberRestore(listOf(s));runCatching{w.dispose()};BrowserState.store(this);refreshDock();Toast.makeText(this,tr("Pencere açılamadı","Could not open window"),Toast.LENGTH_SHORT).show();null}
    }
    private fun remove(w:BrowserWindow){
        BrowserState.sessions.filter{it.agentParent==w.s.id}.forEach{it.agentParent="";it.agentAlias="";it.agentRole=""}
        val owner=orchestratorRoot(w.s)
        if(owner==w.s.id)orchestrators.remove(owner)
        else orchestrators[owner]?.stage?.let{stage->stage.worker(w.s.id)?.let{member->
            if(member.state!=AgentWork.DONE)updateOrchestratorWorker(owner,stage.id,member.copy(tab="",state=AgentWork.BLOCKED,note="Sekme kapatıldı; elle devam et"))
        }}
        if(replyPopupId==w.s.id)closeReplyPopup();sessionChooser?.removeCard(w.s.id);windows.remove(w.s.id);BrowserState.sessions.remove(w.s);w.dispose();BrowserState.store(this)
        if(windows.isEmpty()){closeSessionChooser();stopSelf()} else {notifyForeground();refreshDock()}}
    private fun focus(w:BrowserWindow){windows.values.forEach{if(it!==w)it.setFocus(false)};w.setFocus(true)}
    override fun onTrimMemory(level:Int){
        super.onTrimMemory(level)
        if(level>=android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
            windows.values.toList().forEach{it.trimIdleResources()}
    }
    override fun onLowMemory(){
        super.onLowMemory()
        windows.values.toList().forEach{it.trimIdleResources()}
    }
    private val settleConfiguration=Runnable{
        if(!shuttingDown){windows.values.toList().forEach{it.layout()};downloadBar?.sync()}
    }
    override fun onConfigurationChanged(newConfig:android.content.res.Configuration){
        super.onConfigurationChanged(newConfig)
        closeSessionChooser();closeReplyPopup()
        windows.values.toList().forEach{it.layout()}
        downloadBar?.sync()
        // WindowMetrics and insets can settle after the configuration callback.
        contextHandler.removeCallbacks(settleConfiguration)
        contextHandler.postDelayed(settleConfiguration,180)
    }
    override fun onDestroy(){persistAgentRuntime();shuttingDown=true;PromptHooks.changed=null;SmartLoops.agentSettingChanged=null;SmartLoops.agentRunChanged=null;SmartLoops.agentTimeExtended=null;LoopLibraryVisibility.changed=null;SmartLoops.stopAll();contextHandler.removeCallbacks(contextExpiry);contextHandler.removeCallbacks(settleConfiguration);contextTransfer.clear();closeSessionChooser();downloadBar?.close();downloadBar=null;closeReplyPopup();Picker.cancelAll();MediaPermissionFlow.cancelAll();getSharedPreferences(AppearanceSettings.PREFS,0).unregisterOnSharedPreferenceChangeListener(appearanceListener);BrowserState.store(this);windows.values.toList().forEach{it.dispose()};windows.clear();BrowserState.sessions.clear();super.onDestroy()}
    private fun dp(n:Int)=(n*resources.displayMetrics.density).roundToInt()
    @Suppress("DEPRECATION")
    private fun bounds():Rect {
        if(Build.VERSION.SDK_INT>=30){
            val m=wm.currentWindowMetrics;val b=Rect(m.bounds);val i=m.windowInsets.getInsetsIgnoringVisibility(AndroidInsets.Type.systemBars() or AndroidInsets.Type.displayCutout())
            return Rect(b.left+i.left,b.top+i.top,b.right-i.right,b.bottom-i.bottom)
        }
        val p=android.graphics.Point();wm.defaultDisplay.getSize(p);return Rect(0,0,p.x,p.y)
    }
    inner class BrowserWindow(val s:Session) {
        private val owner=WindowOwner()
        private var toolbarEditing by mutableStateOf(false)
        private var toolbarGesture:ToolbarDragGesture?=null
        private var agentStripBounds:ComposeRect?=null
        private var toolbarCancelled=false
        private val root=object:FrameLayout(overlayContext){
            override fun startActionModeForChild(originalView:View,callback:ActionMode.Callback):ActionMode? =
                beginSelectionMode(originalView,callback,ActionMode.TYPE_PRIMARY)
            override fun startActionModeForChild(originalView:View,callback:ActionMode.Callback,type:Int):ActionMode? =
                beginSelectionMode(originalView,callback,type)
            private fun cancelToolbarChild(event:MotionEvent){
                val cancel=MotionEvent.obtain(event)
                cancel.action=MotionEvent.ACTION_CANCEL
                try{super.dispatchTouchEvent(cancel)}finally{cancel.recycle()}
            }
            override fun dispatchTouchEvent(event:MotionEvent):Boolean {
                if(MediaPermissionFlow.current!=null||Picker.active)return false
                if(event.action==MotionEvent.ACTION_OUTSIDE){
                    // IME windows sit above overlays; an outside event can be a keyboard tap.
                    if(keyboard>0 || imeVisible())return false
                    if(pickerOpen)return false
                    if(managerOpen&&managerTab==4){showManager(false);return false}
                    if(selectionMode!=null||linkMenu!=null){closeContextMenus();return false}
                    val target=AutomationSettings.value.outside(s.mode,menuOpen)
                    if(target!=null)change(target)
                    else if(!menuOpen&&focused){setFocus(false);layout()}
                    return false
                }
                if(s.mode==Mode.MINI)return miniTouch(event)
                if(event.actionMasked==MotionEvent.ACTION_DOWN){
                    toolbarGesture=null;toolbarCancelled=false
                    if(!focused)focus(this@BrowserWindow)
                    // Use screen coordinates: local coordinates move with the overlay.
                    if(s.mode==Mode.FLOAT&&!toolbarEditing&&!nativeOpen&&!managerOpen&&!menuOpen&&keyboard==0&&!imeVisible()){
                        val pos=IntArray(2);chrome.getLocationOnScreen(pos)
                        if(toolbarOwnsDrag(event.rawX-pos[0],event.rawY-pos[1],chrome.width,chrome.height,agentStripBounds)){
                            toolbarGesture=ToolbarDragGesture(event.rawX,event.rawY,ViewConfiguration.get(overlayContext).scaledTouchSlop.toFloat())
                        }
                    }
                    val handled=super.dispatchTouchEvent(event)
                    return handled||toolbarGesture!=null
                }
                val gesture=toolbarGesture
                if(gesture!=null){
                     when(event.actionMasked){
                        MotionEvent.ACTION_MOVE->{
                            if(toolbarCancelled)return true
                            val wasDragging=gesture.dragging
                            val delta=gesture.move(event.rawX,event.rawY)
                            if(delta!=null){
                                if(!wasDragging){cancelToolbarChild(event);dragStart()}
                                drag(delta.first,delta.second)
                                return true
                            }
                            super.dispatchTouchEvent(event);return true
                        }
                        MotionEvent.ACTION_POINTER_DOWN->{
                            if(!toolbarCancelled){
                                if(gesture.dragging)dragEnd()else cancelToolbarChild(event)
                                toolbarCancelled=true
                            }
                            return true
                        }
                        MotionEvent.ACTION_UP,MotionEvent.ACTION_CANCEL->{
                            toolbarGesture=null
                            if(toolbarCancelled){toolbarCancelled=false;return true}
                            if(gesture.dragging){
                                if(event.actionMasked==MotionEvent.ACTION_UP)gesture.move(event.rawX,event.rawY)?.let{drag(it.first,it.second)}
                                dragEnd()
                                return true
                            }
                            super.dispatchTouchEvent(event);return true
                        }
                        else->if(toolbarCancelled||gesture.dragging)return true
                    }
                }
                return super.dispatchTouchEvent(event)
            }
            override fun dispatchKeyEvent(event:KeyEvent):Boolean {
                if(event.keyCode==KeyEvent.KEYCODE_BACK && event.action==KeyEvent.ACTION_UP && s.mode!=Mode.MINI && keyboard==0){
                    if(selectionMode!=null||linkMenu!=null)closeContextMenus()
                    else if(menuOpen)menuOpen=false
                    else if(nativeOpen)closeNativeComposer() else if(managerOpen){if(managerTab==4&&menuSection!=BrowserMenuSection.MAIN)menuSection=BrowserMenuSection.MAIN else showManager(false)}else if(web.canGoBack())web.goBack()else change(Mode.MINI)
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }
        private val content=LinearLayout(overlayContext).apply{orientation=LinearLayout.VERTICAL}
        private val chrome=ComposeView(overlayContext)
        private val bubble=ComposeView(overlayContext)
        private val manager=ComposeView(overlayContext)
        private var managerOpen by mutableStateOf(false)
        private var managerTab by mutableIntStateOf(0)
        private var bottomBar=false
        private var pageEpoch=0L
        private var faviconOrigin=""
        private var faviconSource:Bitmap?=null
        private fun iconOrigin(url:String?):String{
            val u=Uri.parse(url.orEmpty())
            return if(u.scheme in setOf("https","http")&&u.host!=null)u.scheme+"://"+u.host+":"+u.port else ""
        }
        private fun resetSiteIcon(url:String?){
            val origin=iconOrigin(url)
            if(origin!=faviconOrigin){
                faviconOrigin=origin;faviconSource=null;s.siteIcon=null
            }
        }
        private fun receiveSiteIcon(view:WebView,icon:Bitmap?){
            if(view!==web||icon==null||icon.isRecycled||icon.width<1||icon.height<1)return
            val origin=iconOrigin(view.url)
            if(origin.isEmpty()||origin!=faviconOrigin||faviconSource===icon)return
            // Chromium supplies the site's icon; no separate request or injected DOM.
            // Keep only a tiny image, and choose a contrasting plate for dark/light glyphs.
            val maxSide=maxOf(icon.width,icon.height)
            val scaled=if(maxSide>96)Bitmap.createScaledBitmap(icon,
                (icon.width*96.0/maxSide).roundToInt().coerceAtLeast(1),
                (icon.height*96.0/maxSide).roundToInt().coerceAtLeast(1),true)else icon
            val lightPlate=runCatching{
                var sum=0.0;var weight=0.0
                for(y in 0..7)for(x in 0..7){
                    val pixel=scaled.getPixel(x*(scaled.width-1)/7,y*(scaled.height-1)/7)
                    val alpha=android.graphics.Color.alpha(pixel)/255.0
                    sum+=(.2126*android.graphics.Color.red(pixel)+.7152*android.graphics.Color.green(pixel)+.0722*android.graphics.Color.blue(pixel))*alpha
                    weight+=alpha
                }
                weight>0&&sum/weight<115
            }.getOrDefault(false)
            faviconSource=icon
            s.siteIcon=SiteIcon(scaled.asImageBitmap(),lightPlate)
        }
        private var pollPending=false
        private var pollTicket=0L
        private var replyReadTicket=0L
        private var agentScanSettling by mutableStateOf(false)
        private var agentReplyReading by mutableStateOf(false)
        private var agentSendFailed by mutableStateOf(false)
        var completedReply:CompletedReply?=null
            private set
        private var readRevision=-1
        private var readUrl=""
        private var dockReadRevision by mutableIntStateOf(0)
        private var dockReplyRevision by mutableIntStateOf(0)
        private var dockSeenTerminal by mutableStateOf("")
        private fun chatVisible()=attached&&s.mode!=Mode.MINI&&focused&&!managerOpen&&!nativeOpen&&
            !Picker.active&&MediaPermissionFlow.current==null&&!LoopLibraryVisibility.visible&&
            getSystemService(PowerManager::class.java)?.isInteractive==true
        internal fun acknowledgeDock(){
            dockReadRevision=dockReplyRevision
            SmartLoops.visibleRun(s)?.takeIf{it.status==LoopStatus.DONE||it.status==LoopStatus.STOPPED}?.let{
                dockSeenTerminal=it.token+":"+it.status.name
            }
        }
        private fun observeDock(phase:Phase,revision:Int){
            if(phase==Phase.READY&&revision>0)dockReplyRevision=revision
            if(chatVisible())acknowledgeDock()
        }
        internal fun dockPhase():Phase=dockDisplayPhase(s.phase,dockReplyRevision,dockReadRevision)
        internal fun dockTask():LoopRun?=SmartLoops.visibleRun(s)?.takeIf{dockLoopVisible(it.status,it.token,dockSeenTerminal)}
        private fun resetDockRead(){dockReplyRevision=0;dockReadRevision=0;dockSeenTerminal=""}
        private var agentCapabilityKey=java.util.UUID.randomUUID().toString().replace("-","")
        private val commandLedger=AgentCommandLedger()
        private fun agentCommandKey()=if(SmartLoops.agentEnabled)AgentLoopProtocol.commandKey(agentCapabilityKey,SmartLoops.visibleRun(s),SystemClock.elapsedRealtime()) else ""
        private fun loopSuffix():String{
            if(!SmartLoops.agentEnabled)return ""
            return "\n\n"+(AgentLoopProtocol.compactActiveHook(SmartLoops.visibleRun(s),SystemClock.elapsedRealtime())?:AgentLoopProtocol.capability(agentCapabilityKey))
        }
        private fun agentSuffix():String{
            val role=orchestratorFor(s)?.let{if(s.agentParent.isBlank())"0" else s.agentAlias.takeIf{it in OrchestratorProtocol.slots}}
            return loopSuffix()+(role?.let{"\n\n"+OrchestratorProtocol.rolePrompt(it)}?:"")
        }
        // Only live, per-window proof. Never store private message text in the outbox.
        private var liveSendReceipt:LiveSendReceipt?=null
        private fun receiptConfig(url:String):JSONObject?{
            val candidate=liveSendReceipt?:return null
            val p=candidate.bind(url)?:run{liveSendReceipt=null;return null}
            liveSendReceipt=p
            if(!p.armed)return null
            return JSONObject().put("id",p.id).put("route",p.route).put("bound",p.bound).put("before",p.before)
                .put("text",p.text).put("key",p.key).put("step",p.step).put("generation",p.generation)
        }
        private fun recordSendIntent(o:JSONObject){
            val p=liveSendReceipt?:return
            if(p.armed||p.id!=o.optString("id")||p.route!=o.optString("url")||!p.accepts(web.url.orEmpty()))return
            liveSendReceipt=p.copy(before=o.optString("before").take(128),armed=true)
            syncPromptHook(true)
        }
        private var orchestratorUser=""
        private var orchestratorObservedUrl=""
        private var orchestratorObserved=false
        internal fun unreadableSettledReply()=s.phase==Phase.READY&&teamReadySince>0L&&
            SystemClock.elapsedRealtime()-teamReadySince>=6000L&&!quickSending&&!agentReplyReading&&
            completedReply==null&&!SmartLoops.active(s.id)
        internal fun observedOrchestratorUser()=orchestratorUser
        internal fun orchestratorObservationReady()=orchestratorObserved&&orchestratorObservedUrl==s.url
        internal fun orchestratorCanSend()=attached&&!rendererUnresponsive&&!quickSending&&!nativeSending&&!nativeOpen&&nativeDraft.text.isBlank()&&
            s.phase in setOf(Phase.IDLE,Phase.READY)&&!teamSendUncertain&&
            (s.phase!=Phase.READY||teamObservedRevision<=0||completedReply?.revision==teamObservedRevision)&&
            !SmartLoops.blocksManual(s.id)&&!Picker.active&&MediaPermissionFlow.current==null&&
            NativeChatInput.allowed(web.url.orEmpty())&&teamOnline&&teamPageFault.isBlank()&&!managerOpen
        internal fun orchestratorAssignmentMessage(a:OrchestratorProtocol.Assignment)=OrchestratorProtocol.assignmentMessage(a)+loopSuffix()
        internal fun sendOrchestratorMessage(message:String,guard:()->Boolean,done:(OutboxState,String)->Unit){
            if(!orchestratorCanSend()||!guard()){done(OutboxState.DROPPED,"Gönderim hazır değil");return}
            val id=java.util.UUID.randomUUID().toString()
            var outcome=OutboxState.DROPPED
            sendPreparedMessage(web.url.orEmpty(),message,null,{
                guard()&&!nativeOpen&&nativeDraft.text.isBlank()&&!nativeSending&&!SmartLoops.blocksManual(s.id)&&
                    !Picker.active&&MediaPermissionFlow.current==null&&teamOnline&&teamFault().isBlank()
            },evidence={sendAttemptEvidence(id,it)},outboxId=id,onAttemptState={outcome=it}){error->done(outcome,error)}
        }
        internal fun teamFault():String=when{
            rendererUnresponsive->"Renderer unresponsive"
            s.phase==Phase.ACTION||teamPageFault=="APPROVAL"->"Approval required"
            teamPageFault=="CONTEXT_LIMIT"->"Context limit"
            teamPageFault=="USAGE_LIMIT"->"Usage limit; wait for provider"
            teamPageFault=="NETWORK"->"Network error"
            s.phase==Phase.ERROR->s.error.ifBlank{"Chat error"}
            else->""
        }
        private var teamOnline by mutableStateOf(true)
        private var teamPageFault=""
        private var uncertainAttemptId by mutableStateOf<String?>(null)
        private var uncertainAttempt:OutboxAttempt?=null
        private val teamSendUncertain get()=uncertainAttemptId!=null
        private fun sendAttemptEvidence(id:String,uncertain:Boolean){
            if(uncertain){
                val record=agentOutbox.find(id)?:return
                if(uncertainAttemptId==null||uncertainAttemptId==id){
                    uncertainAttemptId=id;uncertainAttempt=record
                }
            }else if(uncertainAttemptId==id){uncertainAttemptId=null;uncertainAttempt=null}
        }
        private fun confirmAttempt(id:String){
            agentOutbox.transition(id,OutboxState.CONFIRMED)
            sendAttemptEvidence(id,false)
        }
        private fun releaseAttempt(reason:String){
            if(uncertainAttemptId==null)return
            // Keep the immutable UNCERTAIN audit record; only release its send lock.
            diagnostic(s.id,"uncertainty_released",reason)
            uncertainAttemptId=null;uncertainAttempt=null
        }
        internal fun orchestratorHasUncertain()=teamSendUncertain
        private fun recoveryWorker(ticket:ManualOrchestratorRecovery):OrchestratorWorker?{
            val context=orchestratorFor(s)?:return null
            val stage=context.stage?:return null
            if(ticket.tab!=s.id||ticket.generation!=context.generation||ticket.stage!=stage.id||
                ticket.epoch!=pageEpoch||ticket.url!=web.url||ticket.url!=s.url||
                s.agentParent.isBlank()||AgentProject.fromChat(ticket.url)!=context.project||
                AgentProject.sameConversation(context.rootUrl,ticket.url)||
                windows.values.any{it!==this&&AgentProject.sameConversation(it.s.url,ticket.url)})return null
            return stage.worker(s.id)?.takeIf{it.manuallyStarted(ticket.url,ticket.user)!=null}
        }
        internal fun manualRecoveryTicket():ManualOrchestratorRecovery?{
            val context=orchestratorFor(s)?:return null
            val stage=context.stage?:return null
            val worker=stage.worker(s.id)?:return null
            if(!orchestratorObservationReady()||orchestratorUser.isBlank())return null
            val ticket=ManualOrchestratorRecovery(s.id,context.generation,stage.id,s.url,orchestratorUser,pageEpoch,worker.assignment.slot)
            return ticket.takeIf{recoveryWorker(it)!=null}
        }
        internal fun recoverStarted(ticket:ManualOrchestratorRecovery,complete:Boolean=false){
            fun safe()=attached&&!rendererUnresponsive&&!quickSending&&!nativeSending&&!nativeOpen&&
                nativeDraft.text.isBlank()&&!managerOpen&&!Picker.active&&MediaPermissionFlow.current==null&&
                teamOnline&&teamFault().isBlank()&&s.phase in setOf(Phase.BUSY,Phase.READY)&&
                (!complete||s.phase==Phase.READY&&SmartLoops.visibleRun(s)?.pending!=true)
            if(!safe()||recoveryWorker(ticket)==null){
                orchestratorError(this,"Sohbeti açıp mevcut görevi kontrol et; gönderim veya onay sürerken kurtarma yapılamaz.")
                return
            }
            val v=web
            v.evaluateJavascript("typeof window.__floatingSnapshot==='function'?window.__floatingSnapshot(false,false):null"){raw->
                val worker=recoveryWorker(ticket)
                val o=runCatching{JSONObject(raw?:"null")}.getOrNull()
                if(v!==web||!safe()||worker==null||o==null||
                    o.optString("url")!=ticket.url||o.optString("orchestratorUserId")!=ticket.user||
                    !o.optBoolean("orchestratorConfigured")||!o.optBoolean("online",true)||
                    !o.optBoolean("draftClear")||o.optString("fault").isNotBlank()||
                    o.optString("phase") !in setOf("BUSY","READY")){
                    orchestratorError(this,"Sohbet veya görev değişti. Yeniden kontrol et.")
                    return@evaluateJavascript
                }
                if(complete&&(!o.optBoolean("orchestratorReady")||
                    completedReply?.let{it.url==ticket.url&&it.userMessageId==ticket.user&&
                        it.revision==o.optInt("revision")&&it.text.isNotBlank()}!=true)){
                    orchestratorError(this,"Tamamlanan güncel yanıt henüz okunmadı. Sohbeti kontrol edip tekrar dene.")
                    return@evaluateJavascript
                }
                val attempt=uncertainAttempt
                // Only release this assignment's send lock. A Loop wake or
                // another route's uncertain attempt is not covered by this action.
                if(teamSendUncertain&&(attempt==null||attempt.kind!="orchestrator"||
                    attempt.root!=orchestratorRoot(s)||attempt.tab!=s.id||
                    !(AgentProject.sameConversation(attempt.route,ticket.url)||NativeChatInput.destination(attempt.route,ticket.url))||
                    liveSendReceipt?.let{it.id==attempt.id&&it.generation==ticket.generation&&
                        it.accepts(ticket.url)&&it.text==worker.expected}!=true)){
                    orchestratorError(this,"Başka bir teyitsiz işlem var; bu görev onayı onu kaldıramaz.")
                    return@evaluateJavascript
                }
                val next=(if(complete)worker.manuallyCompleted(ticket.url,ticket.user)
                    else worker.manuallyStarted(ticket.url,ticket.user))?:return@evaluateJavascript
                if(teamSendUncertain)releaseAttempt("manual_assignment_observed")
                agentSendFailed=false
                teamSendDiagnostic="confirm: manual"
                if(complete){
                    // Explicit completion also closes this child's AI loop.
                    // Never interrupt an in-flight click or a provider approval.
                    SmartLoops.visibleRun(s)?.takeIf{it.agentKey.isNotBlank()&&
                        (it.status in setOf(LoopStatus.RUNNING,LoopStatus.PAUSED)||it.timeResumeStatus!=null)}
                        ?.let{SmartLoops.stop(s.id,"Task completed by user")}
                }
                updateOrchestratorWorker(orchestratorRoot(s),ticket.stage,next)
                diagnostic(s.id,"orchestrator",if(complete)"manual_task_completed" else "manual_assignment_observed")
                // No resend. Read the current answer afresh so
                // late, already valid receipt/Loop evidence can be consumed.
                // Command ledger, parser and provider approval guards stay intact.
                clearCompletedReply()
                root.removeCallbacks(phasePoll);root.post(phasePoll)
                Toast.makeText(this@BrowserService,if(complete)"Görev tamamlandı; ana sohbet teslimi denetleyecek." else "Görev ulaştı; yanıt yeniden denetleniyor.",Toast.LENGTH_SHORT).show()
            }
        }
        internal fun reconcileOrchestratorCompletion(url:String,userId:String,receiptId:String){
            val attempt=uncertainAttempt
            if(!releaseOrchestratorOnCompletedTurn(attempt,s.id,url,userId,true))return
            val exact=receiptId.isNotBlank()&&attempt?.id==receiptId
            if(exact)confirmAttempt(attempt!!.id) else releaseAttempt("orchestrator_completed_turn")
            agentSendFailed=false
            teamSendDiagnostic="confirm: "+if(exact)"SENT (late)" else "completed turn"
        }
        private var teamSendDiagnostic by mutableStateOf("")
        private var teamDraftClear=false
        private var teamObservedRevision=0
        private var teamReadySince=0L
        private var teamReadyUrl=""
        private var teamLastSnapshot=0L
        private var teamProgress=""
        private var teamProgressAt=0L
        internal fun captureDiagnostics(permitted:Boolean,done:(JSONObject)->Unit){
            val v=web;val epoch=pageEpoch;val url=v.url.orEmpty()
            val loop=SmartLoops.visibleRun(s)
            val native=JSONObject().put("tab",s.id).put("parent",s.agentParent).put("slot",s.agentAlias)
                .put("route",diagnosticRoute(url)).put("mode",s.mode.name).put("phase",s.phase.name)
                .put("revision",teamObservedRevision).put("readRevision",readRevision).put("pageEpoch",epoch)
                .put("online",teamOnline).put("fault",diagnosticCode(teamPageFault))
                .put("draftClear",teamDraftClear).put("nativeDraftPresent",nativeDraft.text.isNotBlank())
                .put("nativeOpen",nativeOpen).put("nativeSending",nativeSending).put("quickSending",quickSending)
                .put("orchestrator",orchestratorFor(s)!=null)
                .put("uncertain",teamSendUncertain).put("rendererUnresponsive",rendererUnresponsive)
                .put("sendStage",diagnosticCode(teamSendDiagnostic))
                .put("lastDecision",diagnosticCode(SmartLoops.agentDiagnostics[s.id].orEmpty()))
                .put("loop",JSONObject().put("status",loop?.status?.name?:"NONE").put("count",loop?.count?:0)
                    .put("pending",loop?.pending==true).put("userWait",loop?.waitingForUser()==true)
                    .put("reason",loop?.diagnosticReason().orEmpty())
                    .put("remainingMs",loop?.let{(it.deadline-SystemClock.elapsedRealtime()).coerceAtLeast(0L)}?:0L)
                    .put("waiting",loop?.agentWaiting==true))
                .put("eligibleToSend",orchestratorCanSend()).put("managerOpen",managerOpen)
                .put("routeReady",orchestratorFor(s)!=null)
            if(!permitted||!NativeChatInput.allowed(url)||!attached||rendererUnresponsive){done(native.put("domStatus","unavailable_or_outside_scope"));return}
            var finished=false
            val timeout=Runnable{if(!finished){finished=true;done(native.put("domStatus","timeout"))}}
            root.postDelayed(timeout,4000L)
            runCatching{v.evaluateJavascript("typeof window.__floatingDiagnostics==='function'?window.__floatingDiagnostics(true):null"){raw->
                if(finished)return@evaluateJavascript
                finished=true;root.removeCallbacks(timeout)
                if(v!==web||epoch!=pageEpoch||url!=v.url||!attached){done(native.put("domStatus","changed"));return@evaluateJavascript}
                val dom=runCatching{JSONObject(raw.orEmpty())}.getOrNull()
                done(if(dom!=null)native.put("domStatus","captured").put("dom",dom) else native.put("domStatus","unavailable"))
            }}.onFailure{if(!finished){finished=true;root.removeCallbacks(timeout);done(native.put("domStatus","failed"))}}
        }
        fun refreshAgentSetting(){
            // Old grants must not become valid again when re-enabled.
            agentCapabilityKey=java.util.UUID.randomUUID().toString().replace("-","")
            liveSendReceipt=null
            commandLedger.clear()
            syncPromptHook(true)
        }
        private var quickSending by mutableStateOf(false)
        private var nativeDraft by mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(""))
        private var nativeDraftUrl by mutableStateOf("")
        private var nativeNotice by mutableStateOf("")
        private var nativeEnabled by mutableStateOf(true)
        private var nativeSending by mutableStateOf(false)
        private var nativeOpen by mutableStateOf(false)
        fun matchesReply(reply:CompletedReply):Boolean =
            attached&&s.mode==Mode.MINI&&s.phase==Phase.READY&&completedReply==reply&&web.url==reply.url&&chatHost(Uri.parse(reply.url).host)
        private var completedLoopIdentity=""
        private var completedReplyFreshGrant=false
        private var completedReplyWakeProof=false
        private var verifiedRelayLoopText:String?=null
        internal fun refreshExtendedLoop(){
            if(!attached)return
            // Expiry may have occurred while the final reply was being read.
            // Re-read it with the restored run key and existing proof ledger.
            clearCompletedReply()
            syncPromptHook(true)
            root.removeCallbacks(phasePoll);root.post(phasePoll)
        }
        private fun clearCompletedReply(){
            replyReadTicket++;agentReplyReading=false;agentScanSettling=false
            completedLoopIdentity="";completedReplyFreshGrant=false;completedReplyWakeProof=false;verifiedRelayLoopText=null;completedReply=null;readRevision=-1;readUrl=""
            if(replyPopupId==s.id)closeReplyPopup()
        }
        private fun tickLoop(revision:Int,url:String){
            // The user may extend time while this native panel is still open.
            // Wait without consuming a send attempt; never bypass a real approval.
            val activeRun=SmartLoops.visibleRun(s)
            if(managerOpen&&s.phase==Phase.READY&&activeRun?.agentKey?.isNotBlank()==true&&
                SystemClock.elapsedRealtime()<activeRun.deadline)return
            val reply=completedReply?.takeIf{it.revision==revision&&it.url==url}
            val internalReply=if(SmartLoops.visibleRun(s)?.agentKey?.isNotBlank()==true)reply?.copy(text=verifiedRelayLoopText.orEmpty(),userMessageId=completedLoopIdentity) else reply
            SmartLoops.tick(s.id,url,s.phase,internalReply,completedReplyFreshGrant||completedReplyWakeProof){message,guard,done->
                if(reply==null){done("No confirmed reply");return@tick}
                sendQuickReply(reply,message,done,guard)
            }
        }
        private var previewTicket=""
        private var previewUntil=0L
        fun previewAttachment(reply:CompletedReply,index:Int){
            if(!matchesReply(reply)||index !in reply.attachments.indices)return
            val ticket=java.util.UUID.randomUUID().toString()
            previewTicket=ticket;previewUntil=SystemClock.elapsedRealtime()+15000L
            web.evaluateJavascript("window.__floatingPreviewAttachment && window.__floatingPreviewAttachment("+JSONObject.quote(reply.url)+","+reply.revision+","+index+","+JSONObject.quote(ticket)+")"){raw->
                if(raw=="true")Toast.makeText(this@BrowserService,tr("Medya hazırlanıyor…","Preparing media…"),Toast.LENGTH_SHORT).show()
                else {if(previewTicket==ticket)previewTicket="";Toast.makeText(this@BrowserService,tr("Ek açılamadı. Sohbetten açmayı dene.","Could not open attachment. Try from the chat."),Toast.LENGTH_SHORT).show()}
            }
        }
        private fun readCompletedReply(revision:Int,url:String){
            if(revision<=0||readRevision==revision&&readUrl==url)return
            readRevision=revision;readUrl=url
            val v=web;val epoch=pageEpoch
            val grantKey=agentCommandKey()
            val ticket=++replyReadTicket
            agentReplyReading=SmartLoops.agentEnabled&&grantKey.isNotBlank()
            val timeout=Runnable{
                if(ticket==replyReadTicket&&attached&&v===web&&pageEpoch==epoch&&v.url==url&&readRevision==revision){
                    replyReadTicket++;readRevision=-1;agentReplyReading=false
                    SmartLoops.agentDiagnostics[s.id]="reply read timed out; read-only retry"
                }
            }
            root.postDelayed(timeout,12000L)
            val expected=orchestratorFor(s)?.stage?.worker(s.id)?.expected.orEmpty()
            v.evaluateJavascript("typeof window.__floatingReadReply==='function'?window.__floatingReadReply("+JSONObject.quote(grantKey)+","+JSONObject.quote(expected)+"):null"){raw->
                root.removeCallbacks(timeout)
                if(ticket!=replyReadTicket)return@evaluateJavascript
                agentReplyReading=false
                if(!attached||v!==web||pageEpoch!=epoch||v.url!=url||s.phase!=Phase.READY)return@evaluateJavascript
                val o=runCatching{JSONObject(raw?:"null")}.getOrNull()
                val reply=runCatching{
                    if(o==null||o.optString("url")!=url||o.optInt("revision")!=revision)null
                    else{
                        val a=o.optJSONArray("attachments")
                        CompletedReply(url,revision,o.getString("text").take(32000),o.optBoolean("truncated"),
                            (0 until minOf(a?.length()?:0,12)).map{a!!.optString(it).take(160)},o.optString("userMessageId").take(128))
                    }
                }.getOrNull()
                if(reply==null||reply.text.isBlank()||o==null){
                    if(SmartLoops.agentEnabled)SmartLoops.agentDiagnostics[s.id]="reply-not-readable"
                    if(SmartLoops.agentEnabled||SmartLoops.watchesReply(s.id)||orchestratorFor(s)!=null)readRevision=-1
                    return@evaluateJavascript
                }
                completedReply=reply
                completedLoopIdentity=o.optString("replyIdentity").ifBlank{reply.userMessageId}.take(300)
                completedReplyFreshGrant=o.optBoolean("agentGrant")&&o.optBoolean("agentFreshUserGrant")
                val fresh=completedReplyFreshGrant
                if(!quickSending){
                    val orchFresh=o.optBoolean("orchestratorFresh")
                    val orchExact=o.optBoolean("orchestratorExpected")
                    val attempt=uncertainAttempt
                    val receiptId=o.optString("nativeReceiptId")
                    val exact=receiptId.isNotBlank()&&attempt?.id==receiptId
                    if(releaseOrchestratorOnCompletedTurn(attempt,s.id,url,reply.userMessageId,orchFresh||orchExact||exact)){
                        if(exact)confirmAttempt(attempt!!.id) else releaseAttempt("orchestrator_fresh_turn")
                        agentSendFailed=false
                        teamSendDiagnostic="confirm: "+if(exact)"SENT (late)" else "completed turn"
                    }else if(releaseUncertainOnFreshTurn(attempt,url,reply.userMessageId,fresh||orchFresh))releaseAttempt("fresh_user_turn")
                }
                // Smart Loop is independent. Only the existing loop envelope is canonicalized.
                val now=SystemClock.elapsedRealtime()
                val originalRun=SmartLoops.visibleRun(s)?.takeIf{it.agentKey==grantKey&&!it.obsolete(now)&&it.status in setOf(LoopStatus.RUNNING,LoopStatus.PAUSED)}
                val wakeStep=o.optInt("wakeStep",-1)
                val run=originalRun?.let{original->
                    rebaseWakeDocument(original,liveSendReceipt,o.optString("nativeReceiptId"),epoch,now,reply,wakeStep).also{
                        if(it!=original)SmartLoops.runs[s.id]=it
                    }
                }
                val wakeProof=loopTeamWakeProof(run,now,grantKey,reply,wakeStep)
                completedReplyWakeProof=wakeProof
                if(wakeProof)agentSendFailed=false
                val batch=if(!reply.truncated&&o.optBoolean("relaySafe"))RelayProtocol.parse(reply.text,false)?.takeIf{it.commands.isEmpty()} else null
                verifiedRelayLoopText=RelayProtocol.canonical(batch,grantKey,run?.count)
                if(SmartLoops.agentEnabled&&grantKey==agentCommandKey()){
                    val command=AgentLoopProtocol.parseStart(verifiedRelayLoopText.orEmpty(),grantKey)
                    val turnKey=url+"|"+completedLoopIdentity
                    val diagnostic=when{
                        run!=null&&run.blocksNewStart(SystemClock.elapsedRealtime())->{commandLedger.accept(turnKey);"loop:continuation"}
                        reply.truncated->"truncated"
                        completedLoopIdentity.isBlank()->"reply-identity-missing"
                        command==null->if(batch==null&&RelayProtocol.hasEnvelope(reply.text))"relay:invalid-envelope" else "no-start-command"
                        !commandLedger.canTry(turnKey,revision)->"already-consumed"
                        teamFault().isBlank()&&SmartLoops.startFromReply(s,reply.copy(text=verifiedRelayLoopText.orEmpty(),userMessageId=completedLoopIdentity),grantKey)->{
                            commandLedger.accept(turnKey)
                            Toast.makeText(this@BrowserService,tr("Smart Loop başladı · "+command.seconds+" sn","Smart Loop started · "+command.seconds+" s"),Toast.LENGTH_SHORT).show()
                            "started"
                        }
                        else->"blocked:chat-or-run"
                    }
                    SmartLoops.agentDiagnostics[s.id]=commandDecisionLabel(diagnostic)
                    this@BrowserService.diagnostic(s.id,"decision",diagnostic)
                    if(diagnostic=="relay:invalid-envelope")Toast.makeText(this@BrowserService,"Döngü istek bölümü geçersiz.",Toast.LENGTH_LONG).show()
                }
                if(SmartLoops.watchesReply(s.id))tickLoop(revision,url)
                readOrchestratorReply(this@BrowserWindow,reply,o)
                if(!SmartLoops.watchesReply(s.id)&&s.mode==Mode.MINI&&ReplySettings.value.mode==ReplyMode.POPUP&&groupRoot(s)==s.id&&orchestratorFor(s)==null)showReplyPopup(s.id,reply,true)
            }
        }
        internal fun sendQuickReply(reply:CompletedReply,message:String,done:(String)->Unit,loopGuard:(()->Boolean)?=null,onAttemptState:((OutboxState)->Unit)?=null){
            val eligible=if(loopGuard==null)matchesReply(reply) else attached&&s.phase==Phase.READY&&completedReply==reply&&web.url==reply.url&&loopGuard()
            if(!eligible||quickSending||message.isBlank()||message.length>4000){done(tr("Sohbet değişti veya başka gönderim sürüyor.","Chat changed or another message is being sent."));return}
            // Popup send is a real user action; a loop wake is not.
            val prepared=if(loopGuard==null)runCatching{PromptHooks.plan(reply.url,agentSuffix()).apply(message)}.getOrElse{
                done(tr("Hook ile mesaj geçersiz.","Message with hook is invalid."));return
            } else message
            if(prepared.length>4000){done(tr("Hook ile mesaj çok uzun; normal yazma alanını kullan.","Message with hook too long; use the normal composer."));return}
            val wakeStep=if(loopGuard!=null)SmartLoops.visibleRun(s)?.takeIf{it.pending&&it.agentKey.isNotBlank()}?.count?.plus(1)?:0 else 0
            // Native overlays can change after the loop's due decision.
            // Recheck at prepare and every pre-click attempt, not after a click.
            val guarded=loopGuard?.let{runGuard->{runGuard()&&attached&&!rendererUnresponsive&&
                s.phase==Phase.READY&&!nativeOpen&&!nativeSending&&nativeDraft.text.isBlank()&&
                !managerOpen&&!Picker.active&&MediaPermissionFlow.current==null&&
                teamOnline&&teamFault().isBlank()}}
            sendPreparedMessage(reply.url,prepared,reply.revision,guarded,onAttemptState=onAttemptState,loopWakeStep=wakeStep,done=done)
        }
        private fun sendPreparedMessage(url:String,message:String,revision:Int?,guard:(()->Boolean)?,evidence:((Boolean)->Unit)?=null,outboxId:String?=null,onAttemptState:((OutboxState)->Unit)?=null,loopWakeStep:Int=0,done:(String)->Unit){
            val v=web;val epoch=pageEpoch
            val agentSend=SmartLoops.active(s.id)||outboxId!=null
            val attempt=outboxId?:if(agentSend)java.util.UUID.randomUUID().toString() else null
            if(attempt!=null)agentOutbox.begin(OutboxAttempt(attempt,orchestratorRoot(s),s.id,url,
                if(outboxId!=null)"orchestrator" else "loop",if(outboxId!=null)orchestratorUser else completedReply?.userMessageId.orEmpty(),System.currentTimeMillis()))
            if(agentSend)agentSendFailed=false
            teamSendDiagnostic="prepare: starting"
            diagnostic(s.id,"send_stage","prepare")
            quickSending=true
            val started=SystemClock.elapsedRealtime()
            var clicked=false
            var confirmationStarted=0L
            var finished=false
            var watchdog:Runnable?=null
            val token=if(revision==null)outboxId?:java.util.UUID.randomUUID().toString() else ""
            val arg=if(revision==null)JSONObject.quote(token) else ""
            val tracked=outboxId!=null||loopWakeStep>0
            val receiptId=if(tracked){if(outboxId!=null)token else java.util.UUID.randomUUID().toString()}else ""
            liveSendReceipt=if(tracked)LiveSendReceipt(receiptId,url,message,agentCommandKey(),loopWakeStep,
                orchestratorFor(s)?.generation.orEmpty(),documentEpoch=epoch) else null
            fun receiptRoute()=tracked&&liveSendReceipt?.let{it.id==receiptId&&it.accepts(v.url.orEmpty())}==true
            fun current()=attached&&v===web&&((pageEpoch==epoch&&
                (v.url==url||(revision==null&&clicked&&NativeChatInput.destination(url,v.url.orEmpty()))))||
                (clicked&&receiptRoute()))
            fun finish(error:String){
                if(finished)return
                finished=true
                watchdog?.let{root.removeCallbacks(it)};watchdog=null
                if(v===web&&(pageEpoch==epoch||receiptRoute())){
                    quickSending=false
                    if(revision==null&&error.isNotEmpty()&&attached&&NativeChatInput.destination(url,v.url.orEmpty())){
                        // Release only this failed manual attempt; never click or erase web text.
                        runCatching{v.evaluateJavascript("window.__floatingNativeRelease && window.__floatingNativeRelease("+arg+")",null)}
                    }
                }
                if(error.isEmpty()){
                    if(current()){
                        s.phase=Phase.BUSY;completedReply=null
                        if(replyPopupId==s.id)closeReplyPopup()
                        root.removeCallbacks(phasePoll);root.post(phasePoll)
                    }
                }
                if(agentSend&&v===web&&(pageEpoch==epoch||receiptRoute()))agentSendFailed=error.isNotEmpty()
                if(!clicked&&liveSendReceipt?.id==receiptId)liveSendReceipt=null
                diagnostic(s.id,"send_finish",if(error.isEmpty())"confirmed" else if(clicked)"uncertain" else "not_confirmed")
                val outcome=if(error.isEmpty())OutboxState.CONFIRMED else if(clicked)OutboxState.UNCERTAIN else OutboxState.DROPPED
                if(attempt!=null)agentOutbox.transition(attempt,outcome)
                onAttemptState?.invoke(outcome)
                evidence?.invoke(error.isNotEmpty()&&clicked)
                done(error)
            }
            fun status(raw:String?)=runCatching{org.json.JSONTokener(raw?:"null").nextValue() as? String}.getOrNull().orEmpty()
            fun evaluate(code:String,recoverRead:((String)->Unit)?=null,callback:(String)->Unit){
                if(finished)return
                fun failed(reason:String){
                    if(finished)return
                    diagnostic(s.id,"send_read_failure",reason)
                    if(recoverRead!=null)recoverRead(reason)
                    else finish(tr("Gönderim doğrulanamadı. Sohbeti kontrol et.","Send not confirmed. Check the chat."))
                }
                if(!current()){failed("ROUTE_CHANGED");return}
                runCatching{v.evaluateJavascript(code){raw->
                    if(!finished){if(current())callback(status(raw))else failed("CALLBACK_ROUTE_CHANGED")}
                }}.onFailure{failed("JS_READ_FAILED")}
            }
            fun canWaitForReceipt()=tracked&&clicked&&trackedConfirmationWait(confirmationStarted,SystemClock.elapsedRealtime(),attached,v===web)
            val confirm=object:Runnable{
                private fun retryRead(reason:String){
                    if(finished)return
                    diagnostic(s.id,"send_confirm",reason)
                    if(canWaitForReceipt()){
                        teamSendDiagnostic="confirm: WAIT"
                        root.postDelayed(this,800)
                    }else{
                        diagnostic(s.id,"send_confirm","CONFIRM_WINDOW_ENDED")
                        finish(tr("Gönderim doğrulanamadı. Tekrar göndermeden önce sohbeti kontrol et.","Send not confirmed. Check the chat before retrying."))
                    }
                }
                override fun run(){
                    if(finished)return
                    if(tracked&&!current()){retryRead("ROUTE_WAIT");return}
                    val statusCode=if(tracked)
                        "(()=>{const r=typeof window.__floatingReceiptStatus==='function'?window.__floatingReceiptStatus("+JSONObject.quote(receiptId)+"):'WAIT';return r==='SENT'||r==='PROGRESS'?r:(typeof window.__floatingQuickStatus==='function'?window.__floatingQuickStatus("+arg+"):'WAIT');})()"
                    else "window.__floatingQuickStatus("+arg+")"
                    evaluate(statusCode,if(tracked)({reason:String->retryRead(reason)}) else null){rawState->
                        val state=if(tracked&&rawState in setOf("STALE","")&&receiptRoute())"WAIT" else rawState
                        teamSendDiagnostic="confirm: "+state.take(40)
                        diagnostic(s.id,"send_confirm",state)
                        when {
                            state=="SENT"||state=="PROGRESS"->finish("")
                            // For tracked sends even a transient STALE/empty/
                            // UNCERTAIN result cannot shorten the native window.
                            // There is no call to prepare or commit here.
                            tracked->retryRead("RECEIPT_WAIT")
                            state=="WAIT"&&SystemClock.elapsedRealtime()-started<(if(revision==null)15000L else 9000L)->root.postDelayed(this,300)
                            else->finish(tr("Gönderim doğrulanamadı. Tekrar göndermeden önce sohbeti kontrol et.","Send not confirmed. Check the chat before retrying."))
                        }
                    }
                }
            }
            val commit=object:Runnable{
                override fun run(){
                    if(finished)return
                    if(guard!=null&&!guard()){finish(tr("Gönderim durduruldu; web taslağını kontrol et.","Send stopped; check the web draft."));return}
                    if(v.url!=url||pageEpoch!=epoch){finish(tr("Sohbet değişti.","Chat changed."));return}
                    // The JS commit checks the exact URL immediately before clicking.
                    clicked=true
                    if(confirmationStarted==0L)confirmationStarted=SystemClock.elapsedRealtime()
                    if(attempt!=null)agentOutbox.transition(attempt,OutboxState.SENT)
                    onAttemptState?.invoke(OutboxState.SENT)
                    teamSendDiagnostic="commit: sending"
                    evaluate("window.__floatingQuickCommit("+arg+")",if(tracked)({reason:String->
                        // The commit may already have clicked before its
                        // callback crossed a document transition. Never click
                        // again on an ambiguous callback.
                        if(canWaitForReceipt()){
                            diagnostic(s.id,"send_confirm","COMMIT_CALLBACK_WAIT")
                            root.postDelayed(confirm,800)
                        }else{
                            diagnostic(s.id,"send_confirm",reason)
                            finish(tr("Gönderim doğrulanamadı. Sohbeti kontrol et.","Send not confirmed. Check the chat."))
                        }
                    })else null){state->
                        teamSendDiagnostic="commit: "+state.take(40)
                        diagnostic(s.id,"send_commit",state)
                        if(state in setOf("WAIT_BUTTON","WAIT_INSERT","STALE")){clicked=false;confirmationStarted=0L}
                        when {
                            state=="WAIT"||tracked&&state in setOf("STALE","")&&pageEpoch!=epoch&&receiptRoute()->{
                                clicked=true
                                if(confirmationStarted==0L)confirmationStarted=SystemClock.elapsedRealtime()
                                root.postDelayed(confirm,800)
                            }
                            state in setOf("WAIT_BUTTON","WAIT_INSERT")&&SystemClock.elapsedRealtime()-started<(if(tracked)15000L else if(revision==null)6500L else 2500L)->root.postDelayed(this,150)
                            state=="WAIT_INSERT"->finish(tr("Web alanındaki metin doğrulanamadı. Taslağı kontrol et; otomatik tekrar yapılmadı.","Web composer text could not be verified. Check the draft; no automatic retry."))
                            else->finish(tr("Gönder düğmesi hazır değil. Taslak sohbet içinde kalmış olabilir.","Send button is not ready. The draft may remain in the chat."))
                        }
                    }
                }
            }
            val prepare=if(outboxId!=null)
                "typeof window.__floatingOrchestratorPrepare==='function'?window.__floatingOrchestratorPrepare("+JSONObject.quote(url)+","+JSONObject.quote(message)+","+arg+"):'STALE'"
            else if(revision==null)
                "typeof window.__floatingNativePrepare==='function'?window.__floatingNativePrepare("+JSONObject.quote(url)+","+JSONObject.quote(message)+","+arg+"):'STALE'"
            else "typeof window.__floatingQuickPrepare==='function'?window.__floatingQuickPrepare("+JSONObject.quote(url)+","+revision+","+JSONObject.quote(message)+","+loopWakeStep+","+JSONObject.quote(if(loopWakeStep>0)agentCommandKey() else "")+","+JSONObject.quote(receiptId)+"):'STALE'"
            // Bounded even if the renderer stops returning evaluateJavascript callbacks.
            val expiry=Runnable{if(!finished){
                diagnostic(s.id,"send_confirm","WATCHDOG_EXPIRED")
                finish(tr("Gönderim doğrulanamadı. Tekrar göndermeden önce sohbeti kontrol et.","Send not confirmed. Check the chat before retrying."))
            }}
            watchdog=expiry;root.postDelayed(expiry,if(tracked)115000L else if(revision==null)18000L else 12000L)
            if(guard!=null&&!guard()){finish(tr("Gönderim durduruldu; web taslağını kontrol et.","Send stopped; check the web draft."));return}
            evaluate(prepare){state->
                teamSendDiagnostic="prepare: "+state.take(40)
                        diagnostic(s.id,"send_prepare",state)
                when(state){
                    "PREPARED"->root.postDelayed(commit,160)
                    "DRAFT_EXISTS"->finish(tr("Web mesaj alanında taslak veya ek var. Önce onu kontrol et.","The web composer has a draft or attachment. Check it first."))
                    "PENDING"->finish(tr("Önceki gönderim henüz sonuçlanmadı. Sohbeti kontrol et.","The previous send is still pending. Check the chat."))
                    "NO_COMPOSER"->finish(tr("ChatGPT mesaj alanı bulunamadı.","ChatGPT composer not found."))
                    "STALE"->finish(tr("Sohbet henüz hazır değil veya değişti. Yanıt bitince dene.","Chat is not ready or has changed. Try when the reply finishes."))
                    "INSERT_FAILED"->finish(tr("Web alanına metin aktarılamadı. Taslağı kontrol et.","Could not insert text into the web composer. Check the draft."))
                    else->finish(tr("Mesaj hazırlanamadı. Sohbeti açarak kontrol et.","Could not prepare message. Open the chat to check."))
                }
            }
        }
        private fun sendNative(){
            val url=web.url.orEmpty()
            val raw=nativeDraft.text.trim()
            if(raw.isEmpty())return
            val message=runCatching{PromptHooks.plan(url,agentSuffix()).apply(raw)}.getOrElse{
                nativeNotice=tr("Hook ile mesaj çok uzun veya geçersiz.","Message with hook is too long or invalid.");return
            }
            if(message.length>NativeChatInput.MAX_TEXT){nativeNotice=tr("Hook ile mesaj çok uzun.","Message with hook is too long.");return}
            if(!attached||rendererUnresponsive||nativeSending||quickSending||SmartLoops.blocksManual(s.id)||
                !NativeChatInput.allowed(url)||nativeDraftUrl!=url||message.isBlank()||message.length>NativeChatInput.MAX_TEXT)return
            val waitingAgent=SmartLoops.visibleRun(s)?.takeIf{it.waitingForUser()}?.token
            nativeSending=true;nativeNotice=""
            (overlayContext.getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(root.windowToken,0)
            sendPreparedMessage(url,message,null,{attached&&nativeSending&&!SmartLoops.blocksManual(s.id)}){error->
                nativeSending=false
                if(error.isEmpty()){
                    if(waitingAgent!=null)SmartLoops.userAnswered(s.id,url,waitingAgent)
                    nativeDraft=androidx.compose.ui.text.input.TextFieldValue("");nativeDraftUrl="";nativeNotice="";closeNativeComposer()
                }else {nativeNotice=error;if(!nativeOpen&&attached)Toast.makeText(this@BrowserService,error,Toast.LENGTH_LONG).show()}
            }
        }
        private var lastPromptConfig=""
        fun syncPromptHook(force:Boolean=false){
            val v=web
            val url=v.url.orEmpty()
            val scope=PromptHooks.scope(url)?:return
            if(!attached||rendererUnresponsive)return
            val userPlan=runCatching{PromptHooks.plan(url)}.getOrElse{return}
            val plan=runCatching{PromptHooks.plan(url,agentSuffix())}.getOrElse{return}
            val config=JSONObject().put("scope",scope).put("prefix",plan.prefix).put("suffix",plan.suffix)
                .put("policy",userPlan.prefix+"\u0000"+userPlan.suffix).put("agentKey",agentCommandKey())
                .put("loopInstruction",if(SmartLoops.agentEnabled)AgentLoopProtocol.instruction() else "")
                .put("orchestratorKey",orchestratorFor(s)?.generation.orEmpty())
                .put("orchestratorExpected",orchestratorFor(s)?.stage?.worker(s.id)?.expected.orEmpty())
                .put("orchestratorAssignment",orchestratorFor(s)?.stage?.worker(s.id)?.let{OrchestratorProtocol.assignmentMessage(it.assignment)}.orEmpty())
                .put("nativeReceipt",receiptConfig(url)?:JSONObject.NULL).toString()
            if(!force&&config==lastPromptConfig)return
            lastPromptConfig=config
            val epoch=pageEpoch
            v.evaluateJavascript("typeof window.__floatingSetPromptHook==='function' && window.__floatingSetPromptHook("+config+")"){raw->
                if(v===web&&epoch==pageEpoch&&lastPromptConfig==config&&raw!="true")lastPromptConfig=""
            }
        }
        private fun promptVariables(readClipboard:Boolean):Map<String,String>{
            val selection=nativeDraft.selection
            val from=minOf(selection.start,selection.end).coerceIn(0,nativeDraft.text.length)
            val to=maxOf(selection.start,selection.end).coerceIn(from,nativeDraft.text.length)
            val clipboard=if(readClipboard)runCatching{
                val cm=overlayContext.getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.primaryClip?.takeIf{it.itemCount>0}?.getItemAt(0)?.text?.toString()?.take(5000).orEmpty()
            }.getOrDefault("") else ""
            return mapOf("input" to nativeDraft.text,"selected_text" to nativeDraft.text.substring(from,to),
                "clipboard" to clipboard,"app" to Uri.parse(s.url).host.orEmpty(),"date" to java.time.LocalDate.now().toString())
        }
        private fun openPromptHooks(){
            if(!NativeChatInput.allowed(s.url)||nativeSending)return
            closeNativeComposer();showManager(true,5)
        }
        private fun applyPromptNode(template:PromptNode,action:PromptAction,expectedUrl:String){
            if(!attached||web.url!=expectedUrl||s.url!=expectedUrl||nativeSending||
                (nativeDraft.text.isNotEmpty()&&nativeDraftUrl!=expectedUrl))return
            val vars=promptVariables(template.body.contains("{clipboard}"))
            val text=runCatching{if(action==PromptAction.PREFIX)PromptHookEngine.wrap(template.body,nativeDraft.text,vars) else PromptHookEngine.render(template.body,vars)}.getOrElse{
                Toast.makeText(this@BrowserService,tr("Şablon çok uzun veya geçersiz.","Template is too long or invalid."),Toast.LENGTH_SHORT).show();return
            }
            val old=nativeDraft.text
            val selection=nativeDraft.selection
            val from=minOf(selection.start,selection.end).coerceIn(0,old.length)
            val to=maxOf(selection.start,selection.end).coerceIn(from,old.length)
            val (next,cursor)=when(action){
                PromptAction.INSERT->Pair(old.replaceRange(from,to,text),from+text.length)
                PromptAction.PREFIX->Pair(text,text.length)
                PromptAction.REPLACE->if(from!=to)Pair(old.replaceRange(from,to,text),from+text.length)else Pair(text,text.length)
            }
            if(next.length>NativeChatInput.MAX_TEXT){Toast.makeText(this@BrowserService,tr("Şablon çok uzun.","Template is too long."),Toast.LENGTH_SHORT).show();return}
            nativeDraft=androidx.compose.ui.text.input.TextFieldValue(next,androidx.compose.ui.text.TextRange(cursor.coerceIn(0,next.length)))
            nativeDraftUrl=if(next.isEmpty())"" else expectedUrl
            nativeNotice="";showManager(false);openNativeComposer()
        }
        private fun openNativeComposer(){
            if(s.mode==Mode.MINI||managerOpen||!nativeEnabled||!NativeChatInput.allowed(s.url))return
            menuOpen=false;closeContextMenus();web.clearFocus();nativeOpen=true;layout()
        }
        private fun closeNativeComposer(){
            if(!nativeOpen)return
            nativeOpen=false;layout()
            if(focused)(overlayContext.getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
                .hideSoftInputFromWindow(root.windowToken,0)
        }
        @Composable private fun NativeComposer(){
            val mismatch=nativeDraft.text.isNotBlank()&&nativeDraftUrl!=s.url
            val loop=SmartLoops.blocksManual(s.id)
            val blocked=s.phase in setOf(Phase.BUSY,Phase.ACTION,Phase.ERROR)||quickSending||loop||rendererUnresponsive
            val requester=remember{FocusRequester()}
            val keyboardController=LocalSoftwareKeyboardController.current
            Column(Modifier.fillMaxWidth().padding(horizontal=4.dp,vertical=2.dp)){
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(4.dp)){
                    Box(Modifier.size(40.dp,44.dp).clickable(onClickLabel=tr("Yazmayı kapat","Close composer")){closeNativeComposer()},contentAlignment=Alignment.Center){Text("‹",color=Accent,fontSize=26.sp)}
                    BasicTextField(value=nativeDraft,onValueChange={value->
                        if(!nativeSending&&!mismatch&&value.text.length<=NativeChatInput.MAX_TEXT){
                            nativeDraft=value
                            if(value.text.isEmpty())nativeDraftUrl="" else if(nativeDraftUrl.isEmpty())nativeDraftUrl=s.url
                            nativeNotice=""
                        }
                    },enabled=!nativeSending&&!mismatch,modifier=Modifier.weight(1f).heightIn(min=40.dp,max=80.dp).focusRequester(requester).background(Ink,RoundedCornerShape(10.dp)).padding(horizontal=9.dp,vertical=9.dp),
                        textStyle=MaterialTheme.typography.bodyMedium.copy(color=Color.White),cursorBrush=SolidColor(Accent),maxLines=3,
                        decorationBox={inner->
                            Box(Modifier.fillMaxWidth()){
                                if(nativeDraft.text.isEmpty())Text(tr("Mesaj yaz…","Write a message…"),color=Muted,fontSize=13.sp)
                                inner()
                            }
                        })
                    Box(Modifier.size(36.dp,44.dp).clickable(enabled=!nativeSending,onClickLabel=tr("Prompt araçları","Prompt tools")){openPromptHooks()},contentAlignment=Alignment.Center){Text("✦",color=if(PromptHooks.displayName(s.url)!=null)Accent else Muted,fontSize=20.sp)}
                    Button(onClick={sendNative()},enabled=!blocked&&!mismatch&&!nativeSending&&nativeDraft.text.isNotBlank(),contentPadding=PaddingValues(0.dp),modifier=Modifier.size(44.dp)){
                        Text(if(nativeSending)"…" else "↑",fontSize=20.sp,modifier=Modifier.semantics{contentDescription=tr("Mesaj gönder","Send message")})
                    }
                }
                if(!mismatch)PromptHooks.displayName(s.url)?.let{hookName->
                    Row(Modifier.fillMaxWidth().padding(horizontal=5.dp),verticalAlignment=Alignment.CenterVertically){
                        Text("✦ "+hookName,modifier=Modifier.weight(1f).clickable{openPromptHooks()},color=Accent,fontSize=11.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                        if(PromptHooks.active(s.url)!=null)TextButton(onClick={PromptHooks.activate(this@BrowserService,s.url,null)},enabled=!nativeSending,contentPadding=PaddingValues(3.dp)){Text(tr("Yerel kapat","Local off"),fontSize=11.sp)}
                    }
                }
                if(mismatch){
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Text(tr("Taslak başka sohbete ait.","Draft belongs to another chat."),color=Muted,fontSize=11.sp,modifier=Modifier.weight(1f))
                        TextButton(onClick={nativeDraft=androidx.compose.ui.text.input.TextFieldValue("");nativeDraftUrl="";nativeNotice=""},enabled=!nativeSending,contentPadding=PaddingValues(4.dp)){Text(tr("Sil","Discard"),fontSize=11.sp)}
                    }
                }else{
                    val hint=when{
                        nativeNotice.isNotEmpty()->nativeNotice
                        nativeSending->tr("Gönderiliyor…","Sending…")
                        loop->tr("Smart Loop'u duraklat.","Pause Smart Loop.")
                        s.phase==Phase.BUSY->tr("Yanıt bekleniyor","Waiting for reply")
                        else->""
                    }
                    if(hint.isNotBlank())Text(hint,color=Muted,fontSize=11.sp,maxLines=2,overflow=TextOverflow.Ellipsis,modifier=Modifier.padding(horizontal=6.dp))
                }
            }
            LaunchedEffect(Unit){
                if(!mismatch&&!nativeSending){
                    requester.requestFocus();keyboardController?.show()
                }
            }
        }
        private var web=WebView(android.view.ContextThemeWrapper(overlayContext,R.style.WebContentTheme))
        private val pageViewport=ZoomViewport(overlayContext)
        private var rendererUnresponsive by mutableStateOf(false)
        // Replace only this window's WebView, never kill a potentially shared renderer.
        private fun replaceWebView(dead:Boolean=false,load:Boolean=true){
            if(!attached)return
            val old=web
            val url=if(dead)s.url else recoveryPageUrl(old.url,s.url)
            closeContextMenus();cancelFilePicker();releaseUploadFiles();cancelMediaRequest()
            mediaApproved.clear();clearCaptureTypes(s.id);clearCompletedReply();SmartLoops.interrupt(s.id)
            resetDockRead();pageEpoch++;lastPromptConfig="";resetHistoryClock();contextPasteId="";pollPending=false;quickSending=false;archiveSaving=false
            downloads.cancelAll();downloadAllowedUntil=0L;lastGesture=0L;previewTicket=""
            popupSource=null;popupParentId=null;popupRouting=false
            rendererUnresponsive=false;faviconSource=null
            resetSiteIcon(url)
            s.url=url;s.phase=if(load)Phase.UNKNOWN else Phase.ERROR
            s.progress=0;s.error=if(load)"" else tr("WebView kapandı; Yenile ile geri aç.","WebView closed; reload to reopen.")
            pageViewport.removeView(old)
            old.destroy()
            val replacement=WebView(android.view.ContextThemeWrapper(overlayContext,R.style.WebContentTheme))
            web=replacement
            configureWeb(replacement)
            pageViewport.addView(replacement,FrameLayout.LayoutParams(-1,-1))
            pageViewport.setPageZoom(s.zoom)
            pageViewport.requestLayout();pageViewport.invalidate()
            MonitorFixture.attach(web,{change(Mode.MINI)},{val xy=IntArray(2);bubble.getLocationOnScreen(xy);Rect(xy[0],xy[1],xy[0]+bubble.width,xy[1]+bubble.height)})
            BrowserState.store(this@BrowserService)
            if(load)replacement.loadUrl(normalizeUrl(url))
        }
        private var archiveSaving by mutableStateOf(false)
        private fun setPageZoom(percent:Int){
            AppearanceSettings.save(this@BrowserService,AppearanceSettings.value.copy(zoom=percent))
        }
        private fun saveCurrentPage(){
            val url=web.url?:return
            if(!LibraryPolicy.recordable(url)||archiveSaving)return
            if(!PageLibrary.canSave(this@BrowserService)){
                Toast.makeText(this@BrowserService,tr("Kayıt alanı dolu. Önce eski bir kaydı sil.","Archive storage is full. Delete an old archive first."),Toast.LENGTH_LONG).show();return
            }
            val id=java.util.UUID.randomUUID().toString()
            val file=PageLibrary.archiveFile(this@BrowserService,id)?:return
            val title=s.title
            val source=web
            archiveSaving=true
            runCatching{
                source.saveWebArchive(file.absolutePath,false){result->
                    if(source!==web||!attached){file.delete();return@saveWebArchive}
                    archiveSaving=false
                    val ok=result!=null&&file.isFile&&PageLibrary.addArchive(this@BrowserService,id,url,title)
                    if(!ok)file.delete()
                    Toast.makeText(this@BrowserService,if(ok)tr("Sayfa çevrimdışı kaydedildi.","Page saved offline.") else tr("Sayfa kaydedilemedi veya kayıt sınırı aşıldı.","Could not save page or archive limit exceeded."),Toast.LENGTH_LONG).show()
                }
            }.onFailure{
                archiveSaving=false;file.delete()
                Toast.makeText(this@BrowserService,tr("Sayfa kaydedilemedi.","Could not save page."),Toast.LENGTH_LONG).show()
            }
        }
        private var selectionMode:OverlaySelectionMode?=null
        private var linkMenu:View?=null
        private var popupSource:String?=null
        private var popupParentId:String?=null
        private var popupRouting=false
        private fun beginSelectionMode(anchor:View,callback:ActionMode.Callback,type:Int):ActionMode? {
            if(s.mode==Mode.MINI||!attached)return null
            closeContextMenus()
            val mode=OverlaySelectionMode(root,anchor,callback,type,bottomBar){finished->
                if(selectionMode===finished)selectionMode=null
            }
            selectionMode=mode
            if(!mode.start()){if(selectionMode===mode)selectionMode=null;return null}
            return mode
        }
        private fun closeContextMenus(){
            selectionMode?.finish();selectionMode=null
            linkMenu?.let{root.removeView(it)};linkMenu=null
        }
        private fun copyLink(url:String){
            val clipboard=getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText(tr("Bağlantı","Link"),url))
            Toast.makeText(this@BrowserService,tr("Bağlantı kopyalandı","Link copied"),Toast.LENGTH_SHORT).show()
        }
        private fun showLinkMenu(url:String){
            closeContextMenus()
            val panel=ContextMenuPanel(root,web,bottomBar)
            panel.addAction(tr("Tarayıcıda aç","Open in browser")){closeContextMenus();openExternal(url)}
            panel.addAction(tr("Bağlantıyı kopyala","Copy link")){closeContextMenus();copyLink(url)}
            panel.addAction(tr("İptal","Cancel")){closeContextMenus()}
            linkMenu=panel.show()
        }
        private fun openExternal(url:String):Boolean {
            if(!ExternalBrowser.open(this@BrowserService,url)){
                Toast.makeText(this@BrowserService,tr("Uygun tarayıcı bulunamadı.","No suitable browser found."),Toast.LENGTH_LONG).show()
                return false
            }
            closeContextMenus()
            if(s.mode!=Mode.MINI)change(Mode.MINI)
            return true
        }
        private fun routePopup(url:String):Boolean {
            val source=popupSource?:return false
            if(popupRouting)return true
            if(url=="about:blank")return false
            if(!NavigationPolicy.external(source,url,true)){popupSource=null;popupParentId=null;return false}
            popupRouting=true
            web.stopLoading()
            val parent=popupParentId?.let{windows[it]}
            val opened=(parent?:this).openExternal(url)
            root.post {
                if(windows[s.id]===this@BrowserWindow)remove(this@BrowserWindow)
                if(!opened&&parent!=null&&windows[parent.s.id]===parent)selectWindow(parent.s.id)
            }
            return true
        }
        private var attached=false
        private var focused=false
        private var menuOpen by mutableStateOf(false)
        private var menuAddressRequest by mutableStateOf(false)
        private var menuSection by mutableStateOf(BrowserMenuSection.MAIN)
        private var pickerOpen=false
        private var fileCallback:ValueCallback<Array<Uri>>?=null
        private var deliveringBatch:UploadBatch?=null
        private val uploadedBatches=mutableListOf<UploadBatch>()
        private fun cancelFilePicker(){
            val cb=fileCallback
            fileCallback=null;pickerOpen=false
            Picker.cancel(s.id)
            deliveringBatch?.delete();deliveringBatch=null
            if(cb!=null){
                runCatching{cb.onReceiveValue(null)}
                if(attached&&!shuttingDown)refreshDock()
            }
        }
        private fun releaseUploadFiles(){
            uploadedBatches.forEach{it.delete()}
            uploadedBatches.clear()
        }
        private fun deliverFiles(view:WebView,epoch:Long,callback:ValueCallback<Array<Uri>>,batch:UploadBatch?){
            if(fileCallback!==callback){batch?.delete();return}
            deliveringBatch=batch
            if(shuttingDown||!attached||view!==web||epoch!=pageEpoch){
                cancelFilePicker();return
            }
            // The original WebView stays expanded. Restore its overlay after the picker
            // Activity, then let Chromium receive stable private content URIs.
            refreshDock()
            val deadline=SystemClock.elapsedRealtime()+1800L
            val complete=object:Runnable {
                override fun run(){
                    if(fileCallback!==callback)return
                    if(!attached||view!==web||epoch!=pageEpoch||s.mode==Mode.MINI){
                        cancelFilePicker();return
                    }
                    if(batch!=null&&!root.hasWindowFocus()&&SystemClock.elapsedRealtime()<deadline){
                        root.postDelayed(this,80);return
                    }
                    pickerOpen=false;fileCallback=null;deliveringBatch=null
                    if(batch!=null)uploadedBatches.add(batch)
                    runCatching{callback.onReceiveValue(batch?.uris)}
                        .onFailure{
                            if(batch!=null){uploadedBatches.remove(batch);batch.delete()}
                            Toast.makeText(this@BrowserService,tr("Dosya WebView'a aktarılamadı.","Could not transfer file to WebView."),Toast.LENGTH_LONG).show()
                        }
                    refreshDock()
                }
            }
            root.postDelayed(complete,120)
        }
        private var mediaRequest:PermissionRequest?=null
        private var mediaGrantRollback:(()->Unit)?=null
        private val mediaApproved=mutableSetOf<String>()
        fun forgetMediaApproval(){mediaApproved.clear()}
        private var lastMediaErrorAt=0L
        private fun mediaError(code:String){
            android.util.Log.w("FloatingBrowser","Media: "+code)
            val now=SystemClock.elapsedRealtime()
            if(now-lastMediaErrorAt<1200L)return
            lastMediaErrorAt=now
            Toast.makeText(this@BrowserService,"Ses / kamera: "+code,Toast.LENGTH_LONG).show()
        }
        private var keyboard=0
        private var imeScheduled=false
        private var pendingIme=0
        private var miniActive=false
        private var miniMoved=false
        private var miniLongPressed=false
        private val miniLongPress=Runnable {
            if(miniActive&&!miniMoved&&attached&&s.mode==Mode.MINI&&dockShown&&!Picker.active&&MediaPermissionFlow.current==null){
                miniLongPressed=true;pendingDockId=null
                root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);showSessionChooser(false)
            }
        }
        private var miniPointer=-1
        private var miniDownX=0f
        private var miniDownY=0f
        private var miniStartX=0
        private var miniStartY=0
        private var miniTargetX=0
        private var miniTargetY=0
        private var miniBounds=Rect()
        private var miniFrameScheduled=false
        private var pendingDockId:String?=null
        private var tapSessionId:String?=null
        private var dockGeometry by mutableStateOf(DockGeometry.create(1,1,0,1,1,1))
        private var dockShown by mutableStateOf(false)
        private var lastWindow= intArrayOf()
        private val miniFrame=Runnable {miniFrameScheduled=false;flushMini()}
        private val imeCommit=Runnable {
            if(attached&&focused&&s.mode!=Mode.MINI&&keyboard!=pendingIme){keyboard=pendingIme;layout()}
        }
        private val imeSample=Runnable {imeScheduled=false;sampleIme()}
        private val phasePoll=object:Runnable {
            override fun run(){
                if(!attached)return
                val v=web
                val url=v.url
                if(!pollPending&&chatHost(Uri.parse(url?:"").host)){
                    val epoch=pageEpoch
                    pollPending=true
                    val ticket=++pollTicket
                    val timeout=Runnable{
                        if(ticket==pollTicket&&epoch==pageEpoch&&pollPending){
                            pollTicket++;pollPending=false
                            SmartLoops.agentDiagnostics[s.id]="snapshot timed out; read-only retry"
                        }
                    }
                    root.postDelayed(timeout,12000L)
                    val power=getSystemService(PowerManager::class.java)
                    // No automatic history scan; the snapshot only expires cached rows.
                    val limited=power?.isPowerSaveMode!=false||power?.isInteractive!=true
                    v.evaluateJavascript("typeof window.__floatingSnapshot === 'function' ? window.__floatingSnapshot("+(s.mode==Mode.MINI)+","+limited+") : null"){raw->
                        root.removeCallbacks(timeout)
                        if(ticket!=pollTicket)return@evaluateJavascript
                        if(epoch==pageEpoch)pollPending=false
                        if(attached&&v===web&&epoch==pageEpoch){
                            if(raw=="null"||raw==null) v.evaluateJavascript(script){if(attached&&v===web&&epoch==pageEpoch)syncPromptHook(true)}
                            else runCatching{
                                val o=JSONObject(raw)
                                if(o.optString("url")==v.url){
                                    syncPromptHook()
                                    val title=o.optString("title")
                                    if(title.isNotBlank()&&title!=s.title){s.title=title.take(100);BrowserState.store(this@BrowserService);PageLibrary.updateTitle(this@BrowserService,url.orEmpty(),s.title)}
                                    val phase=Phase.valueOf(o.getString("phase"))
                                    val now=SystemClock.elapsedRealtime()
                                    teamLastSnapshot=now;teamOnline=o.optBoolean("online",true)
                                    teamPageFault=o.optString("fault")
                                    teamDraftClear=o.optBoolean("draftClear",false)
                                    val progress=phase.name+":"+o.optString("progress")
                                    if(progress!=teamProgress){teamProgress=progress;teamProgressAt=now}
                                    if(!quickSending)applyPhase(phase)
                                    agentScanSettling=SmartLoops.agentEnabled&&o.optString("agentScanStatus").endsWith(":settling")
                                    val revision=o.optInt("revision")
                                    teamObservedRevision=revision
                                    val currentUrl=o.optString("url")
                                    val readyNow=o.optBoolean("orchestratorReady")&&o.optBoolean("draftClear")
                                    if(!readyNow){teamReadySince=0L;teamReadyUrl=""}
                                    else if(teamReadyUrl!=currentUrl||teamReadySince==0L){teamReadyUrl=currentUrl;teamReadySince=now}
                                    val stableReady=readyNow&&teamReadyUrl==currentUrl&&now-teamReadySince>=1200L
                                    orchestratorObserved=o.optBoolean("orchestratorConfigured")
                                    orchestratorObservedUrl=currentUrl
                                    orchestratorUser=o.optString("orchestratorUserId").take(128)
                                    if(!quickSending)observeDock(phase,revision)
                                    if(SmartLoops.agentEnabled&&NativeChatInput.allowed(currentUrl)&&!SmartLoops.active(s.id)&&(phase!=Phase.READY||revision<=0)){
                                        val status=o.optString("agentScanStatus","no-snapshot-status").take(100)
                                        SmartLoops.agentDiagnostics[s.id]="scan:"+status
                                    }
                                    if(phase==Phase.READY&&!quickSending&&(ReplySettings.value.mode==ReplyMode.POPUP||SmartLoops.watchesReply(s.id)||SmartLoops.agentEnabled&&NativeChatInput.allowed(currentUrl)||orchestratorFor(s)!=null))
                                        readCompletedReply(revision,currentUrl)
                                    if(!quickSending){
                                        tickLoop(revision,currentUrl)
                                        if(chatVisible())acknowledgeDock()
                                        tickOrchestrator(this@BrowserWindow,currentUrl,stableReady,o.optBoolean("draftClear"),orchestratorUser,o.optBoolean("orchestratorAssignmentMatch"))
                                    }
                                }
                            }
                        }
                    }
                }
                val power=getSystemService(PowerManager::class.java)
                val conserve=(power?.isPowerSaveMode==true||power?.isInteractive==false)&&
                    orchestratorFor(s)==null&&!SmartLoops.agentEnabled&&!SmartLoops.watchesReply(s.id)
                root.postDelayed(this,if(chatHost(Uri.parse(v.url?:"").host))phasePollDelay(s.phase,s.mode,conserve) else 10000L)
            }
        }
        private var lastX=0
        private var lastY=0
        private var lastPageGeometry:Triple<Int,Int,Mode>?=null
        private var baseW=0
        private var baseH=0
        private var dragX=0f
        private var dragY=0f
        private var wasMode=s.restoreMode
        private var lastGesture=0L
        private var downloadAllowedUntil=0L
        private var historyTicket=""
        private var historyDeadline=0L
        private var historyWakePending=false
        private var historyClockGeneration=0L
        private fun resetHistoryClock(){
            historyClockGeneration++;historyDeadline=0L;historyWakePending=false
        }
        private var compactTicket=""
        private var compactEpoch=-1L
        private var compactUrl=""
        private var contextPasteId=""
        private fun supportedBridge(uri:Uri):Boolean = uri.userInfo==null&&DownloadProtocol.bridgeOrigin(uri.scheme,uri.host,uri.port)
        private val downloads=Downloads(this@BrowserService,{DownloadCenter.notice(this@BrowserService,tr("İndirme","Download"),it)},{item->
            if(attached&&s.mode==Mode.MINI&&replyPopupId==s.id){closeReplyPopup();MediaHistory.open(this@BrowserService,item)}
        },{id->if(attached)web.evaluateJavascript("window.__floatingCancelDownload && window.__floatingCancelDownload("+JSONObject.quote(id)+")",null)})
        private val binaryDownloads=WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_ARRAY_BUFFER)
        private val script=assets.open("browser.js").bufferedReader().use{it.readText()}
            .replace("/* NATIVE_BINARY */ false",binaryDownloads.toString())+"\n"+
            assets.open("chat-tools.js").bufferedReader().use{it.readText()}
        private val lp=WindowManager.LayoutParams(1,1,WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT).apply{
                gravity=Gravity.TOP or Gravity.LEFT
                softInputMode=WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
                if(Build.VERSION.SDK_INT>=30)setFitInsetsTypes(0)
            }
        private val windowBackground=GradientDrawable().apply{setColor(0xFF10121A.toInt());cornerRadius=dp(18).toFloat();setStroke(dp(1),0xFF7062A0.toInt())}
        private var deferredRestoreLoad:Runnable?=null
        private fun cancelDeferredRestoreLoad(){
            deferredRestoreLoad?.let{root.removeCallbacks(it)}
            deferredRestoreLoad=null
        }
        fun attach(load:Boolean,restoreDelayMs:Long=0L){
            root.setViewTreeLifecycleOwner(owner);root.setViewTreeViewModelStoreOwner(owner);root.setViewTreeSavedStateRegistryOwner(owner)
            root.clipChildren=true;root.clipToOutline=true
            root.background=windowBackground
            chrome.setContent{FloatTheme{Toolbar()}}
            chrome.addOnLayoutChangeListener{_,_,_,_,_,_,_,_,_->if(s.mode==Mode.MINI)content.translationY=if(bottomBar)0f else -chrome.height.toFloat()}
            bubble.setContent{FloatTheme{Mini()}}
            content.addView(chrome,LinearLayout.LayoutParams(-1,-2))
            configureWeb(web)
            pageViewport.addView(web,FrameLayout.LayoutParams(-1,-1))
            pageViewport.setPageZoom(s.zoom)
            content.addView(pageViewport,LinearLayout.LayoutParams(-1,0,1f))
            root.addView(content,FrameLayout.LayoutParams(1,1))
            manager.setContent{FloatTheme{if(managerOpen&&s.mode!=Mode.MINI)ManagerPanel()}}
            manager.visibility=View.GONE
            root.addView(manager,FrameLayout.LayoutParams(-1,-1))
            root.addView(bubble,FrameLayout.LayoutParams(-1,-1))
            applyAppearance()
            layout();wm.addView(root,lp);attached=true
            MonitorFixture.attach(web,{change(Mode.MINI)},{val xy=IntArray(2);bubble.getLocationOnScreen(xy);Rect(xy[0],xy[1],xy[0]+bubble.width,xy[1]+bubble.height)})
            root.setOnApplyWindowInsetsListener{_,insets->scheduleIme();insets}
            root.viewTreeObserver.addOnGlobalLayoutListener{scheduleIme()}
            if(s.mode!=Mode.MINI)focus(this)
            layout();root.requestApplyInsets()
            if(load){
                if(restoreDelayMs<=0L)web.loadUrl(normalizeUrl(s.url))
                else {
                    val expected=s.url;val v=web
                    val task=Runnable{
                        cancelDeferredRestoreLoad()
                        if(attached&&v===web&&s.url==expected&&v.url.orEmpty() in setOf("","about:blank")){
                            v.loadUrl(normalizeUrl(expected))
                            root.removeCallbacks(phasePoll);root.postDelayed(phasePoll,800)
                        }
                    }
                    deferredRestoreLoad=task;root.postDelayed(task,restoreDelayMs)
                }
            }
            root.postDelayed(phasePoll,800)
        }
        fun applyAppearance(){
            val appearance=AppearanceSettings.value
            appearance.applyTo(s)
            pageViewport.setPageZoom(s.zoom)
            val next=appearance.bottomBar
            if(next!=bottomBar){
                bottomBar=next
                content.removeView(chrome)
                content.addView(chrome,if(bottomBar)content.childCount else 0,LinearLayout.LayoutParams(-1,-2))
            }
            layout()
        }
        fun activate(requestFocus:Boolean=true){
            deferredRestoreLoad?.run()
            showManager(false)
            if(s.mode==Mode.MINI)change(wasMode,requestFocus)else if(requestFocus)focus(this)
            if(requestFocus&&chatVisible())acknowledgeDock()
        }
        fun isDockGestureActive()=miniActive
        fun deferDockExpansion(id:String):Boolean {
            if(!isDockGestureActive())return false
            pendingDockId=id;return true
        }
        private fun showManager(show:Boolean,tab:Int=0){
            if(show)managerTab=tab
            managerOpen=show
            manager.visibility=if(show&&s.mode!=Mode.MINI)View.VISIBLE else View.GONE
            if(show){closeNativeComposer();closeContextMenus();menuOpen=false;web.clearFocus()}
        }
        private fun imeVisible():Boolean = Build.VERSION.SDK_INT>=30&&root.rootWindowInsets?.isVisible(AndroidInsets.Type.ime())==true
        private fun scheduleIme(){
            if(!attached||!focused||s.mode==Mode.MINI||imeScheduled)return
            imeScheduled=true
            root.postOnAnimation(imeSample)
        }
        private fun sampleIme(){
            if(!attached||!focused||s.mode==Mode.MINI)return
            val b=bounds()
            val frame=Rect()
            root.getWindowVisibleDisplayFrame(frame)
            val frameOverlap=if(frame.bottom>0)(b.bottom-frame.bottom).coerceIn(0,b.height())else 0
            var candidate=if(frameOverlap>=dp(80))frameOverlap else 0
            if(Build.VERSION.SDK_INT>=30){
                val metrics=wm.currentWindowMetrics
                val insets=metrics.windowInsets
                val ime=insets.getInsets(AndroidInsets.Type.ime()).bottom
                if(insets.isVisible(AndroidInsets.Type.ime())&&ime>0)
                    candidate=(b.bottom-(metrics.bounds.bottom-ime)).coerceIn(0,b.height())
                else if(imeVisible()&&candidate==0){
                    // A clipped overlay can report a zero local inset even
                    // while the IME is visible. Retain the last known overlap
                    // instead of feeding its own resized geometry back in.
                    candidate=maxOf(keyboard,pendingIme)
                    if(candidate==0){
                        val local=root.rootWindowInsets?.getInsets(AndroidInsets.Type.ime())?.bottom?:0
                        candidate=local.coerceIn(0,b.height())
                    }
                }
            }
            if(candidate!=pendingIme){
                pendingIme=candidate
                root.removeCallbacks(imeCommit)
                root.postDelayed(imeCommit,if(candidate==0)140L else 75L)
            }
        }
        private fun applyPhase(p:Phase){
            if(p!=s.phase)diagnostic(s.id,"phase",s.phase.name+"->"+p.name)
            val target=AutomationSettings.value.completion(s.phase,p,s.mode,wasMode,pickerOpen||Picker.active)
            s.phase=p
            if(p==Phase.BUSY)agentSendFailed=false
            if(p!=Phase.READY&&completedReply!=null)clearCompletedReply()
            if(target!=null&&attached&&!SmartLoops.active(s.id)&&groupRoot(s)==s.id&&orchestratorFor(s)==null&&ReplySettings.value.mode==ReplyMode.EXPAND)autoExpand(s.id)
        }
        private fun cancelMediaRequest(request:PermissionRequest?=null,canceledByWeb:Boolean=false){
            val active=mediaRequest?:return
            if(request!=null&&active!==request)return
            if(MediaPermissionFlow.current?.owner==s.id){
                MediaPermissionFlow.cancel(s.id,canceledByWeb)
            }else{
                mediaRequest=null
                mediaGrantRollback?.invoke();mediaGrantRollback=null
                if(!canceledByWeb)runCatching{active.deny()}
            }
        }
        private fun askMediaPermission(v:WebView,request:PermissionRequest){
            val resources=request.resources
            val permissions=MediaPolicy.permissions(resources.toList())
            val origin=MediaPolicy.origin(request.origin.toString())
            val current=MediaPolicy.origin(v.url?:"")
            if(!attached||v!==web||s.mode==Mode.MINI||!focused||managerOpen||pickerOpen||
                mediaRequest!=null||MediaPermissionFlow.current!=null||Picker.active||
                permissions==null||origin==null||origin!=current){
                request.deny()
                if(attached&&s.mode!=Mode.MINI)mediaError("SITE_REQUEST_DENIED")
                return
            }
            val epoch=pageEpoch
            val valid={attached&&v===web&&epoch==pageEpoch&&s.mode!=Mode.MINI&&focused&&
                MediaPolicy.origin(v.url?:"")==origin&&
                permissions.all{checkSelfPermission(it)==PackageManager.PERMISSION_GRANTED}}
            val requiredMask=(if(resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE))ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0) or
                (if(resources.contains(PermissionRequest.RESOURCE_VIDEO_CAPTURE))ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA else 0)
            val remembered=RememberedMedia.allows(this@BrowserService,origin,permissions)
            val previouslyApproved=if(remembered)mediaApproved+resources.toList() else mediaApproved
            if(valid()&&MediaPolicy.canReuse(previouslyApproved,resources.toList(),mediaSessions[s.id]?:0,requiredMask)&&root.hasWindowFocus()){
                runCatching{request.grant(resources)}.onFailure{mediaError("WEBVIEW_GRANT_FAILED")}
                return
            }
            mediaRequest=request
            val ticket=MediaPermissionFlow.begin(s.id,origin,permissions){allow,webCanceled->
                if(webCanceled||!allow||!valid()){
                    mediaRequest=null
                    if(!webCanceled)runCatching{request.deny()}
                    if(allow&&!webCanceled)mediaError("RUNTIME_OR_DOCUMENT_DENIED")
                    if(!shuttingDown)refreshDock()
                    false
                }else{
                    val previous=mediaSessions[s.id]
                    // The approval Activity is still visible here. Promote the service before it closes.
                    if(!updateCaptureTypes(s.id,resources)){
                        mediaRequest=null;runCatching{request.deny()};mediaError("FOREGROUND_SERVICE_DENIED")
                        refreshDock();false
                    }else{
                        mediaGrantRollback={restoreCaptureTypes(s.id,previous)}
                        // Restore the WebView first, and wait for its actual window focus.
                        // Granting while alpha=0 / NOT_FOCUSABLE races Chromium's capture startup.
                        refreshDock()
                        val deadline=SystemClock.elapsedRealtime()+2000L
                        val complete=object:Runnable{
                            override fun run(){
                                if(mediaRequest!==request)return
                                if(!valid()){
                                    cancelMediaRequest(request);mediaError("DOCUMENT_CHANGED");return
                                }
                                if(!root.hasWindowFocus()||!v.isShown){
                                    if(SystemClock.elapsedRealtime()<deadline){root.postDelayed(this,80L);return}
                                    cancelMediaRequest(request);mediaError("WINDOW_NOT_FOCUSED");return
                                }
                                mediaRequest=null
                                val granted=runCatching{request.grant(resources);true}.getOrDefault(false)
                                if(granted){mediaApproved.addAll(resources);mediaGrantRollback=null}
                                else{
                                    mediaGrantRollback?.invoke();mediaGrantRollback=null
                                    runCatching{request.deny()};mediaError("WEBVIEW_GRANT_FAILED")
                                }
                            }
                        }
                        root.postDelayed(complete,100L)
                        true
                    }
                }
            }
            if(ticket==null){mediaRequest=null;request.deny();return}
            menuOpen=false
            runCatching{
                startActivity(Intent(this@BrowserService,MediaPermissionActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("ticket",ticket))
                (overlayContext.getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
                    .hideSoftInputFromWindow(root.windowToken,0)
                refreshDock()
            }.onFailure{MediaPermissionFlow.cancel(s.id);mediaError("PERMISSION_ACTIVITY_FAILED")}
        }
        @Suppress("SetJavaScriptEnabled")
        private fun configureWeb(v:WebView){
            v.setBackgroundColor(0xFF101113.toInt())
            v.settings.apply{
                javaScriptEnabled=true;domStorageEnabled=true;databaseEnabled=true
                allowFileAccess=false;allowContentAccess=true
                mixedContentMode=WebSettings.MIXED_CONTENT_NEVER_ALLOW
                javaScriptCanOpenWindowsAutomatically=false;setSupportMultipleWindows(true)
                useWideViewPort=true;loadWithOverviewMode=true;builtInZoomControls=true;displayZoomControls=false
                textZoom=100;mediaPlaybackRequiresUserGesture=true
            }
            if(WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING))
                androidx.webkit.WebSettingsCompat.setAlgorithmicDarkeningAllowed(v.settings,true)
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(v,true)
            v.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT,false)
            if(WebViewFeature.isFeatureSupported(WebViewFeature.WEB_VIEW_RENDERER_CLIENT_BASIC_USAGE)){
                WebViewCompat.setWebViewRenderProcessClient(v,object:androidx.webkit.WebViewRenderProcessClient(){
                    override fun onRenderProcessUnresponsive(view:WebView,renderer:androidx.webkit.WebViewRenderProcess?){
                        if(view!==web||!attached||rendererUnresponsive)return
                        rendererUnresponsive=true
                        android.util.Log.w("FloatingBrowser","WebView renderer reported unresponsive")
                        if(s.mode!=Mode.MINI)Toast.makeText(this@BrowserService,tr("WebView yanıt vermiyor. Menüden yeniden açabilirsin.","WebView is not responding. Reopen it from the menu."),Toast.LENGTH_LONG).show()
                    }
                    override fun onRenderProcessResponsive(view:WebView,renderer:androidx.webkit.WebViewRenderProcess?){
                        if(view===web&&attached)rendererUnresponsive=false
                    }
                })
            }
            applyDesktop(v)
            val rules=DownloadProtocol.BRIDGE_ORIGINS
            if(WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)){
                // Origin and main-frame are verified for every message. Never expose credentials to JS.
                WebViewCompat.addWebMessageListener(v,"FloatingBridge",rules){view,message,origin,isMainFrame,reply->
                    val current=Uri.parse(view.url?:"")
                    if(!isMainFrame||!supportedBridge(origin)||!supportedBridge(current)||!DownloadProtocol.sameBridgeOrigin(origin.host,origin.port,current.host,current.port))return@addWebMessageListener
                    if(view!==web)return@addWebMessageListener
                    if(message.type==WebMessageCompat.TYPE_ARRAY_BUFFER){
                        if(!binaryDownloads||!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_ARRAY_BUFFER))return@addWebMessageListener
                        val frame=DownloadProtocol.decodeBinary(message.arrayBuffer)?:return@addWebMessageListener
                        val chunk=JSONObject().put("kind","chunk").put("id",frame.id).put("offset",frame.offset)
                        downloads.messageAsync(chunk,frame.data){ok->reply.postMessage(frame.ack+"|"+if(ok)"1" else "0")}
                        return@addWebMessageListener
                    }
                    val raw=message.data?:return@addWebMessageListener
                    if(raw.length>DownloadProtocol.MAX_BASE64+2048)return@addWebMessageListener
                    runCatching{val o=JSONObject(raw)
                        val kind=o.optString("kind")
                        if(!chatHost(origin.host)&&!DownloadProtocol.downloadKind(kind)){
                            val ack=o.optString("ack")
                            if(ack.isNotBlank())reply.postMessage(ack+"|0")
                            return@addWebMessageListener
                        }
                        if(kind=="phase"){
                            // Status is consumed from a single ordered native snapshot path.
                            // A delayed bridge message must not overwrite a newer READY snapshot.
                        }else if(o.optString("kind") in setOf("history-begin","history-wait","history-end")){
                            val ack=o.optString("ack")
                            if(chatHost(origin.host))handleHistoryClock(o){ok->
                                if(ack.isNotBlank())reply.postMessage(ack+"|"+if(ok)"1" else "0")
                            }else if(ack.isNotBlank())reply.postMessage(ack+"|0")
                        }else if(o.optString("kind") in setOf("context-begin","context-chunk","context-end")){
                            val ok=chatHost(origin.host)&&handleContextMessage(o)
                            val ack=o.optString("ack")
                            if(ack.isNotBlank())reply.postMessage(ack+"|"+if(ok)"1" else "0")
                        }else if(kind=="native-send-intent"){
                            if(chatHost(origin.host))recordSendIntent(o)
                        }else if(kind=="prompt-hook-error"){
                            if(chatHost(origin.host)&&view===web&&s.mode!=Mode.MINI&&o.optString("url")==view.url&&NativeChatInput.allowed(view.url.orEmpty())){
                                val reason=o.optString("reason").takeIf{it in setOf("size","draft-mismatch","draft-changed","context-changed","button-timeout","click-failed")}.orEmpty()
                                android.util.Log.i("FloatingPromptHook","send stopped: "+reason)
                                val message=when(reason){
                                    "button-timeout"->tr("Hook hazır; gönder düğmesi hazır olmadı. Tekrar gönder.","Hook ready; send button not ready. Try sending again.")
                                    "draft-changed","context-changed"->tr("Taslak veya sohbet değişti; gönderim durduruldu.","Draft or chat changed; sending stopped.")
                                    else->tr("Hook doğrulanamadı; mesaj gönderilmedi. Taslağı kontrol et.","Hook could not be verified; message was not sent. Check the draft.")
                                }
                                Toast.makeText(this@BrowserService,message,Toast.LENGTH_LONG).show()
                            }
                        }else if(o.optString("kind")=="media-error"){
                            val code=o.optString("code")
                            if(chatHost(origin.host)&&view===web&&s.mode!=Mode.MINI&&
                                code in setOf("NotAllowedError","NotReadableError","NotFoundError","AbortError","OverconstrainedError","InvalidStateError","NotSupportedError","SecurityError","TypeError","UnknownError"))
                                mediaError(code)
                        }else {
                            val now=SystemClock.elapsedRealtime()
                            val requestedPreview=chatHost(origin.host)&&kind=="begin"&&previewTicket.isNotBlank()&&now<=previewUntil&&o.optString("previewTicket")==previewTicket
                            if(requestedPreview)previewTicket=""
                            o.put("preview",requestedPreview)
                            val legacy=DownloadProtocol.legacyDownloadHost(origin.host)
                            val authorized=requestedPreview||DownloadProtocol.canBegin(legacy,lastGesture,downloadAllowedUntil,now)
                            if(o.optString("kind")=="begin"&&!authorized){
                                reply.postMessage(o.optString("ack")+"|0")
                                DownloadCenter.notice(this@BrowserService,o.optString("name",tr("İndirme","Download")),tr("İndirmeyi tekrar dokunarak başlat","Tap again to start the download"))
                            }else if(DownloadProtocol.downloadKind(kind)){
                                // Ordinary sites get one bridge download per native touch;
                                // a script cannot mint another permission via DownloadListener.
                                if(kind=="begin"&&!legacy){lastGesture=0L;downloadAllowedUntil=0L}
                                downloads.messageAsync(o){ok->
                                    val ack=o.optString("ack")
                                    if(ack.isNotBlank())reply.postMessage(ack+"|"+if(ok)"1" else "0")
                                }
                            }
                        }
                    }.onFailure{s.error=tr("Sayfa mesajı işlenemedi","Could not process page message")}
                }
                if(WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))
                    WebViewCompat.addDocumentStartJavaScript(v,script,rules)
            }
            v.webViewClient=object:WebViewClient(){
                override fun shouldInterceptRequest(view:WebView,request:WebResourceRequest):WebResourceResponse? =
                    MonitorFixture.response(request)?:super.shouldInterceptRequest(view,request)
                override fun shouldOverrideUrlLoading(view:WebView,request:WebResourceRequest):Boolean {
                    val u=request.url
                    if(!request.isForMainFrame)return u.scheme !in setOf("http","https","about","blob","data")
                    if(routePopup(u.toString()))return true
                    if(NavigationPolicy.external(view.url?:s.url,u.toString(),request.hasGesture())){
                        // Never replace the current live chat, even if no browser is installed.
                        openExternal(u.toString());return true
                    }
                    if(u.scheme=="https"||u.toString()=="about:blank")return false
                    if(u.scheme=="http"){view.loadUrl("https://"+u.toString().substringAfter("://"));return true}
                    if(request.hasGesture()&&u.scheme in setOf("mailto","tel")){
                        runCatching{startActivity(Intent(Intent.ACTION_VIEW,u).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))}
                    }
                    return true
                }
                override fun onPageStarted(view:WebView,url:String?,favicon:android.graphics.Bitmap?){super.onPageStarted(view,url,favicon);if(view!==web)return;if(url!=null&&routePopup(url))return;if(url!="about:blank")cancelDeferredRestoreLoad();resetSiteIcon(url);closeContextMenus();cancelFilePicker();releaseUploadFiles();cancelMediaRequest();mediaApproved.clear();clearCaptureTypes(s.id);clearCompletedReply();if(!preserveWakeDocument(SmartLoops.visibleRun(s),liveSendReceipt,url.orEmpty(),SystemClock.elapsedRealtime()))SmartLoops.interrupt(s.id);resetDockRead();pageEpoch++;lastPromptConfig="";teamReadySince=0L;teamReadyUrl="";if(liveSendReceipt?.accepts(url.orEmpty())!=true&&!(quickSending&&liveSendReceipt!=null&&url in setOf(null,"","about:blank"))){liveSendReceipt=null;quickSending=false};resetHistoryClock();contextPasteId="";pollPending=false;s.phase=Phase.UNKNOWN;s.error="";downloadAllowedUntil=0L;lastGesture=0L;previewTicket="";downloads.cancelAll()}
                override fun doUpdateVisitedHistory(view:WebView,url:String?,isReload:Boolean){
                    if(view===web&&url?.startsWith("https://")==true&&!popupRouting){
                        if(s.url!=url)resetDockRead()
                        s.url=url;pageViewport.setBottomAnchor(chatHost(Uri.parse(url).host));BrowserState.store(this@BrowserService)
                        PageLibrary.visit(this@BrowserService,url,view.title.orEmpty());syncPromptHook()
                    }
                }
                override fun onPageFinished(view:WebView,url:String?){
                    if(view===web&&url?.startsWith("https://")==true&&view.url==url&&!popupRouting){s.url=url;pageViewport.setBottomAnchor(chatHost(Uri.parse(url).host));BrowserState.store(this@BrowserService)
                        PageLibrary.visit(this@BrowserService,url,view.title.orEmpty())
                        resetSiteIcon(url)
                        if(s.siteIcon==null)receiveSiteIcon(view,view.favicon)
                        if(supportedBridge(Uri.parse(url)))view.evaluateJavascript(script){if(view===web&&view.url==url)syncPromptHook(true)}
                    };CookieManager.getInstance().flush()
                }
                override fun onReceivedHttpError(view:WebView,request:WebResourceRequest,errorResponse:WebResourceResponse){
                    super.onReceivedHttpError(view,request,errorResponse)
                    if(view===web&&request.isForMainFrame)diagnostic(s.id,"http_error",errorResponse.statusCode.toString())
                }
                override fun onReceivedError(view:WebView,request:WebResourceRequest,error:WebResourceError){
                    if(view===web&&request.isForMainFrame){diagnostic(s.id,"web_error",error.errorCode.toString());s.phase=Phase.ERROR;s.error=error.description.toString()}
                }
                override fun onRenderProcessGone(view:WebView,detail:RenderProcessGoneDetail):Boolean {
                    if(view!==web)return true
                    diagnostic(s.id,"renderer_gone",if(detail.didCrash())"crash" else "killed")
                    replaceWebView(dead=true,load=false);return true
                }
            }
            v.webChromeClient=object:WebChromeClient(){
                override fun onReceivedIcon(view:WebView,icon:Bitmap){
                    receiveSiteIcon(view,icon)
                }
                override fun onProgressChanged(view:WebView,newProgress:Int){if(view===web)s.progress=newProgress}
                override fun onReceivedTitle(view:WebView,title:String?){
                    if(view!==web)return
                    val next=title?.take(100)?.takeIf{it.isNotBlank()}?:return
                    if(s.title!=next){s.title=next;BrowserState.store(this@BrowserService)}
                    if(view===web)PageLibrary.updateTitle(this@BrowserService,view.url.orEmpty(),next)
                }
                override fun onCreateWindow(view:WebView,isDialog:Boolean,isUserGesture:Boolean,resultMsg:Message):Boolean{
                    if(!isUserGesture)return false
                    val source=view.url?:s.url
                    val hit=view.hitTestResult
                    val target=hit?.extra
                    if(hit?.type==WebView.HitTestResult.SRC_ANCHOR_TYPE&&target!=null&&NavigationPolicy.external(source,target,true)){
                        openExternal(target)
                        return false
                    }
                    // Unknown popup target: preserve internal sign-in/popups and route external URLs
                    // on their first main-frame navigation rather than consuming a live session.
                    val child=add(Session(start=source),false)?:return false
                    child.popupSource=source;child.popupParentId=s.id
                    (resultMsg.obj as WebView.WebViewTransport).webView=child.web;resultMsg.sendToTarget();return true
                }
                override fun onCloseWindow(window:WebView){remove(this@BrowserWindow)}
                override fun onPermissionRequest(request:PermissionRequest){askMediaPermission(v,request)}
                override fun onPermissionRequestCanceled(request:PermissionRequest){cancelMediaRequest(request,true)}
                override fun onGeolocationPermissionsShowPrompt(origin:String,callback:GeolocationPermissions.Callback){callback.invoke(origin,false,false)}
                override fun onShowFileChooser(view:WebView,filePathCallback:ValueCallback<Array<Uri>>,params:FileChooserParams):Boolean {
                    if(!attached||view!==web||s.mode==Mode.MINI||managerOpen||pickerOpen||Picker.active||
                        MediaPermissionFlow.current!=null||params.mode !in setOf(FileChooserParams.MODE_OPEN,FileChooserParams.MODE_OPEN_MULTIPLE)){
                        filePathCallback.onReceiveValue(null);return true
                    }
                    closeContextMenus();menuOpen=false
                    pickerOpen=true;fileCallback=filePathCallback
                    val epoch=pageEpoch
                    val ticket=Picker.begin(s.id){batch->deliverFiles(view,epoch,filePathCallback,batch)}
                    if(ticket==null){cancelFilePicker();return true}
                    runCatching{
                        (overlayContext.getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(root.windowToken,0)
                        startActivity(Intent(this@BrowserService,PickerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            .putExtra("ticket",ticket).putExtra("types",params.acceptTypes)
                            .putExtra("multiple",params.mode==FileChooserParams.MODE_OPEN_MULTIPLE))
                        refreshDock()
                    }.onFailure{
                        cancelFilePicker();refreshDock()
                        Toast.makeText(this@BrowserService,tr("Dosya seçici açılamadı.","Could not open file picker."),Toast.LENGTH_LONG).show()
                    }
                    return true
                }
            }
            v.setDownloadListener{url,ua,disp,mime,_->
                val u=Uri.parse(url);val origin=Uri.parse(v.url?:"")
                val same=supportedBridge(u)&&DownloadProtocol.sameBridgeOrigin(u.host,u.port,origin.host,origin.port)
                if(supportedBridge(origin)&&(same||u.scheme=="blob"||u.scheme=="data")&&WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)){
                    if(DownloadProtocol.legacyDownloadHost(origin.host))downloadAllowedUntil=SystemClock.elapsedRealtime()+15000L
                    val name=DownloadProtocol.modelName(URLUtil.guessFileName(if(u.scheme=="blob"||u.scheme=="data")"download" else url,disp,mime),mime)
                    v.evaluateJavascript("window.__floatingDownload && window.__floatingDownload("+JSONObject.quote(url)+","+JSONObject.quote(name)+")",null)
                }else if(u.scheme=="blob"||u.scheme=="data")DownloadCenter.notice(this@BrowserService,tr("İndirme","Download"),tr("Bu WebView yerel dosya aktarımını desteklemiyor.","This WebView does not support local file transfers."))
                else downloads.http(url,ua,disp,mime)
            }
            v.isLongClickable=true
            v.setOnLongClickListener{
                val hit=v.hitTestResult
                val url=hit?.extra
                if(hit?.type==WebView.HitTestResult.SRC_ANCHOR_TYPE&&url!=null&&NavigationPolicy.webUrl(url)){
                    showLinkMenu(url);true
                }else false // Chromium retains native selection handles and editing callbacks.
            }
            v.setOnTouchListener{_,event->if(event.action==MotionEvent.ACTION_DOWN){lastGesture=SystemClock.elapsedRealtime();if(!focused)focus(this)};false}
        }
        private fun applyDesktop(v:WebView){
            val default=WebSettings.getDefaultUserAgent(this@BrowserService)
            // Desktop layout is a presentation preference, not a Google sign-in workaround.
            v.settings.userAgentString=if(s.desktop){
                val version=Regex("Chrome/([0-9.]+)").find(default)?.groupValues?.get(1)
                if(version==null)default else "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/"+version+" Safari/537.36"
            }else default
        }
        fun setFocus(value:Boolean){
            val next=value&&s.mode!=Mode.MINI
            if(focused==next)return
            focused=next
            lp.flags=if(focused)lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv() else lp.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            if(!focused){
                nativeOpen=false
                root.removeCallbacks(imeSample);root.removeCallbacks(imeCommit)
                imeScheduled=false;pendingIme=0;keyboard=0;web.clearFocus()
            }
            layout()
            if(focused){root.requestApplyInsets();scheduleIme()}
        }
        fun change(mode:Mode,requestFocus:Boolean=true){
            if(mode==s.mode)return
            if(mode==Mode.MINI){closeContextMenus();cancelFilePicker();cancelMediaRequest()}
            root.removeCallbacks(miniFrame);root.removeCallbacks(miniLongPress)
            miniFrameScheduled=false;miniActive=false;pendingDockId=null
            if(mode==Mode.MINI){closeNativeComposer();menuOpen=false;showManager(false);wasMode=s.mode;s.restoreMode=wasMode; if(focused)(overlayContext.getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(root.windowToken,0)}
            s.mode=mode
            if(chatHost(Uri.parse(web.url?:s.url).host))web.evaluateJavascript("window.__floatingChatTools && window.__floatingChatTools.setMini("+(mode==Mode.MINI)+")",null)
            if(mode==Mode.MINI||!requestFocus)setFocus(false)else focus(this)
            layout();BrowserState.store(this@BrowserService);refreshDock()
        }
        fun layout(){
            val b=bounds();val w=b.width().coerceAtLeast(1);val h=b.height().coerceAtLeast(1)
            baseW=(w*s.width).roundToInt().coerceIn(dp(240).coerceAtMost(w),w)
            baseH=(h*s.height).roundToInt().coerceIn(dp(220).coerceAtMost(h),h)
            val mode=s.mode
            dockShown=mode==Mode.MINI&&dockHost(s.id)
            dockGeometry=DockGeometry.create(dp(AppearanceSettings.value.miniSize),dp(28),dp(3),dockSessions().size,w,h)
            val permissionUi=MediaPermissionFlow.current!=null||Picker.active||LoopLibraryVisibility.visible
            // Keep the input window opaque to WindowManager; only its drawn badge is translucent.
            lp.alpha=if(permissionUi)0f else if(dockShown)1f else if(mode==Mode.MINI)0f else s.opacity
            bubble.alpha=AppearanceSettings.value.miniOpacity
            lp.flags=if(permissionUi||mode==Mode.MINI&&!dockShown)lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            lp.flags=if(permissionUi||!focused||mode==Mode.MINI)lp.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE else lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
            val availH=(h-keyboard).coerceAtLeast(1)
            val ww=when(mode){Mode.MINI->if(dockShown)dockGeometry.width else 1;Mode.FULL->w;else->baseW}
            val hh=when(mode){Mode.MINI->if(dockShown)dockGeometry.height else 1;Mode.FULL->availH;else->baseH.coerceAtMost(availH)}
            val xy=when(mode){Mode.MINI->BrowserState.dockPosition.resolve(w,h,ww,hh);Mode.FULL->0 to 0;Mode.FLOAT->s.floating.resolve(w,h,baseW,baseH)}
            lastX=xy.first;lastY=xy.second
            lp.width=ww;lp.height=hh;lp.x=b.left+lastX;lp.y=b.top+lastY.coerceIn(0,(if(mode==Mode.MINI)h-hh else availH-hh).coerceAtLeast(0))
            val miniW=if(wasMode==Mode.FULL)w else baseW
            val miniH=if(wasMode==Mode.FULL)h else baseH
            val cw=if(mode==Mode.MINI)miniW else ww
            val ch=if(mode==Mode.MINI)miniH else hh
            // A keyboard or multiline native draft changes only the clip
            // area. Real page layout changes only for window size/mode/zoom.
            val nominalH=when(mode){Mode.MINI->miniH;Mode.FULL->h;Mode.FLOAT->baseH}
            val geometry=Triple(cw,nominalH,mode)
            if(attached&&lastPageGeometry!=null&&geometry!=lastPageGeometry&&
                chatHost(Uri.parse(web.url?:s.url).host)){
                // Retain the reading anchor across a hidden orientation change,
                // even if reopening produces no actual resize event.
                val code=when{
                    mode==Mode.MINI&&lastPageGeometry?.third!=Mode.MINI->"window.__floatingViewportHidden?.(true)"
                    mode!=Mode.MINI&&lastPageGeometry?.third==Mode.MINI->"window.__floatingViewportHidden?.(false)"
                    mode!=Mode.MINI->"window.__floatingPrepareResize?.()"
                    else->null
                }
                if(code!=null)runCatching{web.evaluateJavascript(code,null)}
            }
            lastPageGeometry=geometry
            pageViewport.setHidden(mode==Mode.MINI)
            pageViewport.setWindowGeometry(nominalH,dp(CompactToolbar.HEIGHT)+dp(2),mode!=Mode.MINI&&(nativeOpen||keyboard>0))
            pageViewport.setBottomAnchor(chatHost(Uri.parse(s.url).host))
            val cp=content.layoutParams
            if(cp.width!=cw||cp.height!=ch)content.layoutParams=FrameLayout.LayoutParams(cw,ch)
            // Retain the existing viewport and show a small live area behind the status badge.
            content.translationY=if(mode==Mode.MINI&&!bottomBar)-chrome.height.toFloat() else 0f
            content.alpha=if(mode==Mode.MINI)0f else 1f
            root.background=if(mode==Mode.MINI)null else windowBackground
            root.clipToOutline=mode!=Mode.MINI
            content.importantForAccessibility=if(mode==Mode.MINI)View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            bubble.visibility=if(dockShown)View.VISIBLE else View.GONE
            updateWindow()
        }
        private fun updateWindow(){
            if(!attached)return
            val next=intArrayOf(lp.x,lp.y,lp.width,lp.height,lp.flags,lp.alpha.toBits())
            if(lastWindow.contentEquals(next))return
            runCatching{wm.updateViewLayout(root,lp);lastWindow=next}
        }
        private fun flushMini(){
            if(!attached||s.mode!=Mode.MINI)return
            lp.x=miniTargetX;lp.y=miniTargetY
            lastX=lp.x-miniBounds.left;lastY=lp.y-miniBounds.top
            updateWindow()
        }
        private fun miniTouch(e:MotionEvent):Boolean {
            when(e.actionMasked){
                MotionEvent.ACTION_DOWN->{
                    miniActive=true;miniMoved=false;miniLongPressed=false;miniPointer=e.getPointerId(0)
                    miniDownX=e.rawX;miniDownY=e.rawY;miniStartX=lp.x;miniStartY=lp.y
                    miniTargetX=lp.x;miniTargetY=lp.y;miniBounds=bounds()
                    tapSessionId=dockSessions().getOrNull(dockGeometry.target(e.x,e.y))?.id
                    root.removeCallbacks(miniLongPress);root.postDelayed(miniLongPress,ViewConfiguration.getLongPressTimeout().toLong())
                }
                MotionEvent.ACTION_MOVE->{
                    if(!miniActive||miniLongPressed||e.getPointerId(0)!=miniPointer)return true
                    val dx=e.rawX-miniDownX;val dy=e.rawY-miniDownY
                    val slop=ViewConfiguration.get(overlayContext).scaledTouchSlop
                    if(!miniMoved&&dx*dx+dy*dy<slop.toFloat()*slop)return true
                    miniMoved=true;root.removeCallbacks(miniLongPress)
                    val pos=clampedDrag(miniStartX,miniStartY,dx,dy,miniBounds.left,miniBounds.top,miniBounds.right,miniBounds.bottom,lp.width,lp.height)
                    miniTargetX=pos.first;miniTargetY=pos.second
                    if(!miniFrameScheduled){miniFrameScheduled=true;root.postOnAnimation(miniFrame)}
                }
                MotionEvent.ACTION_POINTER_DOWN->{
                    root.removeCallbacks(miniLongPress)
                    root.removeCallbacks(miniFrame);miniFrameScheduled=false
                    if(miniMoved){flushMini();BrowserState.dockPosition=Position.from(lastX,lastY,miniBounds.width(),miniBounds.height(),lp.width,lp.height);BrowserState.store(this@BrowserService)}
                    miniActive=false;pendingDockId=null
                }
                MotionEvent.ACTION_UP,MotionEvent.ACTION_CANCEL->{
                    if(!miniActive)return true
                    root.removeCallbacks(miniLongPress);root.removeCallbacks(miniFrame);miniFrameScheduled=false
                    if(miniMoved){
                        flushMini()
                        BrowserState.dockPosition=Position.from(lastX,lastY,miniBounds.width(),miniBounds.height(),lp.width,lp.height)
                        BrowserState.store(this@BrowserService)
                    }
                    val pending=pendingDockId
                    miniActive=false;pendingDockId=null
                    if(shouldOpenMiniOnRelease(miniMoved,miniLongPressed,e.actionMasked==MotionEvent.ACTION_UP)){
                        tapSessionId?.let{selectWindow(it)}
                    }else if(!miniLongPressed&&pending!=null&&windows[pending]?.s?.phase==Phase.READY&&AutomationSettings.value.expandOnReady&&!Picker.active)autoExpand(pending)
                }
            }
            return true
        }
        private fun dragStart(){dragX=0f;dragY=0f}
        private fun dragEnd(){
            if(s.mode==Mode.FLOAT){
                AppearanceSettings.save(this@BrowserService,AppearanceSettings.value.copy(floating=s.floating))
            }
            BrowserState.store(this@BrowserService)
        }
        private fun drag(dx:Float,dy:Float){
            if(s.mode==Mode.FULL||keyboard>0)return
            dragX+=dx;dragY+=dy;val ix=dragX.toInt();val iy=dragY.toInt();dragX-=ix;dragY-=iy
            val b=bounds();val p=Position.from(lastX+ix,lastY+iy,b.width(),b.height(),lp.width,lp.height)
            if(s.mode==Mode.MINI)s.mini=p else s.floating=p
            layout()
        }
        private fun openChatCompact(){
            resetHistoryClock()
            compactTicket=java.util.UUID.randomUUID().toString()
            historyTicket=compactTicket
            compactEpoch=pageEpoch
            compactUrl=web.url.orEmpty()
            web.evaluateJavascript("window.__floatingChatTools && window.__floatingChatTools.open('compact',"+JSONObject.quote(compactTicket)+","+isTurkishUi()+")",null)
        }
        private fun handleHistoryClock(o:JSONObject,reply:(Boolean)->Unit){
            val now=SystemClock.elapsedRealtime()
            val v=web;val url=v.url.orEmpty();val epoch=pageEpoch
            val ack=o.optString("ack")
            val kind=o.optString("kind")
            if(!attached||rendererUnresponsive||historyTicket.isBlank()||o.optString("ticket")!=historyTicket||
                compactEpoch!=epoch||compactUrl!=url||o.optString("url")!=url||!ack.matches(Regex("[0-9]{1,18}"))){
                reply(false);return
            }
            when(kind){
                "history-begin"->{
                    if(s.mode==Mode.MINI||lastGesture<=0L||now-lastGesture>2500L){reply(false);return}
                    resetHistoryClock();historyDeadline=now+150000L;reply(true)
                }
                "history-end"->{resetHistoryClock();reply(true)}
                "history-wait"->{
                    if(now>=historyDeadline||historyWakePending){reply(false);return}
                    val delay=o.optInt("ms",-1)
                    if(delay !in 0..2500){reply(false);return}
                    val generation=historyClockGeneration
                    historyWakePending=true
                    root.postDelayed({
                        val samePage=attached&&web===v&&pageEpoch==epoch&&v.url==url
                        val valid=samePage&&historyClockGeneration==generation&&SystemClock.elapsedRealtime()<historyDeadline
                        if(historyClockGeneration==generation)historyWakePending=false
                        if(samePage){
                            v.evaluateJavascript("window.__floatingHistoryWake && window.__floatingHistoryWake("+JSONObject.quote(ack)+","+valid+")",null)
                        }else runCatching{reply(false)}
                    },delay.coerceAtLeast(24).toLong())
                }
                else->reply(false)
            }
        }
        private fun handleContextMessage(o:JSONObject):Boolean{
            val now=SystemClock.elapsedRealtime()
            if(!attached||s.mode==Mode.MINI||rendererUnresponsive||compactTicket.isBlank()||
                o.optString("ticket")!=compactTicket||compactEpoch!=pageEpoch||
                o.optString("url")!=compactUrl||web.url!=compactUrl)return false
            val ok=when(o.optString("kind")){
                "context-begin"->{
                    if(lastGesture<=0L||now-lastGesture>2500L)return false
                    lastGesture=0L
                    contextTransfer.begin(compactTicket,compactUrl,o.optInt("total",-1),now)
                }
                "context-chunk"->contextTransfer.append(compactTicket,o.optInt("offset",-1),o.optString("text"),now)
                "context-end"->contextTransfer.finish(compactTicket,now)
                else->false
            }
            if(ok&&o.optString("kind")!="context-chunk")scheduleContextExpiry()
            if(ok&&o.optString("kind")=="context-end"){
                compactTicket=""
                Toast.makeText(this@BrowserService,tr("Bağlam hazır · yeni sohbeti aç","Context ready · open a new chat"),Toast.LENGTH_SHORT).show()
            }
            return ok
        }
        private fun pasteChatContext(){
            if(contextPasteId.isNotEmpty())return
            val item=contextTransfer.available(SystemClock.elapsedRealtime())?:return
            val v=web;val url=v.url.orEmpty();val epoch=pageEpoch
            val allowed=contextTransfer.destination(item,url)
            if(allowed!="OK"){
                val message=when(allowed){
                    "SAME"->tr("Önce yeni sohbet aç.","Open a new chat first.")
                    "PROJECT"->tr("Kaynak projenin içinde yeni sohbet aç.","Open a new chat in the source project.")
                    else->tr("ChatGPT sohbet sayfasını aç.","Open a ChatGPT conversation.")
                }
                Toast.makeText(this@BrowserService,message,Toast.LENGTH_LONG).show();return
            }
            val id=java.util.UUID.randomUUID().toString()
            contextPasteId=id
            fun valid()=contextPasteId==id&&attached&&s.mode!=Mode.MINI&&v===web&&pageEpoch==epoch&&v.url==url&&
                contextTransfer.available(SystemClock.elapsedRealtime())?.id==item.id
            fun args(op:String)=JSONObject().put("op",op).put("id",id).put("url",url)
            fun call(o:JSONObject,done:(String)->Unit){
                v.evaluateJavascript("window.__floatingContextPaste && window.__floatingContextPaste("+o.toString()+")"){raw->
                    done(raw?.removeSurrounding("\"").orEmpty())
                }
            }
            fun finish(result:String){
                if(contextPasteId!=id)return
                val stillCurrent=valid()
                contextPasteId=""
                if(result=="PASTED"&&stillCurrent){
                    contextTransfer.consume(item.id);scheduleContextExpiry()
                    Toast.makeText(this@BrowserService,tr("Bağlam mesaj alanında · gönderimi sen yap","Context in composer · send it yourself"),Toast.LENGTH_LONG).show()
                }else{
                    if(attached&&v===web&&v.url==url&&pageEpoch==epoch)runCatching{call(args("abort")){}}
                    val message=if(result=="DRAFT_OR_BUSY")tr("Mesaj alanı boş değil veya sohbet meşgul.","Composer is not empty or chat is busy.") else tr("Aktarım tamamlanamadı; taslağı kontrol et. Bağlam saklanıyor.","Transfer incomplete; check the draft. Context is retained.")
                    Toast.makeText(this@BrowserService,message,Toast.LENGTH_LONG).show()
                }
            }
            fun next(offset:Int){
                if(!valid()){finish("STALE");return}
                if(offset==item.text.length){call(args("end")){result->finish(result)};return}
                var end=minOf(item.text.length,offset+ChatContextTransfer.CHUNK_CHARS)
                if(end<item.text.length&&Character.isHighSurrogate(item.text[end-1]))end--
                val nextOffset=end
                call(args("chunk").put("offset",offset).put("text",item.text.substring(offset,end))){result->
                    if(result=="OK")next(nextOffset)else finish(result)
                }
            }
            call(args("begin").put("total",item.text.length)){result->if(result=="OK")next(0)else finish(result)}
        }
        fun trimIdleResources(){
            if(attached&&!rendererUnresponsive&&supportedBridge(Uri.parse(web.url.orEmpty())))
                runCatching{web.evaluateJavascript("typeof window.__floatingTrimIdleResources==='function'?window.__floatingTrimIdleResources():0",null)}
        }
        fun capturePreview():androidx.compose.ui.graphics.ImageBitmap? {
            val w=pageViewport.width;val h=pageViewport.height
            if(!attached||w<=0||h<=0||rendererUnresponsive)return null
            return runCatching{
                val scale=minOf(1f,360f/w,440f/h)
                val bitmap=Bitmap.createBitmap((w*scale).roundToInt().coerceAtLeast(1),(h*scale).roundToInt().coerceAtLeast(1),Bitmap.Config.ARGB_8888)
                val canvas=android.graphics.Canvas(bitmap);canvas.scale(scale,scale);pageViewport.draw(canvas)
                // A renderer can produce a blank software snapshot; do not pretend it is a preview.
                // The small bounded bitmap can be scanned in one bulk read; sparse samples
                // could incorrectly reject a white page containing only a few lines of text.
                val pixels=IntArray(bitmap.width*bitmap.height)
                bitmap.getPixels(pixels,0,bitmap.width,0,0,bitmap.width,bitmap.height)
                val varied=pixels.any{it!=pixels[0]}
                if(varied)bitmap.asImageBitmap()else {bitmap.recycle();null}
            }.getOrNull()
        }
        fun dispose(){cancelDeferredRestoreLoad();SmartLoops.interrupt(s.id);resetHistoryClock();contextPasteId="";root.removeCallbacks(miniLongPress);closeContextMenus();cancelFilePicker();cancelMediaRequest();root.removeCallbacks(phasePoll);root.removeCallbacks(imeSample);root.removeCallbacks(imeCommit);root.removeCallbacks(miniFrame);downloads.close();if(attached)runCatching{wm.removeViewImmediate(root)};attached=false
            chrome.disposeComposition();bubble.disposeComposition();manager.disposeComposition();pageViewport.removeView(web);web.destroy();releaseUploadFiles();clearCaptureTypes(s.id);owner.dispose()}
        @Composable private fun SiteMark(session:Session,modifier:Modifier){
            val icon=session.siteIcon
            val plate=if(icon?.lightPlate==true)Color(0xFFF0F2F5)else Color.Transparent
            Box(modifier.clip(CircleShape).background(plate),contentAlignment=Alignment.Center){
                if(icon!=null)Image(bitmap=icon.image,contentDescription=null,
                    modifier=Modifier.fillMaxSize(if(icon.lightPlate).94f else 1f),contentScale=ContentScale.Fit)
                else Canvas(Modifier.fillMaxSize(.85f)){
                    val r=size.minDimension*.44f
                    val stroke=(size.minDimension*.08f).coerceAtLeast(1f)
                    drawCircle(Color(0xFFE3E8F1),radius=r,style=Stroke(stroke))
                    drawOval(Color(0xFFE3E8F1),topLeft=Offset(center.x-r*.47f,center.y-r),
                        size=androidx.compose.ui.geometry.Size(r*.94f,r*2),style=Stroke(stroke))
                    drawLine(Color(0xFFE3E8F1),Offset(center.x-r,center.y),Offset(center.x+r,center.y),strokeWidth=stroke)
                }
            }
        }
        // The visual transition is scoped to the displayed session, never to a poll or
        // recomposition. Initial composition and switching to an already-ready tab stay still.
        // Chat and automation are two independent channels. The page owns
        // the halo and lower-right badge; the loop owns a square upper-left badge.
        private fun dockPageColor(phase:Phase)=when(phase){
            Phase.IDLE->Color(0xFF8996AA)
            Phase.BUSY->Color(0xFF65ADFF)
            Phase.READY->Color(0xFF75E29A)
            Phase.ACTION->Color(0xFFFFC477)
            Phase.ERROR->Color(0xFFFF7585)
            Phase.UNKNOWN->Color(0xFF8996AA)
        }
        @Composable private fun dockMotion(session:Session):Pair<Color,androidx.compose.runtime.State<Float>>{
            val phase=windows[session.id]?.dockPhase()?:session.phase
            val color by animateColorAsState(dockPageColor(phase),animationSpec=tween(360),label="dock status tint")
            var previous by remember(session.id){mutableStateOf(phase)}
            val motion=remember(session.id){Animatable(1f)}
            LaunchedEffect(session.id,phase){
                val duration=DockAttention.duration(previous,phase)
                previous=phase
                if(duration>0){
                    motion.snapTo(0f)
                    motion.animateTo(1f,tween(duration,easing=LinearEasing))
                }else motion.snapTo(1f)
            }
            return color to motion.asState()
        }
        @Composable private fun DockAura(phase:Phase,color:Color,motion:androidx.compose.runtime.State<Float>,modifier:Modifier,rounded:Boolean,task:LoopRun?=null,clock:androidx.compose.runtime.State<Long>?=null,actualPhase:Phase=phase){
            // Two inexpensive radial gradients, behind the site mark. No blur layer,
            // shadow, infinite animation or change to the measured input bounds.
            Canvas(modifier){
                val d=size.minDimension
                if(d<=0f)return@Canvas
                val strength=DockAttention.auraStrength(phase,motion.value)
                val pulse=DockAttention.pulse(phase,motion.value)
                val flow=DockAttention.flow(phase,motion.value)
                val flash=DockAttention.flash(phase,motion.value)
                val sweep=flow*(motion.value-.5f)
                val radius=d*(.70f+.16f*flow+.04f*pulse)
                val corner=CornerRadius(d*(if(rounded).40f else .5f))
                drawRoundRect(Color(0xFF10151C).copy(alpha=.93f),cornerRadius=corner)
                drawRoundRect(
                    brush=Brush.radialGradient(
                        0f to color.copy(alpha=.96f*strength),
                        .44f to color.copy(alpha=.92f*strength),
                        .68f to color.copy(alpha=.65f*strength),
                        .86f to color.copy(alpha=.24f*strength),
                        1f to color.copy(alpha=0f),
                        center=Offset(size.width*(.48f+.16f*sweep),size.height*(.44f+.20f*sweep)),radius=radius),
                    cornerRadius=corner)
                drawRoundRect(
                    brush=Brush.radialGradient(
                        0f to color.copy(alpha=.58f*strength),
                        .6f to color.copy(alpha=.30f*strength),
                        1f to color.copy(alpha=0f),
                        center=Offset(size.width*(.76f-.30f*flow),size.height*(.78f-.22f*flow)),radius=d*(.56f+.18f*flow)),
                    cornerRadius=corner)
                if(flash>0f)drawRoundRect(brush=Brush.radialGradient(
                    0f to Color.White.copy(alpha=.32f*flash),
                    .55f to color.copy(alpha=.46f*flash),
                    1f to Color.Transparent,center=Offset(size.width*.38f,size.height*.36f),radius=d*.82f),cornerRadius=corner)
                // A violet progress arc is present only while a loop is
                // actually counting down; it never replaces the page halo.
                val fraction=task?.haloRemaining(actualPhase,maxOf(clock?.value?:0L,SystemClock.elapsedRealtime()))
                if(fraction!=null){
                    val stroke=(d*.065f).coerceAtLeast(1f)
                    val inset=stroke/2f+1f
                    val ringSize=Size((size.width-2f*inset).coerceAtLeast(1f),(size.height-2f*inset).coerceAtLeast(1f))
                    val tint=loopColor(LoopStatus.RUNNING)
                    drawOval(tint.copy(alpha=.30f),topLeft=Offset(inset,inset),size=ringSize,style=Stroke(stroke))
                    if(fraction>0f)drawArc(tint,-90f+360f*(1f-fraction),360f*fraction,false,topLeft=Offset(inset,inset),size=ringSize,style=Stroke(stroke))
                }
            }
        }
        @Composable private fun DockLoopBadge(task:LoopRun,modifier:Modifier){
            val tint=loopColor(task.status)
            Box(modifier.background(Color(0xFF171321),RoundedCornerShape(4.dp)).border(1.dp,tint,RoundedCornerShape(4.dp)),contentAlignment=Alignment.Center){
                Canvas(Modifier.fillMaxSize(.62f)){
                    val w=size.width;val h=size.height;val stroke=(size.minDimension*.15f).coerceAtLeast(1f)
                    fun line(x1:Float,y1:Float,x2:Float,y2:Float)=drawLine(tint,Offset(w*x1,h*y1),Offset(w*x2,h*y2),stroke,StrokeCap.Round)
                    when(task.status){
                        LoopStatus.RUNNING->drawPath(Path().apply{moveTo(w*.18f,h*.08f);lineTo(w*.92f,h*.5f);lineTo(w*.18f,h*.92f);close()},tint)
                        LoopStatus.PAUSED->{line(.26f,.13f,.26f,.87f);line(.74f,.13f,.74f,.87f)}
                        LoopStatus.DONE->{line(.1f,.5f,.4f,.8f);line(.4f,.8f,.9f,.2f)}
                        LoopStatus.STOPPED->drawRect(tint,topLeft=Offset(w*.16f,h*.16f),size=Size(w*.68f,h*.68f))
                    }
                }
            }
        }
        private fun agentStatusColor(status:AgentDockStatus)=when(status){
            AgentDockStatus.WORKING->Color(0xFFC4A5FF)
            AgentDockStatus.WAITING,AgentDockStatus.RECOVERING->Color(0xFFFFC477)
            AgentDockStatus.BLOCKED,AgentDockStatus.OFFLINE->Color(0xFFFF7585)
            AgentDockStatus.DONE->Color(0xFF72E4CE)
            AgentDockStatus.STARTING->Color(0xFF65ADFF)
            AgentDockStatus.STOPPED->Color(0xFF8996AA)
        }
        private fun agentStatusText(status:AgentDockStatus)=when(status){
            AgentDockStatus.STARTING->tr("Başlatılıyor","Starting")
            AgentDockStatus.WORKING->tr("Çalışıyor","Working")
            AgentDockStatus.WAITING->tr("Bekliyor","Waiting")
            AgentDockStatus.RECOVERING->tr("Kurtarılıyor","Recovering")
            AgentDockStatus.BLOCKED->tr("Engellendi","Blocked")
            AgentDockStatus.OFFLINE->tr("Çevrimdışı","Offline")
            AgentDockStatus.DONE->tr("Tamamlandı","Done")
            AgentDockStatus.STOPPED->tr("Durdu","Stopped")
        }
        private fun dockAgentDots(session:Session)=agentDockChildren(session.id,BrowserState.sessions.toList()).map{child->
            child.agentAlias to (orchestrators[session.id]?.stage?.worker(child.id)?.let{w->
                when(w.state){
                    AgentWork.DONE->AgentDockStatus.DONE
                    AgentWork.BLOCKED->AgentDockStatus.BLOCKED
                    AgentWork.STOPPED->AgentDockStatus.STOPPED
                    AgentWork.WORKING->AgentDockStatus.WORKING
                    else->AgentDockStatus.STARTING
                }
            }?:AgentDockStatus.STOPPED)
        }
        @Composable private fun DockAgentDots(dots:List<Pair<String,AgentDockStatus>>,modifier:Modifier){
            if(dots.isEmpty())return
            Canvas(modifier){
                val d=size.minDimension
                dots.forEachIndexed{i,(_,status)->
                    val center=Offset(size.width*AgentDotLayout.X,size.height*AgentDotLayout.y(i))
                    drawCircle(Color(0xFF10151C),d*(AgentDotLayout.RADIUS+AgentDotLayout.OUTLINE),center)
                    drawCircle(agentStatusColor(status),d*AgentDotLayout.RADIUS,center)
                }
            }
        }
        @Composable private fun Mini(){
            if(!dockShown)return
            val sessions=dockSessions()
            val current=sessions.firstOrNull()?:return
            // One shared, low-frequency native drawing clock; never poll WebView for this.
            val clock=remember{mutableLongStateOf(SystemClock.elapsedRealtime())}
            val counting=sessions.any{session->SmartLoops.visibleRun(session)?.haloRemaining(session.phase,SystemClock.elapsedRealtime())?.let{it>0f}==true}
            val waitKey=sessions.map{session->SmartLoops.visibleRun(session)?.let{Triple(it.token,it.due,it.waitStarted)}}
            LaunchedEffect(counting,waitKey){
                if(counting)while(true){
                    val now=SystemClock.elapsedRealtime();clock.longValue=now
                    if(dockSessions().none{session->SmartLoops.visibleRun(session)?.haloRemaining(session.phase,now)?.let{it>0f}==true})break
                    kotlinx.coroutines.delay(250L)
                }
            }
            val density=LocalDensity.current
            val geometry=dockGeometry
            BoxWithConstraints(Modifier.fillMaxSize()){
                val main=with(density){geometry.main.toDp()}
                Box(Modifier.fillMaxSize()){
                    sessions.drop(1).forEachIndexed{index,other->
                        val position=geometry.icons.getOrNull(index+1)?:return@forEachIndexed
                        key(other.id){
                            val (otherColor,otherMotion)=dockMotion(other)
                            val tiny=with(density){position.size.toDp()}
                            val task=windows[other.id]?.dockTask()
                            val otherPhase=windows[other.id]?.dockPhase()?:other.phase
                            val dots=dockAgentDots(other)
                            val description=miniTitle(other.title)+" · "+miniPhaseText(otherPhase)+(task?.let{" · Smart Loop: "+runStatus(it)}?:"")+dots.joinToString(""){(alias,state)->" · "+alias+" "+agentStatusText(state)}
                            Box(Modifier.absoluteOffset(x=with(density){position.left.toDp()},y=with(density){position.top.toDp()})
                                .size(tiny).semantics{contentDescription=description},
                                contentAlignment=Alignment.Center){
                                DockAura(otherPhase,otherColor,otherMotion,Modifier.matchParentSize(),false,task,clock,other.phase)
                                if(other.siteIcon!=null)SiteMark(other,Modifier.fillMaxSize(if(dots.isEmpty()).78f else AgentDotLayout.SITE_SIZE).graphicsLayer{
                                    translationX=if(dots.isEmpty())0f else tiny.toPx()*(AgentDotLayout.SITE_X-.5f)
                                    val pulse=DockAttention.pulse(otherPhase,otherMotion.value)
                                    scaleX=1f+.06f*pulse;scaleY=scaleX
                                })
                                else Box(Modifier.size((tiny*.43f).coerceAtLeast(2.dp)).background(otherColor,CircleShape))
                                if(otherPhase!=Phase.IDLE)Box(Modifier.align(Alignment.BottomEnd).size((tiny*.29f).coerceAtLeast(6.dp)).background(otherColor,CircleShape).border(1.dp,Color(0xFF151A20),CircleShape))
                                if(task!=null)DockLoopBadge(task,Modifier.align(Alignment.TopStart).size((tiny*.38f).coerceAtLeast(10.dp)))
                                DockAgentDots(dots,Modifier.matchParentSize())
                            }
                        }
                    }
                    val phase=windows[current.id]?.dockPhase()?:current.phase
                    val (color,motion)=key(current.id){dockMotion(current)}
                    val badge=(main*.28f).coerceIn(14.dp,32.dp)
                    val task=windows[current.id]?.dockTask()
                    val dots=dockAgentDots(current)
                    val description=miniTitle(current.title)+" · "+miniPhaseText(phase)+(task?.let{" · Smart Loop: "+runStatus(it)}?:"")+dots.joinToString(""){(alias,state)->" · "+alias+" "+agentStatusText(state)}
                    val position=geometry.icons.first()
                    Box(Modifier.absoluteOffset(x=with(density){position.left.toDp()},y=with(density){position.top.toDp()}).size(main).semantics{contentDescription=description}){
                        DockAura(phase,color,motion,Modifier.matchParentSize(),true,task,clock,current.phase)
                        SiteMark(current,Modifier.align(Alignment.Center).size(main*(if(dots.isEmpty())DockGeometry.MAIN_ICON_RATIO else AgentDotLayout.SITE_SIZE)).graphicsLayer{
                            translationX=if(dots.isEmpty())0f else main.toPx()*(AgentDotLayout.SITE_X-.5f)
                            val pulse=DockAttention.pulse(phase,motion.value)
                            scaleX=1f+.065f*pulse;scaleY=scaleX
                        })
                        if(task!=null)DockLoopBadge(task,Modifier.align(Alignment.TopStart).size(badge))
                        DockAgentDots(dots,Modifier.matchParentSize())
                        // Normal chat completion is always green and round.
                        // Automation completion is a separate square badge.
                        if(phase!=Phase.IDLE)Box(Modifier.align(Alignment.BottomEnd).size(badge)
                            .background(color,CircleShape).border(1.dp,Color(0xFF151A20),CircleShape),
                            contentAlignment=Alignment.Center){
                            Canvas(Modifier.fillMaxSize(.58f)){
                                val w=size.width;val h=size.height
                                val ink=Color(0xFF10151D)
                                val stroke=(size.minDimension*.13f).coerceAtLeast(1f)
                                fun line(x1:Float,y1:Float,x2:Float,y2:Float)=drawLine(ink,
                                    Offset(w*x1,h*y1),Offset(w*x2,h*y2),stroke,StrokeCap.Round)
                                when(phase){
                                    Phase.BUSY->for(x in listOf(.18f,.5f,.82f))drawCircle(ink,radius=w*.10f,center=Offset(w*x,h*.5f))
                                    Phase.READY->{line(.12f,.52f,.40f,.80f);line(.40f,.80f,.90f,.20f)}
                                    Phase.ACTION->{line(.5f,.08f,.5f,.58f);drawCircle(ink,w*.09f,Offset(w*.5f,h*.85f))}
                                    Phase.ERROR->{line(.18f,.18f,.82f,.82f);line(.82f,.18f,.18f,.82f)}
                                    Phase.UNKNOWN->{drawCircle(ink,w*.29f,style=Stroke(stroke));drawCircle(ink,w*.07f)}
                                    Phase.IDLE->Unit
                                }
                            }
                        }
                    }
                }
            }
        }
        // Uses the existing scrollable agent strip. No overlay, new toolbar
        // row, change to dock geometry or extra WebView polling.
        private fun visualAgentStage(group:OrchestratorSession?,worker:OrchestratorWorker?=null):AgentVisualStage{
            if(group==null)return AgentVisualStage.IDLE
            val groupWork=if(worker==null)group.stage?.workers?.map{it.state}?.let{states->
                when{
                    states.any{it==AgentWork.BLOCKED}->AgentWork.BLOCKED
                    states.any{it==AgentWork.OPENING||it==AgentWork.HANDSHAKE}->AgentWork.OPENING
                    states.any{it==AgentWork.WORKING}->AgentWork.WORKING
                    states.isNotEmpty()&&states.all{it==AgentWork.DONE}->AgentWork.DONE
                    else->null
                }
            }else null
            return agentVisualStage(s.phase,worker?.state,groupWork,online=teamOnline,
                issue=agentSendFailed,uncertain=teamSendUncertain,sending=quickSending,sendStep=teamSendDiagnostic,
                verifying=agentScanSettling||agentReplyReading)
        }
        private fun visualStageColor(stage:AgentVisualStage)=when(stage){
            AgentVisualStage.DONE->Color(0xFF72E4CE)
            AgentVisualStage.BLOCKED,AgentVisualStage.ERROR,AgentVisualStage.UNCERTAIN->Color(0xFFFF7585)
            AgentVisualStage.QUEUED,AgentVisualStage.WAITING,AgentVisualStage.OFFLINE,AgentVisualStage.BUTTON->Color(0xFFFFC477)
            AgentVisualStage.IDLE,AgentVisualStage.STOPPED->Muted
            else->Color(0xFFC4A5FF)
        }
        @Composable private fun AgentStripLabel(title:String,stage:AgentVisualStage,size:Int=10){
            val tint=visualStageColor(stage)
            val label=tr(stage.trLabel,stage.enLabel)
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(4.dp)){
                if(stage.moving)CircularProgressIndicator(modifier=Modifier.size(10.dp),color=tint,strokeWidth=1.5.dp)
                else if(stage!=AgentVisualStage.IDLE)Box(Modifier.size(6.dp).background(tint,CircleShape))
                Text(title+if(label.isBlank())"" else " · "+label,color=if(stage==AgentVisualStage.IDLE)Color(0xFFE8E5F0) else tint,fontSize=size.sp,maxLines=1)
            }
        }
        @Composable private fun Toolbar(){
            var address by remember{mutableStateOf("")}
            var editing by remember{mutableStateOf(false)}
            SideEffect{toolbarEditing=editing||nativeOpen}
            val requester=remember{FocusRequester()}
            val keyboardController=LocalSoftwareKeyboardController.current
            LaunchedEffect(menuAddressRequest){if(menuAddressRequest){menuAddressRequest=false;address=s.url;editing=true}}
            LaunchedEffect(s.mode){if(s.mode==Mode.MINI)editing=false}
            LaunchedEffect(s.url,nativeEnabled){if(!nativeEnabled||!NativeChatInput.allowed(s.url))closeNativeComposer()}
            val go={
                if(address.isNotBlank()){
                    editing=false;keyboardController?.hide()
                    web.loadUrl(normalizeUrl(address));web.requestFocus()
                }
            }
            BoxWithConstraints(Modifier.fillMaxWidth().background(Panel)){
                val toolbarWidthDp=maxWidth.value.toInt()
                Column(Modifier.fillMaxWidth()){
                    Box(Modifier.fillMaxWidth().height(2.dp)){
                        if(s.progress in 1..99)LinearProgressIndicator(progress={s.progress/100f},modifier=Modifier.fillMaxSize())
                        else HorizontalDivider(color=Accent.copy(alpha=.16f))
                    }
                    val groupId=groupRoot(s)
                    val group=orchestrators[groupId]
                    val children=agentGroupMembers(groupId,BrowserState.sessions.toList())
                    val rootStage=windows[groupId]?.visualAgentStage(group)?:AgentVisualStage.IDLE
                    if((children.isNotEmpty()||group!=null)&&!nativeOpen&&!editing&&s.mode!=Mode.MINI){
                        DisposableEffect(Unit){onDispose{agentStripBounds=null}}
                        Row(Modifier.fillMaxWidth()
                            .onGloballyPositioned{agentStripBounds=it.boundsInRoot()}
                            .horizontalScroll(rememberScrollState()).padding(horizontal=4.dp),verticalAlignment=Alignment.CenterVertically){
                            Box(Modifier.height(CompactToolbar.AGENT_HEIGHT.dp).clip(RoundedCornerShape(8.dp))
                                .clickable(onClickLabel=tr("Ana sohbet","Coordinator chat")){selectWindow(groupId)}.padding(horizontal=6.dp),
                                contentAlignment=Alignment.Center){
                                AgentStripLabel((if(groupId==s.id)"● " else "")+"0",rootStage,11)
                            }
                            if(group!=null)Box(Modifier.size(32.dp,CompactToolbar.AGENT_HEIGHT.dp)
                                .clickable(onClickLabel=tr("Orkestratörü durdur","Stop orchestrator")){windows[groupId]?.let{toggleOrchestrator(it)}},
                                contentAlignment=Alignment.Center){Text("■",color=Color(0xFFFF7585),fontSize=12.sp)}
                            children.forEach{child->
                                val w=group?.stage?.worker(child.id)
                                val stage=if(w==null)AgentVisualStage.STOPPED else windows[child.id]?.visualAgentStage(group,w)?:agentWorkVisual(w.state)
                                RecoverableAgentTab(child,stage)
                            }
                            group?.stage?.workers?.filter{it.tab.isEmpty()&&!it.state.terminal()}?.forEach{w->
                                Box(Modifier.padding(horizontal=5.dp)){AgentStripLabel(w.assignment.slot,agentWorkVisual(w.state))}
                            }
                        }
                        val blocked=group?.stage?.worker(s.id)?.takeIf{it.state==AgentWork.BLOCKED}
                        if(blocked!=null)Text(blocked.note.take(180)+" · "+teamSendDiagnostic,fontSize=10.sp,maxLines=2,overflow=TextOverflow.Ellipsis,color=Color(0xFFFF7585),modifier=Modifier.padding(horizontal=8.dp,vertical=2.dp))
                    }
                    val loop=SmartLoops.visibleRun(s)
                    val writeAvailable=nativeEnabled&&NativeChatInput.allowed(s.url)
                    val actions=CompactToolbar.actions(s.mode,writeAvailable,loop!=null,toolbarWidthDp)
                    if(nativeOpen&&writeAvailable&&!managerOpen&&s.mode!=Mode.MINI){
                        NativeComposer()
                    }else if(editing){
                        // Address is only visible on explicit request, never in normal chrome.
                        Row(Modifier.fillMaxWidth().height(CompactToolbar.HEIGHT.dp).padding(horizontal=6.dp),verticalAlignment=Alignment.CenterVertically){
                            BasicTextField(value=address,onValueChange={address=it},singleLine=true,
                                modifier=Modifier.weight(1f).focusRequester(requester).background(Ink,RoundedCornerShape(10.dp)).padding(10.dp),
                                textStyle=MaterialTheme.typography.bodySmall.copy(color=Color.White),cursorBrush=SolidColor(Accent),
                                keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(imeAction=androidx.compose.ui.text.input.ImeAction.Go),
                                keyboardActions=androidx.compose.foundation.text.KeyboardActions(onGo={go()}))
                            TextButton(onClick=go,enabled=address.isNotBlank(),contentPadding=PaddingValues(horizontal=8.dp)){Text(tr("Git","Go"))}
                            TextButton(onClick={editing=false;keyboardController?.hide();web.requestFocus()},contentPadding=PaddingValues(horizontal=6.dp)){Text(tr("İptal","Cancel"),fontSize=11.sp)}
                        }
                        LaunchedEffect(Unit){requester.requestFocus();keyboardController?.show()}
                    }else Row(Modifier.fillMaxWidth().height(CompactToolbar.HEIGHT.dp),verticalAlignment=Alignment.CenterVertically){
                        for(action in actions){
                            if(action==ChromeAction.MENU){
                                Box(Modifier.weight(1f),contentAlignment=Alignment.Center){
                                    ChromeButton(action,Modifier.fillMaxWidth(),active=managerOpen&&managerTab==4,badge=if(loop!=null&&ChromeAction.TASK !in actions)loopCountLabel(loop) else null,statusColor=if(loop!=null&&ChromeAction.TASK !in actions)loopColor(loop.status) else null){
                                        if(managerOpen&&managerTab==4)showManager(false)
                                        else{menuSection=BrowserMenuSection.MAIN;showManager(true,4)}
                                    }
                                }
                            }else ChromeButton(action,Modifier.weight(1f),active=action==ChromeAction.WRITE&&nativeDraft.text.isNotBlank(),badge=if(action==ChromeAction.TASK)loop?.let{loopCountLabel(it)} else null,statusColor=if(action==ChromeAction.TASK)loop?.let{loopColor(it.status)} else null,taskStatus=if(action==ChromeAction.TASK)loop?.status else null){
                                when(action){
                                    ChromeAction.WRITE->{editing=false;openNativeComposer()}
                                    ChromeAction.TASK->showManager(true,3)
                                    ChromeAction.BACK->if(web.canGoBack())web.goBack()
                                    ChromeAction.SESSIONS->showManager(true,0)
                                    ChromeAction.MINIMIZE->change(Mode.MINI)
                                    ChromeAction.EXPAND,ChromeAction.FLOAT->change(if(s.mode==Mode.FULL)Mode.FLOAT else Mode.FULL)
                                    else->Unit
                                }
                            }
                        }
                    }
                }
            }
        }
        @Composable private fun BrowserMenu(){
            val section=menuSection
            val chat=chatHost(Uri.parse(web.url?:s.url).host)
            val loop=SmartLoops.visibleRun(s)
            var more by remember{mutableStateOf(false)}
            val close={showManager(false)}
            val title=if(section==BrowserMenuSection.REOPEN)tr("WebView'i yeniden aç","Reopen WebView")else tr("Menü","Menu")
            BoxWithConstraints(Modifier.fillMaxSize()){
                val maxMenuHeight=BrowserMenuLayout.height(maxHeight.value.toInt()).dp
                val menuWidth=BrowserMenuLayout.width(maxWidth.value.toInt()).dp
                Box(Modifier.matchParentSize().background(Color.Black.copy(alpha=.32f)).clickable(onClickLabel=tr("Menüyü kapat","Close menu")){close()})
                Surface(color=Panel,shape=RoundedCornerShape(13.dp),modifier=Modifier.align(Alignment.BottomEnd)
                    .padding(6.dp).width(menuWidth).heightIn(max=maxMenuHeight)){
                    Column(Modifier.fillMaxWidth().padding(8.dp)){
                        key(section){
                            Column(Modifier.weight(1f,fill=false).fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(5.dp)){
                                if(section==BrowserMenuSection.REOPEN){
                                    Text(title,color=Color.White,fontSize=15.sp,fontWeight=FontWeight.SemiBold,modifier=Modifier.padding(4.dp))
                                    Text(tr("Adres ve hesap korunur. Gönderilmemiş taslaklar, üretim ve indirme kesilebilir.","URL and sign-in are retained. Unsent drafts, generation and downloads may be interrupted."),fontSize=12.sp,color=Muted,modifier=Modifier.padding(6.dp))
                                    MenuTiles(tr("Vazgeç","Cancel"),{menuSection=BrowserMenuSection.MAIN},tr("Yeniden aç","Reopen"),{close();replaceWebView()})
                                }else{
                                    if(chat){
                                        val eligible=s.agentParent.isBlank()&&AgentProject.fromChat(s.url)!=null
                                        val active=orchestratorFor(s)!=null
                                        val actions=mutableListOf<@Composable ()->Unit>()
                                        if(eligible)actions.add({
                                            MenuQuickAction(MenuIcon.ORCHESTRA,tr("Orkestratör","Orchestrator"),
                                                tint=if(active)Color(0xFF79DCC1)else Accent,active=active,onClick={close();toggleOrchestrator(this@BrowserWindow)})
                                        })
                                        actions.add({
                                            MenuQuickAction(MenuIcon.LOOP,"Smart Loop",detail=loop?.let{loopGlyph(it.status)+" "+loopCountLabel(it)},
                                                tint=loop?.let{loopColor(it.status)}?:Accent,onClick={showManager(true,3)})
                                        })
                                        actions.add({MenuQuickAction(MenuIcon.COMPACT,"Compact",onClick={close();openChatCompact()})})
                                        actions.add({MenuQuickAction(MenuIcon.HOOK,"Prompt",onClick={openPromptHooks()})})
                                        MenuActionGrid(actions)
                                        orchestratorRecoveryMessage(s)?.let{message->
                                            MenuRow("İletilemeyen mesajı kopyala",onClick={
                                                val cm=overlayContext.getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                                // Re-check at the actual tap: an automatic notice
                                                // may have started while the menu was open.
                                                if(orchestratorRecoveryMessage(s)!=message){
                                                    close()
                                                    orchestratorError(this@BrowserWindow,"Gönderim durumu değişti; sohbeti kontrol et.")
                                                }else{
                                                    if(s.id==orchestratorRoot(s)){
                                                        val context=orchestratorFor(s)
                                                        val stage=context?.stage
                                                        if(context!=null&&stage!=null&&stage.canNotify())
                                                            orchestrators[s.id]=context.copy(stage=stage.copy(notice=OutboxState.DROPPED))
                                                    }
                                                    cm.setPrimaryClip(android.content.ClipData.newPlainText("Görev mesajı",message));close()
                                                }
                                            },detail="Sohbeti kontrol et; otomatik tekrar yok")
                                        }
                                        if(contextTransfer.available(SystemClock.elapsedRealtime())!=null)MenuRow(tr("Bağlamı yapıştır","Paste context"),onClick={close();pasteChatContext()})
                                    }
                                    MenuPair({
                                        MenuSlimAction(MenuIcon.ADDRESS,tr("Adres","Address"),onClick={close();menuAddressRequest=true})
                                    },{
                                        MenuSlimAction(MenuIcon.DOWNLOAD,ui("İndirmeler"),onClick={close();showDownloads()})
                                    })
                                    Row(Modifier.fillMaxWidth().background(Ink,RoundedCornerShape(8.dp)).padding(horizontal=3.dp),verticalAlignment=Alignment.CenterVertically){
                                        TextButton(onClick={setPageZoom(s.zoom-10)},enabled=s.zoom>PageZoom.MIN,modifier=Modifier.width(44.dp),contentPadding=PaddingValues(0.dp)){Text("−",fontSize=21.sp)}
                                        Column(Modifier.weight(1f).clickable(onClickLabel=tr("Sayfa ölçeğini sıfırla","Reset page zoom")){setPageZoom(100)},horizontalAlignment=Alignment.CenterHorizontally){
                                            Text(s.zoom.toString()+"%",fontSize=16.sp,fontWeight=FontWeight.SemiBold)
                                            Text(tr("Ölçek · Sıfırla","Zoom · Reset"),fontSize=10.sp,color=Muted)
                                        }
                                        TextButton(onClick={setPageZoom(s.zoom+10)},enabled=s.zoom<PageZoom.MAX,modifier=Modifier.width(44.dp),contentPadding=PaddingValues(0.dp)){Text("+",fontSize=21.sp)}
                                    }
                                    HorizontalDivider(color=Ink)
                                    MenuRow(if(more)tr("Diğer işlemleri gizle","Hide more actions")else tr("Diğer işlemler","More actions"),onClick={more=!more},color=Accent,arrow=!more)
                                    if(more){
                                        if(chat){
                                            MenuRow(tr("Tanıla","Diagnostics"),onClick={close();exportGroupDiagnostics(this@BrowserWindow)},
                                                detail=tr("JSON · son 2 mesaj; paylaşmadan kontrol et","JSON · last 2 messages; review before sharing"))
                                        }
                                        MenuHeading(tr("Sayfa","Page"))
                                        MenuRow(tr("İleri","Forward"),enabled=web.canGoForward(),onClick={close();if(web.canGoForward())web.goForward()})
                                                                            val favorite=PageLibrary.favorites.any{it.url==s.url}
                                    MenuPair({
                                        MenuRow(if(favorite)tr("Favoriden çıkar","Remove favorite")else tr("Favoriye ekle","Add favorite"),enabled=LibraryPolicy.recordable(s.url),onClick={close();PageLibrary.toggleFavorite(this@BrowserService,s.url,s.title)})
                                    },{
                                        MenuRow(if(archiveSaving)tr("Kaydediliyor…","Saving…")else tr("Çevrimdışı kaydet","Save offline"),enabled=!archiveSaving&&LibraryPolicy.recordable(s.url),onClick={close();saveCurrentPage()})
                                    })
                                    MenuPair({
                                        MenuRow(tr("Sayfa kitaplığı","Page library"),onClick={showManager(true,2)})
                                    },{
                                        MenuRow(tr("Harici tarayıcı","External browser"),onClick={close();openExternal(s.url)})
                                    })
                                    MenuPair({
                                        MenuRow(tr("Masaüstü görünümü","Desktop site"),detail=if(s.desktop)tr("Açık","On")else tr("Kapalı","Off"),onClick={close();s.desktop=!s.desktop;applyDesktop(web);web.reload();BrowserState.store(this@BrowserService)})
                                    },{
                                        MenuRow(if(rendererUnresponsive)tr("WebView yanıt vermiyor","WebView not responding")else tr("WebView'i yeniden aç","Reopen WebView"),onClick={menuSection=BrowserMenuSection.REOPEN},color=if(rendererUnresponsive)Color(0xFFFF8189)else Color.White)
                                    })
                                        MenuHeading(tr("Çalışma alanı","Workspace"))
                                        MenuPair({
                                            MenuRow(ui("Ana sayfa"),onClick={close();change(Mode.MINI);startActivity(Intent(this@BrowserService,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))})
                                        },{
                                            MenuRow(ui("Oturumlar"),onClick={showManager(true,0)})
                                        })
                                        MenuRow(tr("Medya / ekler","Media / attachments"),onClick={close();change(Mode.MINI);MediaHistory.open(this@BrowserService)})
                                    }
                                    HorizontalDivider(color=Ink)
                                    // Right to left: refresh, new tab, close window, exit app, settings.
                                    MenuUtilityStrip(listOf(
                                        {MenuIconAction(MenuIcon.REFRESH,tr("Yenile","Refresh")){
                                            if(rendererUnresponsive)menuSection=BrowserMenuSection.REOPEN else{close();if(s.error.isNotEmpty())web.loadUrl(normalizeUrl(s.url))else web.reload()}
                                        }},
                                        {MenuIconAction(MenuIcon.NEW_TAB,tr("Yeni sekme","New tab")){close();change(Mode.MINI);showSessionChooser(true)}},
                                        {MenuIconAction(MenuIcon.CLOSE_TAB,tr("Pencereyi kapat","Close window"),Color(0xFFFFA0A7)){close();remove(this@BrowserWindow)}},
                                        {MenuIconAction(MenuIcon.EXIT,tr("Uygulamayı kapat","Exit app"),Color(0xFFFFA0A7)){close();saveAndCloseApplication()}},
                                        {MenuIconAction(MenuIcon.SETTINGS,ui("Ayarlar")){showManager(true,1)}}
                                    ))
                                }
                            }
                        }
                        HorizontalDivider(color=Ink)
                        Row(Modifier.fillMaxWidth().height(40.dp),verticalAlignment=Alignment.CenterVertically){
                            Text(tr("Menü","Menu"),fontSize=12.sp,color=Muted,modifier=Modifier.weight(1f).padding(start=4.dp))
                            Box(Modifier.width(56.dp).fillMaxHeight().clip(RoundedCornerShape(9.dp))
                                .background(Ink).clickable(onClickLabel=tr("Menüyü kapat","Close menu"),onClick=close)
                                .semantics{contentDescription=tr("Menüyü kapat","Close menu")},contentAlignment=Alignment.Center){
                                Text("×",fontSize=26.sp,color=Accent)
                            }
                        }
                    }
                }
            }
        }
        @Composable private fun MenuActionGrid(actions:List<@Composable ()->Unit>){
            BoxWithConstraints(Modifier.fillMaxWidth()){
                val gap=BrowserMenuLayout.stripGap(maxWidth.value.toInt(),actions.size,80,5).dp
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(gap)){
                    actions.forEach{action->Box(Modifier.weight(1f)){action()}}
                }
            }
        }
        @Composable private fun MenuUtilityStrip(actions:List<@Composable ()->Unit>){
            BoxWithConstraints(Modifier.fillMaxWidth(),contentAlignment=Alignment.CenterEnd){
                val stripWidth=minOf(maxWidth,BrowserMenuLayout.utilityWidth(actions.size).dp)
                val gap=BrowserMenuLayout.stripGap(stripWidth.value.toInt(),actions.size,48,4).dp
                Row(Modifier.width(stripWidth),horizontalArrangement=Arrangement.spacedBy(gap)){
                    actions.asReversed().forEach{action->Box(Modifier.weight(1f)){action()}}
                }
            }
        }
        @Composable private fun MenuIconAction(icon:MenuIcon,label:String,tint:Color=Accent,onClick:()->Unit){
            Box(Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(9.dp)).background(Ink)
                .clickable(onClickLabel=label,onClick=onClick).semantics{contentDescription=label},
                contentAlignment=Alignment.Center){MenuGlyph(icon,tint)}
        }
        @Composable private fun MenuQuickAction(icon:MenuIcon,label:String,detail:String?=null,tint:Color=Accent,active:Boolean=false,onClick:()->Unit){
            val background=if(active)PrimaryFill.copy(alpha=.26f)else Ink
            BoxWithConstraints(Modifier.fillMaxWidth()){
                val cellWidth=maxWidth.value
                if(cellWidth>=140){
                    Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clip(RoundedCornerShape(10.dp)).background(background)
                        .clickable(onClickLabel=label,onClick=onClick).padding(horizontal=8.dp,vertical=5.dp),
                        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)){
                        MenuGlyph(icon,tint)
                        Column(Modifier.weight(1f)){
                            Text(label,color=Color.White,fontSize=11.sp,fontWeight=FontWeight.Medium,maxLines=2,overflow=TextOverflow.Ellipsis)
                            if(detail!=null)Text(detail,color=tint,fontSize=10.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                        }
                    }
                }else{
                    Column(Modifier.fillMaxWidth().heightIn(min=70.dp)
                        .clip(RoundedCornerShape(10.dp)).background(background)
                        .clickable(onClickLabel=label,onClick=onClick).padding(horizontal=if(cellWidth<65)1.dp else 3.dp,vertical=6.dp),
                        horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
                        MenuGlyph(icon,tint)
                        Spacer(Modifier.height(4.dp))
                        val available=cellWidth/LocalDensity.current.fontScale.coerceAtLeast(1f)
                        val shortLabel=when(icon){
                            MenuIcon.ORCHESTRA->if(available<72)tr("Ork.","Orch.")else label
                            MenuIcon.LOOP->if(available<65)"Loop" else label
                            MenuIcon.COMPACT->if(available<48)"Comp." else label
                            MenuIcon.HOOK->if(available<42)"Pr." else label
                            else->label
                        }
                        Text(shortLabel,color=Color.White,fontSize=if(cellWidth<65)10.sp else 11.sp,fontWeight=FontWeight.Medium,textAlign=TextAlign.Center,maxLines=2,overflow=TextOverflow.Ellipsis)
                        if(detail!=null)Text(detail,color=tint,fontSize=10.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                    }
                }
            }
        }
        @Composable private fun MenuSlimAction(icon:MenuIcon,label:String,onClick:()->Unit){
            Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clip(RoundedCornerShape(9.dp)).background(Ink)
                .clickable(onClickLabel=label,onClick=onClick).padding(horizontal=7.dp,vertical=4.dp),
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
                MenuGlyph(icon,Accent)
                Text(label,color=Color.White,fontSize=11.sp,maxLines=2,overflow=TextOverflow.Ellipsis,modifier=Modifier.weight(1f))
            }
        }
        @Composable private fun MenuGlyph(icon:MenuIcon,tint:Color){
            Canvas(Modifier.size(21.dp)){
                val u=size.minDimension/24f
                val sw=1.8f*u
                fun line(x:Float,y:Float,a:Float,b:Float)=drawLine(tint,Offset(x*u,y*u),Offset(a*u,b*u),sw,StrokeCap.Round)
                fun circle(x:Float,y:Float,r:Float)=drawCircle(tint,r*u,Offset(x*u,y*u),style=Stroke(sw))
                fun rect(x:Float,y:Float,w:Float,h:Float)=drawRoundRect(tint,Offset(x*u,y*u),Size(w*u,h*u),CornerRadius(2*u,2*u),style=Stroke(sw))
                when(icon){
                    MenuIcon.ORCHESTRA->{rect(9f,2f,6f,5f);line(12f,7f,12f,12f);line(4f,12f,20f,12f);for(x in listOf(4f,12f,20f)){line(x,12f,x,16f);rect(x-3f,16f,6f,5f)}}
                    MenuIcon.LOOP->{drawArc(tint,35f,270f,false,Offset(3*u,3*u),Size(18*u,18*u),style=Stroke(sw,cap=StrokeCap.Round));line(16f,2f,20f,5f);line(20f,5f,20f,1f);line(10f,9f,15f,12f);line(15f,12f,10f,15f);line(10f,15f,10f,9f)}
                    MenuIcon.COMPACT->{rect(4f,3f,16f,18f);line(8f,8f,16f,8f);line(8f,12f,16f,12f);line(8f,16f,13f,16f)}
                    MenuIcon.HOOK->{line(12f,3f,12f,21f);line(3f,12f,21f,12f);line(6f,6f,18f,18f);line(6f,18f,18f,6f);circle(12f,12f,3f)}
                    MenuIcon.NEW_TAB->{rect(3f,4f,18f,16f);line(12f,8f,12f,16f);line(8f,12f,16f,12f)}
                    MenuIcon.ADDRESS->{circle(9f,9f,5f);line(13f,13f,21f,21f)}
                    MenuIcon.REFRESH->{drawArc(tint,25f,295f,false,Offset(3*u,3*u),Size(18*u,18*u),style=Stroke(sw,cap=StrokeCap.Round));line(20f,4f,20f,10f);line(20f,10f,14f,10f)}
                    MenuIcon.DOWNLOAD->{line(12f,3f,12f,15f);line(7f,10f,12f,15f);line(12f,15f,17f,10f);line(4f,17f,4f,21f);line(4f,21f,20f,21f);line(20f,21f,20f,17f)}
                    MenuIcon.SETTINGS->{circle(12f,12f,4f);circle(12f,12f,8f);for(i in 0..7){val a=i*Math.PI/4;val x=kotlin.math.cos(a).toFloat();val y=kotlin.math.sin(a).toFloat();line(12+8*x,12+8*y,12+11*x,12+11*y)}}
                    MenuIcon.CLOSE_TAB->{rect(3f,4f,18f,16f);line(8f,8f,16f,16f);line(16f,8f,8f,16f)}
                    MenuIcon.EXIT->{drawArc(tint,-48f,276f,false,Offset(3*u,4*u),Size(18*u,18*u),style=Stroke(sw,cap=StrokeCap.Round));line(12f,2f,12f,12f)}
                }
            }
        }
        @Composable private fun MenuHeading(title:String){
            Text(title,color=Muted,fontSize=11.sp,fontWeight=FontWeight.SemiBold,modifier=Modifier.padding(start=3.dp,top=5.dp,bottom=1.dp))
        }
        @Composable private fun MenuPair(left:@Composable ()->Unit,right:@Composable ()->Unit){
            BoxWithConstraints(Modifier.fillMaxWidth()){
                if(BrowserMenuLayout.useColumns(maxWidth.value.toInt())){
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)){
                        Box(Modifier.weight(1f)){left()}
                        Box(Modifier.weight(1f)){right()}
                    }
                }else{
                    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(4.dp)){left();right()}
                }
            }
        }
        @OptIn(ExperimentalFoundationApi::class)
        @Composable private fun RecoverableAgentTab(child:Session,stage:AgentVisualStage){
            var recovery by remember(child.id){mutableStateOf<ManualOrchestratorRecovery?>(null)}
            val label=(if(child.id==s.id)"● " else "")+child.agentAlias
            Box{
                Box(Modifier.defaultMinSize(minWidth=54.dp,minHeight=CompactToolbar.AGENT_HEIGHT.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .combinedClickable(onClick={selectWindow(child.id)},onLongClick={
                        val ticket=windows[child.id]?.manualRecoveryTicket()
                        if(ticket!=null)recovery=ticket
                        else Toast.makeText(this@BrowserService,tr("Bu sekmede kurtarılabilir görev yok.","No recoverable task in this tab."),Toast.LENGTH_SHORT).show()
                    },onLongClickLabel=tr("Gönderim kurtarma","Send recovery"))
                    .padding(horizontal=5.dp),contentAlignment=Alignment.Center){
                    AgentStripLabel(label,stage)
                }
                val ticket=recovery
                DropdownMenu(expanded=ticket!=null,onDismissRequest={recovery=null}){
                    Text(child.agentAlias+" · "+tr("Gönderim kurtarma","Send recovery"),modifier=Modifier.padding(horizontal=12.dp,vertical=6.dp),fontSize=13.sp,fontWeight=FontWeight.SemiBold)
                    Text(tr("Doğru görevin ulaştığını gördüysen onayla. Tekrar gönderilmez; tamamlandı sayılmaz.","Confirm only if the correct task arrived. No resend; not marked done."),
                        modifier=Modifier.widthIn(max=250.dp).padding(horizontal=12.dp,vertical=6.dp),fontSize=12.sp,color=Muted)
                    DropdownMenuItem(text={Text(tr("Görev mesajı ulaştı","Assignment received"))},onClick={
                        recovery=null
                        ticket?.let{windows[it.tab]?.recoverStarted(it)}
                    })
                    DropdownMenuItem(text={Text(tr("Görev tamamlandı (Loop durur)","Task complete (stop Loop)"))},
                        enabled=ticket?.let{windows[it.tab]?.s?.phase==Phase.READY&&SmartLoops.runs[it.tab]?.pending!=true}==true,
                        onClick={
                            recovery=null
                            ticket?.let{windows[it.tab]?.recoverStarted(it,true)}
                        })
                    DropdownMenuItem(text={Text(tr("İptal","Cancel"))},onClick={recovery=null})
                }
            }
        }
        @Composable private fun MenuRow(title:String,onClick:()->Unit,detail:String?=null,arrow:Boolean=false,color:Color=Color.White,enabled:Boolean=true){
            Row(Modifier.fillMaxWidth().background(Ink,RoundedCornerShape(8.dp)).clickable(enabled=enabled,onClick=onClick)
                .heightIn(min=44.dp).padding(horizontal=10.dp,vertical=5.dp),verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){
                    Text(title,color=if(enabled)color else Muted.copy(alpha=.6f),fontSize=13.sp,fontWeight=FontWeight.Medium,maxLines=2,overflow=TextOverflow.Ellipsis)
                    if(detail!=null)Text(detail,color=Muted,fontSize=11.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                }
                if(arrow)Text("›",color=Accent,fontSize=20.sp,modifier=Modifier.padding(start=4.dp))
            }
        }
        @Composable private fun MenuTiles(left:String,onLeft:()->Unit,right:String,onRight:()->Unit,rightEnabled:Boolean=true){
            MenuPair({
                MenuRow(left,onClick=onLeft,color=Accent)
            },{
                MenuRow(right,onClick=onRight,color=Accent,enabled=rightEnabled)
            })
        }
        @Composable private fun ChromeButton(action:ChromeAction,modifier:Modifier,active:Boolean=false,badge:String?=null,statusColor:Color?=null,taskStatus:LoopStatus?=null,onClick:()->Unit){
            val shape=RoundedCornerShape(10.dp)
            val description=ui(action.label)+(badge?.let{" · "+it}.orEmpty())
            val base=modifier.fillMaxHeight().padding(horizontal=1.dp,vertical=2.dp).clip(shape)
                .background(if(active)PrimaryFill else Color.Transparent)
                .clickable(onClickLabel=ui(action.label),onClick=onClick).semantics{contentDescription=description}
            BoxWithConstraints(base,contentAlignment=Alignment.Center){
                val tint=statusColor?:if(active)Color.White else Accent
                val iconSize=minOf(maxWidth,22.dp)
                Canvas(Modifier.size(iconSize)){
                    val k=size.minDimension/24f;val sw=1.9f*k
                    fun line(x1:Float,y1:Float,x2:Float,y2:Float)=drawLine(tint,Offset(x1*k,y1*k),Offset(x2*k,y2*k),sw,StrokeCap.Round)
                    fun box(x:Float,y:Float,w:Float,h:Float)=drawRect(tint,Offset(x*k,y*k),androidx.compose.ui.geometry.Size(w*k,h*k),style=Stroke(sw))
                    when(action){
                        ChromeAction.WRITE->{line(5f,19f,8f,12f);line(8f,12f,18f,2f);line(18f,2f,22f,6f);line(22f,6f,12f,16f);line(12f,16f,5f,19f);line(5f,22f,20f,22f)}
                        ChromeAction.TASK->when(taskStatus){
                            LoopStatus.PAUSED->{line(8f,5f,8f,19f);line(16f,5f,16f,19f)}
                            LoopStatus.DONE->{line(4f,12f,10f,18f);line(10f,18f,21f,5f)}
                            LoopStatus.STOPPED->box(5f,5f,14f,14f)
                            else->{line(7f,4f,19f,12f);line(19f,12f,7f,20f);line(7f,20f,7f,4f)}
                        }
                        ChromeAction.BACK->{line(17f,5f,8f,12f);line(8f,12f,17f,19f)}
                        ChromeAction.MINIMIZE->line(5f,17f,19f,17f)
                        ChromeAction.EXPAND->{line(4f,10f,4f,4f);line(4f,4f,10f,4f);line(14f,4f,20f,4f);line(20f,4f,20f,10f);line(20f,14f,20f,20f);line(20f,20f,14f,20f);line(10f,20f,4f,20f);line(4f,20f,4f,14f)}
                        ChromeAction.FLOAT->{box(3f,3f,18f,18f);box(10f,11f,8f,7f)}
                        ChromeAction.SESSIONS->{box(3f,3f,13f,13f);line(8f,21f,21f,21f);line(21f,21f,21f,8f)}
                        ChromeAction.MENU->{for(x in listOf(5f,12f,19f))drawCircle(tint,1.6f*k,Offset(x*k,12f*k))}
                    }
                }
                if(badge!=null)Text(badge,fontSize=8.sp,fontWeight=FontWeight.SemiBold,
                    color=statusColor?:Color.White,maxLines=1,overflow=TextOverflow.Ellipsis,
                    modifier=Modifier.align(Alignment.TopEnd).widthIn(max=22.dp)
                        .background(Ink,RoundedCornerShape(5.dp)).padding(horizontal=2.dp))
            }
        }
        @Composable private fun ManagerPanel(){
            if(managerTab==4){BrowserMenu();return}
            if(managerTab==5){
                val target=s.url
                key(target){PromptHookPanel(overlayContext,target,nativeDraft.text,previewVariables={promptVariables(false)},onApply={node,action->applyPromptNode(node,action,target)},onClose={showManager(false);openNativeComposer()})}
                return
            }
            if(managerTab==3){
                Surface(color=Ink,modifier=Modifier.fillMaxSize()){
                    LoopQuickPanel(overlayContext,listOf(s),s.id, onClose={showManager(false)})
                }
                return
            }
            Surface(color=Ink,modifier=Modifier.fillMaxSize()){
                Column(Modifier.fillMaxSize().padding(12.dp)){
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        Column(Modifier.weight(1f)){
                            Text(tr("Çalışma alanı","Workspace"),fontSize=18.sp,fontWeight=FontWeight.SemiBold)
                            Text(tr("${BrowserState.sessions.size} açık pencere","${BrowserState.sessions.size} open windows"),fontSize=11.sp,color=Muted)
                        }
                        TextButton(onClick={showManager(false)},contentPadding=PaddingValues(horizontal=6.dp)){Text(tr("Kapat","Close"))}
                    }
                    val tab=managerTab
                    if(tab==2)LibraryPanel(this@BrowserService,Modifier.weight(1f),
                        onOpen={showManager(false);openLibraryLink(it)},
                        onArchive={id->showManager(false);change(Mode.MINI);PageLibrary.openArchive(this@BrowserService,id)})
                    else Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(7.dp)){
                        if(tab==0){
                            BrowserState.sessions.toList().forEach{session->
                                Surface(shape=RoundedCornerShape(12.dp),color=Panel){
                                    Row(Modifier.fillMaxWidth().padding(8.dp),verticalAlignment=Alignment.CenterVertically){
                                        Box(Modifier.size(9.dp).background(phaseColor(session.phase),RoundedCornerShape(5.dp)))
                                        Column(Modifier.weight(1f).clickable{selectWindow(session.id)}.padding(8.dp)){
                                            Text(miniTitle(session.title),maxLines=2,overflow=TextOverflow.Ellipsis,fontSize=13.sp)
                                            Text(ui(session.phase.label),color=phaseColor(session.phase),fontSize=11.sp)
                                            SmartLoops.visibleRun(session)?.let{task->Text(loopGlyph(task.status)+" Smart Loop · "+runStatus(task)+" "+loopCountLabel(task),color=loopColor(task.status),fontSize=11.sp,maxLines=1,overflow=TextOverflow.Ellipsis)}
                                        }
                                        if(session.id==s.id)Text(tr("Bu","This"),fontSize=10.sp,color=Accent)
                                        TextButton(onClick={windows[session.id]?.let{remove(it)}}){Text("×")}
                                    }
                                }
                            }
                        }else{
                            val a=AutomationSettings.value
                            AutomationToggle(tr("Dışarı dokununca küçült","Minimize on outside tap"),tr("Kayıtlı mini konumu.","Saved mini position."),a.minimizeOutside){
                                AutomationSettings.save(this@BrowserService,AutomationSettings.value.copy(minimizeOutside=it))
                            }
                            ReplyControls(this@BrowserService)
                            AutomationToggle(tr("Yaz düğmesi","Write button"),tr("Bu penceredeki sohbet araç çubuğunda göster.","Show in this window’s chat toolbar."),nativeEnabled){enabled->
                                nativeEnabled=enabled
                                if(!enabled)closeNativeComposer()
                            }
                            AppearanceControls(this@BrowserService)
                            Text(tr("Mikrofon ve kamera","Microphone and camera"),fontSize=13.sp,color=Accent,modifier=Modifier.padding(8.dp))
                            Text(tr("Siteye özel tek seferlik veya kalıcı izin.","One-time or remembered permission per site."),fontSize=12.sp,color=Color.Gray,modifier=Modifier.padding(horizontal=8.dp))
                            TextButton(onClick={
                                RememberedMedia.clear(this@BrowserService)
                                windows.values.forEach{it.forgetMediaApproval()}
                                Toast.makeText(this@BrowserService,tr("Hatırlanan izinler silindi. Mevcut erişimi durdurmak için sayfayı yenile.","Remembered permissions cleared. Reload to stop current access."),Toast.LENGTH_LONG).show()
                            }){Text(tr("Hatırlanan site izinlerini temizle","Clear remembered site permissions"))}
                            TextButton(onClick={
                                change(Mode.MINI)
                                runCatching{startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))}
                            }){Text(tr("Android uygulama izinleri","Android app permissions"))}
                        }
                    }
                    HorizontalDivider(color=Panel)
                    if(tab==0){
                            Button(onClick={showManager(false);change(Mode.MINI);showSessionChooser(true)},modifier=Modifier.fillMaxWidth()){Text(tr("+ Yeni sekme","+ New tab"))}
                    }
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(4.dp)){
                            FilterChip(selected=tab==0,onClick={managerTab=0},label={Text(ui("Oturumlar"))})
                            FilterChip(selected=tab==1,onClick={managerTab=1},label={Text(ui("Ayarlar"))})
                            FilterChip(selected=tab==2,onClick={managerTab=2},label={Text(tr("Kitaplık","Library"))})
                        }
                    }
                }
            }
        }

    }
}

internal enum class ChromeAction(val label:String){
    BACK("Geri"),SESSIONS("Oturum"),MINIMIZE("Küçült"),EXPAND("Büyüt"),FLOAT("Yüzen"),WRITE("Yaz"),TASK("Görev"),MENU("Menü")
}
internal enum class MenuIcon{ORCHESTRA,LOOP,COMPACT,HOOK,NEW_TAB,ADDRESS,REFRESH,DOWNLOAD,SETTINGS,CLOSE_TAB,EXIT}
internal enum class BrowserMenuSection{MAIN,REOPEN}
internal object BrowserMenuLayout{
    fun useColumns(contentDp:Int)=contentDp>=210
    // Prefer the normal spacing; reduce gutters before compressing cells.
    // The caller distributes all remaining width equally with Row weights.
    fun stripGap(contentDp:Int,count:Int,preferredCell:Int,preferredGap:Int):Int{
        if(count<=1)return 0
        val available=contentDp.coerceAtLeast(0)
        val spare=available-count*preferredCell
        return if(spare>=0)minOf(preferredGap,spare/(count-1))
            else if(available>=count*44+2*(count-1))2
            else if(available>=count*28+(count-1))1 else 0
    }
    fun utilityWidth(count:Int)=if(count<=0)0 else count*48+(count-1)*4
    fun width(windowDp:Int)=(windowDp-12).coerceIn(1,480)
    fun height(windowDp:Int)=(windowDp-12).coerceAtLeast(1)
}
internal object CompactToolbar{
    const val HEIGHT=40
    const val AGENT_HEIGHT=36
    fun actions(mode:Mode,write:Boolean=false,task:Boolean=false,widthDp:Int=400):List<ChromeAction> = buildList{
        add(ChromeAction.BACK)
        if(mode==Mode.FULL)add(ChromeAction.SESSIONS)
        add(if(mode==Mode.FULL)ChromeAction.FLOAT else ChromeAction.EXPAND)
        if(write&&mode!=Mode.MINI)add(ChromeAction.WRITE)
        // Reserve space for task, minimize and menu. Keep minimize next to menu.
        if(task&&mode!=Mode.MINI&&widthDp>=44*(size+3))add(ChromeAction.TASK)
        add(ChromeAction.MINIMIZE)
        add(ChromeAction.MENU)
    }
}

/** Distinguish a toolbar tap from a window drag using stable screen coordinates. */
internal class ToolbarDragGesture(private val downX:Float,private val downY:Float,private val slop:Float){
    var dragging=false
        private set
    private var lastX=downX
    private var lastY=downY
    fun move(x:Float,y:Float):Pair<Float,Float>?{
        if(!dragging){
            val dx=x-downX;val dy=y-downY
            if(dx*dx+dy*dy<=slop*slop)return null
            dragging=true
        }
        val delta=(x-lastX) to (y-lastY)
        lastX=x;lastY=y
        return delta
    }
}
