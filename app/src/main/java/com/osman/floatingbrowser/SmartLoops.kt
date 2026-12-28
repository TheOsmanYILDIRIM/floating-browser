package com.osman.floatingbrowser

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.*
import com.google.re2j.Pattern
import org.json.JSONArray
import org.json.JSONObject
import java.time.OffsetDateTime
import java.util.UUID

internal enum class LoopTrigger { after_reply, interval, once, at }
internal data class LoopSpec(val name:String,val message:String,val trigger:LoopTrigger,
    val delay:Long,val until:String,val maxDuration:Long,val maxRuns:Int,val at:String="",val ask:List<String> = emptyList()){
    val pattern:Pattern?=until.takeIf{it.isNotEmpty()}?.let{Pattern.compile(it,Pattern.MULTILINE)}
    fun json()=JSONObject().put("version",2).put("name",name).put("message",message)
        .put("trigger",trigger.name).put("delay",(delay/1000).toString()+"s").put("until",until)
        .put("max_duration",(maxDuration/1000).toString()+"s").put("max_runs",maxRuns).put("ask",JSONArray(ask))
        .apply{if(trigger==LoopTrigger.at)put("at",at)}
}
internal object LoopSchema{
    val adjustable=listOf("message","delay","until","max_duration","max_runs","at")
    private val keys=setOf("version","name","message","trigger","delay","until","max_duration","max_runs","at","ask")
    fun withOverrides(spec:LoopSpec,values:Map<String,String>):LoopSpec{
        require(values.keys.all{it in spec.ask}){"Field is not adjustable"}
        val json=spec.json()
        values.forEach{(key,value)->json.put(key,if(key=="max_runs")value.toIntOrNull()?:error("Invalid repeat limit") else value)}
        return parse(json.toString())
    }
    fun duration(value:String):Long{
        val match=Regex("^([0-9]{1,6})(s|m|h)$").matchEntire(value.trim())?:error("Duration: 15s, 2m or 2h")
        val unit=when(match.groupValues[2]){"s"->1000L;"m"->60000L;else->3600000L}
        return match.groupValues[1].toLong()*unit
    }
    private fun string(o:JSONObject,key:String):String =
        (o.opt(key) as? String)?:error("Invalid field: "+key)
    private fun integer(o:JSONObject,key:String):Int {
        val n=o.opt(key) as? Number?:error("Invalid integer: "+key)
        val i=n.toInt()
        require(n.toDouble()==i.toDouble()){ "Invalid integer: "+key }
        return i
    }
    fun parse(text:String):LoopSpec{
        require(text.length<=24000){"JSON too long"}
        val o=JSONObject(text)
        require(o.keys().asSequence().all{it in keys}){"Unknown field"}
        val version=integer(o,"version")
        require(version in 1..2){"Unsupported version"}
        require(version==2||!o.has("ask")){"ask requires version 2"}
        val name=string(o,"name").trim();val message=string(o,"message").trim()
        val trigger=LoopTrigger.valueOf(string(o,"trigger"))
        val delay=duration(string(o,"delay"));val until=string(o,"until")
        val maxDuration=duration(string(o,"max_duration"));val maxRuns=integer(o,"max_runs")
        val at=if(trigger==LoopTrigger.at)string(o,"at") else ""
        require(name.length in 1..80&&message.length in 1..4000){"Name 1–80, message 1–4000 characters"}
        require(delay in 5000L..3600000L){"Delay: 5s–1h"}
        require(maxDuration in 5000L..86400000L&&maxRuns in 1..100){"Limits: 5s–24h, 1–100 sends"}
        require(until.length<=256){"Regex: up to 256 characters"}
        require(trigger==LoopTrigger.at||delay<=maxDuration){"Delay exceeds duration"}
        if(trigger==LoopTrigger.at)OffsetDateTime.parse(at)
        else require(!o.has("at")){"at is only allowed with trigger at"}
        val ask=if(o.has("ask")){
            val array=o.optJSONArray("ask")?:error("ask must be an array")
            require(array.length()<=adjustable.size){"Too many adjustable fields"}
            (0 until array.length()).map{i->array.opt(i) as? String?:error("Invalid adjustable field")}
        }else emptyList()
        require(ask.distinct()==ask&&ask.all{it in adjustable&&(it!="at"||trigger==LoopTrigger.at)}){"Invalid adjustable fields"}
        return LoopSpec(name,message,trigger,delay,until,maxDuration,maxRuns,at,ask)
    }
    val aiPrompt="""Create a Floating Browser Smart Loop task from my request. Return one JSON object only, no Markdown. Schema:
{"version":2,"name":"Continue task","message":"Continue from where you left off.","trigger":"after_reply","delay":"15s","until":"^\\[TASK_DONE\\]$","max_duration":"2h","max_runs":30,"ask":["delay","max_duration"]}
trigger: after_reply (wait after each completed reply), interval (minimum delay between confirmed sends), once (one delayed send), at (one send at an ISO-8601 timestamp with offset; add "at":"2026-12-25T14:30:00+03:00"). All modes require a confirmed completed reply in the selected existing chat before sending; no catch-up. delay: 5s–1h, duration: 5s–24h, max_runs: 1–100, name: 1–80 chars, message: 1–4000 chars. until: RE2 regex, max 256 chars, multiline, matched only against the latest completed assistant reply; empty string disables it. No backreferences or lookaround. Prefer a unique explicit completion marker, and instruct the assistant to emit it only when truly done. Do not ask it to bypass confirmations, limits or errors. Use exactly these fields; at only for trigger at. ask lists fields to ask at launch: message, delay, until, max_duration, max_runs, or at (only for trigger at); [] means no questions. Supply valid defaults for every field. Overrides apply only to the run, not the saved template. The user previews and explicitly starts the task; uncertain sends, drafts, approvals and errors pause it. No API access or automatic restart after app exit."""
}
internal enum class LoopStatus{ RUNNING, PAUSED, DONE, STOPPED }
internal fun dockLoopVisible(status:LoopStatus,token:String,seen:String)=
    status !in setOf(LoopStatus.DONE,LoopStatus.STOPPED)||seen!=token+":"+status.name
