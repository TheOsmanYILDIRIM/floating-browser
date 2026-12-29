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
    val pending:Boolean=false,val note:String="",val waitStarted:Long?=null,val expectedUserTurn:String="")

/** UI only: fraction of the current verified wait, not of the whole task. */
internal fun LoopRun.haloRemaining(phase:Phase,now:Long):Float?{
    if(status!=LoopStatus.RUNNING||pending||phase!=Phase.READY||seen<0||seen<=sent)return null
    val start=waitStarted?:return null
    val span=due-start
    if(span<=0)return 0f
    return ((due-now).toDouble()/span.toDouble()).coerceIn(0.0,1.0).toFloat()
}
internal data class LoopDecision(val run:LoopRun,val send:Boolean=false)
internal fun loopDecision(input:LoopRun,now:Long,phase:Phase,reply:CompletedReply?):LoopDecision{
    var run=input
    if(run.pending)return LoopDecision(run)
    if(run.status!=LoopStatus.RUNNING)return LoopDecision(run)
    if(reply!=null&&AutomationSafetyStop.detected(reply.text))return LoopDecision(run.copy(status=LoopStatus.STOPPED,note="Platform safety notice; stopped"))
    if(now>=run.deadline)return LoopDecision(run.copy(status=if(run.expectedUserTurn.isNotEmpty())LoopStatus.STOPPED else LoopStatus.DONE,note=if(run.expectedUserTurn.isNotEmpty())"Timer expired without sending" else "Time limit"))
    if(phase==Phase.ERROR||phase==Phase.ACTION)return LoopDecision(run.copy(status=LoopStatus.PAUSED,note=if(phase==Phase.ERROR)"Chat error" else "Approval required"))
    if(phase!=Phase.READY||reply==null||reply.url!=run.url||reply.revision<=run.sent)return LoopDecision(run)
    if(run.expectedUserTurn.isNotEmpty()&&(reply.truncated||reply.userMessageId!=run.expectedUserTurn))return LoopDecision(run.copy(status=LoopStatus.PAUSED,note="Original reply changed; timer cancelled"))
    var next=run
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
        return run.copy(pending=false,status=if(run.status==LoopStatus.STOPPED||run.expectedUserTurn.isNotEmpty())LoopStatus.STOPPED else LoopStatus.PAUSED,note=error)
    }
    val count=run.count+1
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
    var agentRunChanged:((String)->Unit)?=null
    private var loaded=false
    private fun prefs(c:Context)=c.getSharedPreferences("smart_loop_templates",0)
    fun load(c:Context){
        if(loaded)return
        loaded=true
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
    fun blocksManual(id:String)=runs[id]?.let{it.pending||it.status==LoopStatus.RUNNING&&it.expectedUserTurn.isEmpty()}==true
    fun watchesReply(id:String)=runs[id]?.let{it.status==LoopStatus.RUNNING}==true
    fun visibleRun(session:Session):LoopRun?=runs[session.id]?.takeIf{it.url==session.url}
    // Built-in, one-shot timing. A real fresh reply can request a timer;
    // successive timer replies share a bounded budget, not a permission prompt.
    private data class NaturalChain(val url:String,val deadline:Long,val remaining:Int)
    private val naturalChains=mutableMapOf<String,NaturalChain>()
    private val naturalSeen=mutableMapOf<String,MutableSet<String>>()
    fun observeNatural(session:Session,reply:CompletedReply,fresh:Boolean,wake:Boolean):Boolean{
        val id=session.id;val now=SystemClock.elapsedRealtime()
        if(reply.url!=session.url||reply.userMessageId.isBlank())return false
        if(AutomationSafetyStop.detected(reply.text)){stop(id,"Platform safety notice; stopped");return false}
        if(!fresh||reply.truncated)return false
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
        if(reply.truncated||reply.url!=session.url||reply.userMessageId.isBlank()||recentChatKey(session.url)==null||runs[session.id]?.let{it.pending||it.status in setOf(LoopStatus.RUNNING,LoopStatus.PAUSED)||it.expectedUserTurn==reply.userMessageId}==true)return false
        val now=SystemClock.elapsedRealtime();val delay=seconds*1000L
        val spec=LoopSpec("Zamanlı kontrol",NaturalLoopProposal.MESSAGE,LoopTrigger.once,delay,"",delay+60000L,1)
        runs[session.id]=LoopRun(UUID.randomUUID().toString(),spec,session.url,minOf(now+spec.maxDuration,grantDeadline),now+delay,seen=reply.revision,waitStarted=now,expectedUserTurn=reply.userMessageId)
        agentRunChanged?.invoke(session.id)
        return true
    }
    fun start(session:Session,spec:LoopSpec):Boolean{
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
    fun tick(id:String,url:String,phase:Phase,reply:CompletedReply?,send:(String,()->Boolean,(String)->Unit)->Unit){
        val run=runs[id]?:return
        if(!watchesReply(id)||run.pending)return
        if(url!=run.url){interrupt(id);return}
        val decision=loopDecision(run,SystemClock.elapsedRealtime(),phase,reply)
        if(decision.run!=run){
            runs[id]=decision.run
            if(decision.run.status!=run.status||decision.run.count!=run.count||decision.run.pending!=run.pending)agentRunChanged?.invoke(id)
        }
        if(decision.run.status==LoopStatus.PAUSED||decision.run.status==LoopStatus.STOPPED)naturalChains.remove(id)
        if(!decision.send)return
        val token=run.token
        val guard={runs[id]?.let{it.token==token&&it.pending&&it.status==LoopStatus.RUNNING&&SystemClock.elapsedRealtime()<it.deadline}==true}
        val message=run.spec.message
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
    fun resume(session:Session):Boolean{
        val r=runs[session.id]?:return false
        val now=SystemClock.elapsedRealtime()
        if(r.status!=LoopStatus.PAUSED||r.pending||r.url!=session.url||now>=r.deadline||r.expectedUserTurn.isNotEmpty())return false
        runs[session.id]=r.copy(status=LoopStatus.RUNNING,due=now+r.spec.delay,seen=-1,note="Resumed",waitStarted=now)
        agentRunChanged?.invoke(session.id)
        return true
    }
    fun stop(id:String,reason:String="Stopped by user"){naturalChains.remove(id);runs[id]?.let{
        runs[id]=it.copy(status=LoopStatus.STOPPED,waitStarted=null,note=reason)
        agentRunChanged?.invoke(id)
    }}
    fun interrupt(id:String){
        naturalChains.remove(id)
        runs[id]?.takeIf{it.status==LoopStatus.RUNNING||it.pending||it.waitingForUser()||it.recoverablePause()}?.let{
            // Retire the old route, not a user stop. A new verified task may start later.
            runs[id]=it.copy(token=UUID.randomUUID().toString(),status=if(it.expectedUserTurn.isNotEmpty())LoopStatus.STOPPED else LoopStatus.PAUSED,
                pending=false,agentWaiting=false,waitStarted=null,note="Page changed; verify chat before restarting")
            agentRunChanged?.invoke(id)
        }
    }
    fun stopAll(){naturalChains.clear();naturalSeen.clear();runs.clear();agentDiagnostics.clear()}
}