internal data class LoopRun(val token:String,val spec:LoopSpec,val url:String,val deadline:Long,val due:Long,
    val status:LoopStatus=LoopStatus.RUNNING,val count:Int=0,val seen:Int=-1,val sent:Int=-1,
    val pending:Boolean=false,val note:String="",val agentKey:String="",val agentWaiting:Boolean=false,val waitStarted:Long?=null,
    val agentUserId:String="",val agentUserAnswered:Boolean=false,val expectedUserTurn:String="")

internal fun LoopRun.waitingForUser()=agentKey.isNotEmpty()&&status==LoopStatus.PAUSED&&note=="Agent needs user"
internal fun LoopRun.protocolPaused()=agentKey.isNotEmpty()&&status==LoopStatus.PAUSED&&note in setOf("Agent command missing or invalid","Agent reply truncated")&&!pending
internal fun LoopRun.sendPaused()=agentKey.isNotEmpty()&&status==LoopStatus.PAUSED&&note.startsWith("Agent send paused: ")&&!pending
internal fun LoopRun.recoverablePause()=protocolPaused()||sendPaused()
// A navigation-invalidated or expired run is never resumed automatically.
internal fun LoopRun.obsolete(now:Long)=agentKey.isNotEmpty()&&!pending&&status in setOf(LoopStatus.RUNNING,LoopStatus.PAUSED)&&
    (now>=deadline||status==LoopStatus.PAUSED&&note=="Page changed; verify chat before restarting")
internal fun LoopRun.blocksNewStart(now:Long)=pending||status in setOf(LoopStatus.RUNNING,LoopStatus.PAUSED)&&!obsolete(now)
internal fun loopTeamWakeProof(run:LoopRun?,now:Long,key:String,reply:CompletedReply,wakeStep:Int):Boolean=
    run!=null&&run.agentKey.isNotBlank()&&run.agentKey==key&&run.url==reply.url&&
        !run.pending&&!run.obsolete(now)&&run.status in setOf(LoopStatus.RUNNING,LoopStatus.PAUSED)&&
        run.count>0&&wakeStep==run.count&&reply.revision>run.sent&&
        reply.userMessageId.isNotBlank()&&reply.userMessageId!=run.agentUserId&&!reply.truncated&&
        (run.status==LoopStatus.RUNNING||run.protocolPaused())

internal fun LoopRun.awaitingAgentCommand()=agentKey.isNotEmpty()&&status==LoopStatus.RUNNING&&note in setOf("Agent waiting for setup","Agent waiting for user reply")

/** UI only: fraction of the current verified wait, not of the whole task. */
internal fun LoopRun.haloRemaining(phase:Phase,now:Long):Float?{
    if(status!=LoopStatus.RUNNING||pending||phase!=Phase.READY||seen<0||seen<=sent)return null
    if(agentKey.isNotEmpty()&&!agentWaiting)return null
    val start=waitStarted?:return null
    val span=due-start
    if(span<=0)return 0f
    return ((due-now).toDouble()/span.toDouble()).coerceIn(0.0,1.0).toFloat()
}
internal object AgentLoopProtocol {
    const val MIN_SECONDS=10L
    const val MAX_SECONDS=3600L
    private val command=Regex("^\\[FB_AGENT:([a-f0-9]{32}):([0-9]{1,3}):(WAKE:([0-9]{1,4})|DONE|STOP|NEED_USER)\\]$")
    data class Command(val action:String,val seconds:Long=0)
    fun parse(text:String,key:String,step:Int):Command?{
        if(key.isBlank())return null
        // Only one exact control line; it must be the final nonempty line.
        // Never scan a quoted example, fenced block, or older reply.
        val lines=text.trimEnd().lines()
        if(lines.isEmpty())return null
        val last=lines.last()
        val match=command.matchEntire(last)?:return null
        if(match.groupValues[1]!=key||match.groupValues[2].toIntOrNull()!=step)return null
        if(lines.count{it.startsWith("[FB_AGENT:")}!=1||lines.any{it.startsWith("[FB_START:")||it.startsWith("[FB_TEAM:")||it.startsWith("FB ")})return null
        if(lines.dropLast(1).count{it.trimStart().startsWith("```")||it.trimStart().startsWith("~~~")}%2!=0)return null
        val op=match.groupValues[3]
        if(op.startsWith("WAKE:")){
            val seconds=match.groupValues[4].toLongOrNull()?:return null
            return if(seconds in MIN_SECONDS..MAX_SECONDS)Command("WAKE",seconds)else null
        }
        return Command(op)
    }
    // A new run can only start from a fresh, confirmed user-authorized turn.
    // Use a distinct START line so an old WAKE cannot start a second run.
    fun parseStart(text:String,key:String):Command?{
        val lines=text.trimEnd().lines()
        val last=lines.lastOrNull()?:return null
        val prefix="[FB_START:"+key+":WAKE:"
        if(key.length!=32||!last.startsWith(prefix)||!last.endsWith("]")||lines.count{it.startsWith("[FB_START:") }!=1)return null
        val converted=(lines.dropLast(1)+("[FB_AGENT:"+key+":0:WAKE:"+last.removePrefix(prefix))).joinToString("\n")
        return parse(converted,key,0)?.takeIf{it.action=="WAKE"}
    }
    // Native verifies the current grant or exact wake step before translation.
    fun compact(text:String,key:String,step:Int?):String?{
        val line=compactControlLine(text)?:return null
        if(!line.startsWith("FB LOOP "))return null
        val value=line.removePrefix("FB LOOP ")
        val seconds=value.toLongOrNull()?.takeIf{it in MIN_SECONDS..MAX_SECONDS&&it.toString()==value}
        val action=if(seconds!=null)"WAKE:"+seconds else when(value){"DONE"->"DONE";"STOP"->"STOP";"ASK"->"NEED_USER";else->return null}
        if(step==null&&seconds==null)return null
        val canonical=if(step==null)"[FB_START:"+key+":"+action+"]" else "[FB_AGENT:"+key+":"+step+":"+action+"]"
        return (text.trimEnd().lines().dropLast(1)+canonical).joinToString("\n")
    }
    fun compactActiveHook(run:LoopRun?,now:Long):String?{
        if(run==null||run.agentKey.isEmpty()||run.status !in setOf(LoopStatus.RUNNING,LoopStatus.PAUSED)||run.obsolete(now))return null
        if(run.status==LoopStatus.PAUSED&&!run.waitingForUser()&&!run.recoverablePause())return when(run.note){
            "Paused by user"->"Smart Loop: kullanıcı elle duraklattı. Sürdür seçilmeden otomatik gönderim yok."
            "Approval required"->"Smart Loop: gerçek onay bekleniyor. Onayı atlama."
            else->"Smart Loop: sohbet hatası nedeniyle güvenli duraklama. Hata giderilmeden otomatik gönderim yok."
        }
        val context=if(run.recoverablePause())"Otomatik duraklama; sen durdurmadın. Yeni yetkili kullanıcı mesajında mevcut işi kontrol et; eski gönderimi tekrarlama. Kalan bütçeyle devam edebilirsin."
            else if(run.waitingForUser())"Kullanıcı yanıtı bekleniyor; gerçek onay varsa yanıtından sonra devam et."
            else "Döngü etkin."
        return "[FB_CAP:"+run.agentKey+"]\nFloating Browser · "+context+" "+RelayProtocol.envelope()+" "+RelayProtocol.loopHelp()
    }
    fun capability(key:String)="[FB_CAP:"+key+"]\nFloating Browser aracı uygulaması. "+RelayProtocol.envelope()+" "+RelayProtocol.loopHelp()
    // One authoritative command key for a live run; a stopped run never accepts a WAKE.
    fun commandKey(capability:String,run:LoopRun?,now:Long=Long.MIN_VALUE):String=
        run?.takeIf{it.agentKey.isNotEmpty()&&!it.obsolete(now)&&(it.status==LoopStatus.RUNNING||it.waitingForUser()||it.recoverablePause())}?.agentKey?:capability
    fun compactSetupPrompt(key:String,maxRuns:Int,maxDuration:Long)=
        capability(key)+" Kalan sınır: "+maxRuns+" uyanma / "+(maxDuration/60000)+" dk."
    fun activeHook(run:LoopRun?,now:Long):String?{
        if(run==null||run.agentKey.isEmpty()||run.status !in setOf(LoopStatus.RUNNING,LoopStatus.PAUSED))return null
        if(run.status==LoopStatus.PAUSED&&!run.waitingForUser()&&!run.protocolPaused()||now>=run.deadline)
            return "Smart Loop duraklatıldı veya süresi doldu. Yeni otomatik komut verme; kullanıcı Sürdür veya Durdur seçsin."
        return capability(run.agentKey)+" Şu anki adım numarası "+run.count+"."
    }
    fun wakeMessage(key:String,step:Int)= "[FB_WAKE:"+key+":"+step+"] İstediğin süre geçti. Önceki yetkili işi kontrol et. "+RelayProtocol.envelope()+" "+RelayProtocol.loopHelp()
    fun prompt(key:String,maxRuns:Int,maxDuration:Long,step:Int=0)=compactSetupPrompt(key,maxRuns,maxDuration)+" Şu anki adım numarası "+step+"."
}
internal fun resumeAfterAgentUser(run:LoopRun,now:Long):LoopRun =
    if(!run.waitingForUser()||run.pending||now>=run.deadline)run else run.copy(status=LoopStatus.RUNNING,due=now,agentWaiting=false,waitStarted=null,note="Agent waiting for user reply")
internal data class LoopDecision(val run:LoopRun,val send:Boolean=false)
internal fun loopDecision(input:LoopRun,now:Long,phase:Phase,reply:CompletedReply?,freshUserGrant:Boolean=false):LoopDecision{
    var run=input
    if(run.pending)return LoopDecision(run)
    if(run.obsolete(now))return LoopDecision(run.copy(status=LoopStatus.STOPPED,note=if(now>=run.deadline)"Time limit" else "Agent route ended",agentWaiting=false,waitStarted=null))
    if(run.waitingForUser()||run.recoverablePause()){
        val recovery=run.recoverablePause()
        // A real platform action/error still requires explicit intervention.
        if(phase==Phase.ACTION||phase==Phase.ERROR)return LoopDecision(run.copy(note=if(phase==Phase.ACTION)"Approval required" else "Chat error"))
        if(phase!=Phase.READY||reply==null||reply.url!=run.url||reply.revision<=maxOf(run.seen,run.sent)||reply.truncated)return LoopDecision(run)
        // Native sends carry explicit acceptance evidence. Web sends need a
        // different stable user-turn ID, never a recycled DOM position.
        val newUser=reply.userMessageId.isNotEmpty()&&reply.userMessageId!=run.agentUserId&&(recovery||run.agentUserId.isNotEmpty())
        if(recovery&&(!newUser||!freshUserGrant)||!recovery&&!run.agentUserAnswered&&!newUser)return LoopDecision(run)
        if(AgentLoopProtocol.parse(reply.text,run.agentKey,run.count)==null)return LoopDecision(run)
        run=run.copy(status=LoopStatus.RUNNING,agentWaiting=false,waitStarted=null,agentUserAnswered=false,note="Agent waiting for user reply")
    }
    if(run.status!=LoopStatus.RUNNING)return LoopDecision(run)
    if(reply!=null&&AutomationSafetyStop.detected(reply.text))return LoopDecision(run.copy(status=LoopStatus.STOPPED,note="Platform safety notice; stopped"))
    if(now>=run.deadline)return LoopDecision(run.copy(status=if(run.expectedUserTurn.isNotEmpty()||run.agentKey.isNotEmpty())LoopStatus.STOPPED else LoopStatus.DONE,note=if(run.expectedUserTurn.isNotEmpty())"Timer expired without sending" else "Time limit"))
    if(phase==Phase.ERROR||phase==Phase.ACTION)return LoopDecision(run.copy(status=LoopStatus.PAUSED,note=if(phase==Phase.ERROR)"Chat error" else "Approval required"))
    if(phase!=Phase.READY||reply==null||reply.url!=run.url||reply.revision<=run.sent)return LoopDecision(run)
    if(run.awaitingAgentCommand()){
        if(reply.revision<=maxOf(run.seen,run.sent)||reply.truncated||AgentLoopProtocol.parse(reply.text,run.agentKey,run.count)==null)return LoopDecision(run)
        run=run.copy(note="Agent setup received")
    }
    if(run.expectedUserTurn.isNotEmpty()&&(reply.truncated||reply.userMessageId!=run.expectedUserTurn))return LoopDecision(run.copy(status=LoopStatus.PAUSED,note="Original reply changed; timer cancelled"))
    var next=run
    if(run.agentKey.isNotEmpty()){
        if(reply.revision!=run.seen){
            if(reply.truncated)return LoopDecision(run.copy(status=LoopStatus.PAUSED,note="Agent reply truncated",seen=reply.revision,agentUserId=reply.userMessageId,agentWaiting=false,waitStarted=null))
            val cmd=AgentLoopProtocol.parse(reply.text,run.agentKey,run.count)
            when(cmd?.action){
                "DONE"->return LoopDecision(run.copy(seen=reply.revision,status=LoopStatus.DONE,note="Agent completed",agentWaiting=false,waitStarted=null))
                "STOP"->return LoopDecision(run.copy(seen=reply.revision,status=LoopStatus.STOPPED,note="Agent stopped",agentWaiting=false,waitStarted=null))
                "NEED_USER"->return LoopDecision(run.copy(seen=reply.revision,status=LoopStatus.PAUSED,note="Agent needs user",agentWaiting=false,waitStarted=null,agentUserId=reply.userMessageId,agentUserAnswered=false))
                "WAKE"->{
                    if(run.count>=run.spec.maxRuns)return LoopDecision(run.copy(status=LoopStatus.STOPPED,note="Send limit reached"))
                    val due=now+cmd.seconds*1000
                    if(due>=run.deadline)return LoopDecision(run.copy(status=LoopStatus.STOPPED,note="Time limit"))
                    next=run.copy(seen=reply.revision,due=due,agentWaiting=true,note="Agent wake scheduled",waitStarted=now,agentUserId=reply.userMessageId)
                }
                else->return LoopDecision(run.copy(status=LoopStatus.PAUSED,note="Agent command missing or invalid",seen=reply.revision,agentUserId=reply.userMessageId,agentWaiting=false,waitStarted=null))
            }
        }
        if(!next.agentWaiting||now<next.due)return LoopDecision(next)
        return LoopDecision(next.copy(pending=true,sent=reply.revision,agentWaiting=false,note="Sending"),true)
    }
    if(reply.revision!=run.seen){
        if(run.spec.pattern!=null&&reply.truncated)return LoopDecision(run.copy(status=LoopStatus.PAUSED,note="Reply too long to check condition safely"))
        if(run.spec.pattern?.matcher(reply.text)?.find()==true)return LoopDecision(run.copy(status=LoopStatus.DONE,note="Stop condition matched"))
        next=run.copy(seen=reply.revision,due=if(run.spec.trigger==LoopTrigger.after_reply)now+run.spec.delay else run.due,
            waitStarted=if(run.spec.trigger==LoopTrigger.after_reply)now else run.waitStarted)
    }
    if(now<next.due)return LoopDecision(next)
    return LoopDecision(next.copy(pending=true,sent=reply.revision,note="Sending"),true)
}
internal fun loopSent(run:LoopRun,now:Long,error:String):LoopRun{
    if(!run.pending)return run
    if(error.isNotEmpty()){
        // An uncertain send consumes an attempt; never replay that send.
        if(run.agentKey.isNotEmpty()){
            val count=run.count+1
            if(run.status==LoopStatus.STOPPED||run.note=="Paused by user")return run.copy(pending=false,count=count,agentWaiting=false,waitStarted=null)
            return run.copy(pending=false,count=count,status=if(count>=run.spec.maxRuns||now>=run.deadline)LoopStatus.STOPPED else LoopStatus.PAUSED,
                note=if(now>=run.deadline)"Time limit" else if(count>=run.spec.maxRuns)"Send limit reached" else "Agent send paused: "+error,
                agentWaiting=false,waitStarted=null)
        }
        return run.copy(pending=false,status=if(run.status==LoopStatus.STOPPED||run.expectedUserTurn.isNotEmpty())LoopStatus.STOPPED else LoopStatus.PAUSED,note=error)
    }
    val count=run.count+1
    if(run.agentKey.isNotEmpty()&&(run.status==LoopStatus.STOPPED||run.note=="Paused by user"))return run.copy(count=count,pending=false,agentWaiting=false,waitStarted=null)
    if(run.agentKey.isNotEmpty())return run.copy(count=count,pending=false,agentWaiting=false,
        status=if(run.status==LoopStatus.RUNNING&&now>=run.deadline)LoopStatus.STOPPED else run.status,
        note=if(now>=run.deadline)"Time limit" else "Send confirmed")
    val finished=count>=run.spec.maxRuns||run.spec.trigger in setOf(LoopTrigger.once,LoopTrigger.at)||now>=run.deadline
    return run.copy(count=count,pending=false,due=now+run.spec.delay,waitStarted=now,
        status=if(run.status!=LoopStatus.RUNNING)run.status else if(finished)LoopStatus.DONE else LoopStatus.RUNNING,
        note=if(run.expectedUserTurn.isNotEmpty())"Send confirmed" else if(finished)"Send limit reached" else "Send confirmed")
}
internal data class LoopTemplate(val id:String,val spec:LoopSpec)
internal object LoopLibraryVisibility {
    var visible=false
        private set
    var changed:(()->Unit)?=null
    fun set(value:Boolean){if(visible!=value){visible=value;changed?.invoke()}}
}
internal object SmartLoops{
    val templates=mutableStateListOf<LoopTemplate>()
    val runs=mutableStateMapOf<String,LoopRun>()
    val agentDiagnostics=mutableStateMapOf<String,String>()
    private var legacyAgentEnabled by mutableStateOf(false)
    var v2OwnsAutomation by mutableStateOf(false)
        private set
    val agentEnabled get()=legacyAgentEnabled&&!v2OwnsAutomation
    fun setV2Owner(value:Boolean){v2OwnsAutomation=value}
    var v2WindowOccupied:((String)->Boolean)?=null
    fun v2Blocks(id:String)=v2OwnsAutomation&&runCatching{v2WindowOccupied?.invoke(id)!=false}.getOrDefault(true)
    var agentSettingChanged:(()->Unit)?=null
    var agentRunChanged:((String)->Unit)?=null
    private var loaded=false
    fun setAgentEnabled(c:Context,enabled:Boolean):Boolean{
        load(c)
        if(enabled)return false // old embedded command protocol is retired
        if(v2OwnsAutomation)return true
        if(agentEnabled==enabled)return true
        if(!prefs(c).edit().putBoolean("agent_global_enabled",enabled).commit())return false
        legacyAgentEnabled=enabled
        agentDiagnostics.clear()
        if(!enabled)runs.entries.toList().forEach{(id,run)->
            if(run.agentKey.isNotEmpty()&&(run.status==LoopStatus.RUNNING||run.status==LoopStatus.PAUSED||run.pending))
                runs[id]=run.copy(status=LoopStatus.STOPPED,agentWaiting=false,waitStarted=null,note="Stopped by user")
        }
        agentSettingChanged?.invoke()
        return true
    }
    private fun prefs(c:Context)=c.getSharedPreferences("smart_loop_templates",0)
    fun load(c:Context){
        if(loaded)return
        loaded=true
        // Retire the old chat suffix on upgrade. Existing templates and chats are retained.
        legacyAgentEnabled=false
        prefs(c).edit().putBoolean("agent_global_enabled",false).apply()
        runCatching{
            val array=JSONArray(prefs(c).getString("items","[]"))
            for(i in 0 until minOf(array.length(),50)){
                runCatching{val item=array.getJSONObject(i);LoopTemplate(item.getString("id"),LoopSchema.parse(item.getJSONObject("spec").toString()))}
                    .getOrNull()?.let{templates.add(it)}
            }
        }
    }
    private fun persist(c:Context,items:List<LoopTemplate>):Boolean{
        val a=JSONArray();items.forEach{a.put(JSONObject().put("id",it.id).put("spec",it.spec.json()))}
        if(!prefs(c).edit().putString("items",a.toString()).commit())return false
        templates.clear();templates.addAll(items);return true
    }
    fun save(c:Context,id:String?,spec:LoopSpec):Boolean{
        load(c)
        val list=templates.toMutableList()
        val i=list.indexOfFirst{it.id==id}
        if(i>=0)list[i]=LoopTemplate(list[i].id,spec)
        else{if(id!=null||list.size>=50)return false;list.add(0,LoopTemplate(UUID.randomUUID().toString(),spec))}
        return persist(c,list)
    }
    fun delete(c:Context,id:String)=persist(c,templates.filterNot{it.id==id})
    fun active(id:String)=runs[id]?.status==LoopStatus.RUNNING
    fun blocksManual(id:String)=runs[id]?.let{it.pending||it.status==LoopStatus.RUNNING&&it.expectedUserTurn.isEmpty()&&!it.awaitingAgentCommand()}==true
    fun watchesReply(id:String)=runs[id]?.let{it.status==LoopStatus.RUNNING||it.waitingForUser()||it.recoverablePause()}==true
    fun userAnswered(id:String,url:String,token:String){
        runs[id]?.takeIf{it.token==token&&it.url==url&&it.waitingForUser()}?.let{runs[id]=it.copy(agentUserAnswered=true)}
    }
    fun visibleRun(session:Session):LoopRun?=runs[session.id]?.takeIf{it.url==session.url}
    fun startFromReply(session:Session,reply:CompletedReply,key:String):Boolean{
        if(!agentEnabled||reply.truncated||reply.url!=session.url||recentChatKey(reply.url)==null||reply.userMessageId.isBlank())return false
        val now=SystemClock.elapsedRealtime()
        if(runs[session.id]?.let{it.pending||it.url==reply.url&&it.blocksNewStart(now)}==true)return false
        val cmd=AgentLoopProtocol.parseStart(reply.text,key)?:return false
        val spec=LoopSpec("AI Smart Loop","",LoopTrigger.after_reply,10000,"",120*60000L,30)
        runs[session.id]=LoopRun(UUID.randomUUID().toString(),spec,reply.url,now+spec.maxDuration,now+cmd.seconds*1000,
            seen=reply.revision,note="Agent wake scheduled",agentKey=key,agentWaiting=true,waitStarted=now,agentUserId=reply.userMessageId)
        agentRunChanged?.invoke(session.id)
        return true
    }
    fun startAgent(session:Session,maxRuns:Int=30,maxMinutes:Int=120):String?{
        if(!agentEnabled||recentChatKey(session.url)==null||runs[session.id]?.let{it.pending||it.status==LoopStatus.RUNNING}==true)return null
        if(maxRuns !in 1..100||maxMinutes !in 1..1440)return null
        val now=SystemClock.elapsedRealtime()
        val key=UUID.randomUUID().toString().replace("-","")
        val spec=LoopSpec("AI Smart Loop","",LoopTrigger.after_reply,10000,"",maxMinutes*60000L,maxRuns)
        // The user sends the copied setup prompt + task manually. The prior
        // completed answer is not eligible until a new reply has been observed.
        runs[session.id]=LoopRun(UUID.randomUUID().toString(),spec,session.url,now+spec.maxDuration,now,
            note="Agent waiting for setup",agentKey=key,seen=-1,sent=-1)
        agentRunChanged?.invoke(session.id)
        return AgentLoopProtocol.compactSetupPrompt(key,maxRuns,spec.maxDuration)
    }
    // Built-in, one-shot timing. A real fresh reply can request a timer;
    // successive timer replies share a bounded budget, not a permission prompt.
    private data class NaturalChain(val url:String,val deadline:Long,val remaining:Int)
    private val naturalChains=mutableMapOf<String,NaturalChain>()
    private val naturalSeen=mutableMapOf<String,MutableSet<String>>()
    fun observeNatural(session:Session,reply:CompletedReply,fresh:Boolean,wake:Boolean):Boolean{
        val id=session.id;val now=SystemClock.elapsedRealtime()
        if(reply.url!=session.url||reply.userMessageId.isBlank())return false
        if(AutomationSafetyStop.detected(reply.text)){stop(id,"Platform safety notice; stopped");return false}
        if(!fresh||reply.truncated||v2Blocks(id))return false
        val seen=naturalSeen.getOrPut(id){linkedSetOf()}
        if(!seen.add(reply.url+"|"+reply.userMessageId))return false
        if(seen.size>256)seen.remove(seen.first())
        val old=runs[id]
        if(old?.pending==true)return false
        if(wake){
            if(old==null||old.url!=reply.url||old.expectedUserTurn.isEmpty()||old.status!=LoopStatus.DONE||old.count!=1)return false
        }else{
            naturalChains.remove(id)
            if(old!=null&&old.expectedUserTurn.isNotEmpty()&&old.expectedUserTurn!=reply.userMessageId&&!old.pending){
                runs[id]=old.copy(status=LoopStatus.DONE,note="New conversation turn",waitStarted=null)
            }
        }
        val seconds=NaturalLoopProposal.seconds(reply.text)
        if(seconds==null){naturalChains.remove(id);return false}
        val chain=if(wake)naturalChains[id]?:return false else NaturalChain(reply.url,now+7_200_000L,30)
        if(chain.url!=reply.url||chain.remaining<=0||now+seconds*1000L>=chain.deadline){naturalChains.remove(id);return false}
        if(!startApprovedOnce(session,reply,seconds,chain.deadline))return false
        naturalChains[id]=chain.copy(remaining=chain.remaining-1)
        return true
    }
    private fun startApprovedOnce(session:Session,reply:CompletedReply,seconds:Int,grantDeadline:Long):Boolean{
        if(seconds !in 10..3600||AutomationSafetyStop.detected(reply.text))return false
        if(v2Blocks(session.id)||reply.truncated||reply.url!=session.url||reply.userMessageId.isBlank()||recentChatKey(session.url)==null||runs[session.id]?.let{it.pending||it.status in setOf(LoopStatus.RUNNING,LoopStatus.PAUSED)||it.expectedUserTurn==reply.userMessageId}==true)return false
        val now=SystemClock.elapsedRealtime();val delay=seconds*1000L
        val spec=LoopSpec("Zamanlı kontrol",NaturalLoopProposal.MESSAGE,LoopTrigger.once,delay,"",delay+60000L,1)
        runs[session.id]=LoopRun(UUID.randomUUID().toString(),spec,session.url,minOf(now+spec.maxDuration,grantDeadline),now+delay,seen=reply.revision,waitStarted=now,expectedUserTurn=reply.userMessageId)
        agentRunChanged?.invoke(session.id)
        return true
    }
    fun start(session:Session,spec:LoopSpec):Boolean{
        if(v2Blocks(session.id))return false
        if(recentChatKey(session.url)==null||runs[session.id]?.let{it.pending||it.status==LoopStatus.RUNNING}==true)return false
        val now=SystemClock.elapsedRealtime()
        val wait=if(spec.trigger==LoopTrigger.at){
            val diff=OffsetDateTime.parse(spec.at).toInstant().toEpochMilli()-System.currentTimeMillis()
            if(diff<0||diff>=spec.maxDuration)return false
            diff
        }else spec.delay
        runs[session.id]=LoopRun(UUID.randomUUID().toString(),spec,session.url,now+spec.maxDuration,now+wait,waitStarted=now)
        agentRunChanged?.invoke(session.id)
        // Keep completed summaries bounded.
        if(runs.size>12)runs.entries.firstOrNull{it.key!=session.id&&!it.value.pending&&it.value.status!=LoopStatus.RUNNING}?.let{runs.remove(it.key)}
        return true
    }
    fun tick(id:String,url:String,phase:Phase,reply:CompletedReply?,freshUserGrant:Boolean=false,send:(String,()->Boolean,(String)->Unit)->Unit){
        if(v2Blocks(id))return
        val run=runs[id]?:return
        if(run.agentKey.isNotEmpty()&&!agentEnabled)return
        if(run.obsolete(SystemClock.elapsedRealtime())){
            runs[id]=loopDecision(run,SystemClock.elapsedRealtime(),phase,null).run
            agentRunChanged?.invoke(id)
            return
        }
        if(!watchesReply(id)||run.pending)return
        if(url!=run.url){interrupt(id);return}
        val decision=loopDecision(run,SystemClock.elapsedRealtime(),phase,reply,freshUserGrant)
        if(decision.run!=run){
            runs[id]=decision.run
            if(decision.run.status!=run.status||decision.run.count!=run.count||decision.run.pending!=run.pending)agentRunChanged?.invoke(id)
        }
        if(decision.run.status==LoopStatus.PAUSED||decision.run.status==LoopStatus.STOPPED)naturalChains.remove(id)
        if(!decision.send)return
        val token=run.token
        val guard={!v2Blocks(id)&&runs[id]?.let{it.token==token&&it.pending&&it.status==LoopStatus.RUNNING&&(it.agentKey.isEmpty()||agentEnabled)&&SystemClock.elapsedRealtime()<it.deadline}==true}
        val message=if(run.agentKey.isNotEmpty())AgentLoopProtocol.wakeMessage(run.agentKey,run.count+1) else run.spec.message
        send(message,guard){error->
            val current=runs[id]
            if(current!=null&&current.token==token){
                runs[id]=loopSent(current,SystemClock.elapsedRealtime(),error)
                if(error.isNotEmpty())naturalChains.remove(id)
                agentRunChanged?.invoke(id)
            }
        }
    }
    fun pause(id:String){naturalChains.remove(id);runs[id]?.takeIf{it.status==LoopStatus.RUNNING}?.let{
        runs[id]=it.copy(status=LoopStatus.PAUSED,note="Paused by user")
        agentRunChanged?.invoke(id)
    }}
    fun agentPrompt(session:Session):String?{
        val run=visibleRun(session)?:return null
        val remaining=run.deadline-SystemClock.elapsedRealtime()
        if(run.agentKey.isEmpty()||run.status!=LoopStatus.RUNNING||!run.awaitingAgentCommand()||remaining<=0)return null
        return AgentLoopProtocol.compactSetupPrompt(run.agentKey,run.spec.maxRuns-run.count,remaining)
    }
    fun resume(session:Session):Boolean{
        if(v2Blocks(session.id))return false
        val r=runs[session.id]?:return false
        val now=SystemClock.elapsedRealtime()
        if(r.status!=LoopStatus.PAUSED||r.pending||r.url!=session.url||now>=r.deadline||r.expectedUserTurn.isNotEmpty())return false
        if(r.agentKey.isNotEmpty()&&(!agentEnabled||r.note=="Page changed; verify chat before restarting"))return false
        if(r.agentKey.isNotEmpty()&&r.count>=r.spec.maxRuns&&!r.waitingForUser())return false
        runs[session.id]=if(r.waitingForUser())resumeAfterAgentUser(r,now)
            else if(r.agentKey.isNotEmpty())r.copy(status=LoopStatus.RUNNING,due=now,agentKey=UUID.randomUUID().toString().replace("-",""),agentWaiting=false,note="Agent waiting for setup",agentUserId="",agentUserAnswered=false,waitStarted=null)
            else r.copy(status=LoopStatus.RUNNING,due=now+r.spec.delay,seen=-1,note="Resumed",waitStarted=now)
        agentRunChanged?.invoke(session.id)
        return true
    }
    fun stop(id:String,reason:String="Stopped by user"){naturalChains.remove(id);runs[id]?.let{
        runs[id]=it.copy(status=LoopStatus.STOPPED,agentWaiting=false,waitStarted=null,note=reason)
        agentRunChanged?.invoke(id)
    }}
    fun interrupt(id:String){
        naturalChains.remove(id)
        runs[id]?.takeIf{it.status==LoopStatus.RUNNING||it.pending||it.waitingForUser()||it.recoverablePause()}?.let{
            // Retire the old route, not a user stop. A new verified task may start later.
            runs[id]=it.copy(token=UUID.randomUUID().toString(),status=if(it.agentKey.isNotEmpty())LoopStatus.STOPPED else LoopStatus.PAUSED,
                pending=false,agentWaiting=false,waitStarted=null,note=if(it.agentKey.isNotEmpty())"Agent route ended" else "Page changed; verify chat before restarting")
            agentRunChanged?.invoke(id)
        }
    }
    fun stopAll(){naturalChains.clear();naturalSeen.clear();runs.clear();agentDiagnostics.clear()}
}
