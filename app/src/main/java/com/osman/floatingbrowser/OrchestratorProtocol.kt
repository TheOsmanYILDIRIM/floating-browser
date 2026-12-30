package com.osman.floatingbrowser

import java.net.URI

/** The app transports references and delivery events, not a project's task graph. */
internal object OrchestratorProtocol {
    const val RULES="https://github.com/TheOsmanYILDIRIM/agy-vault/blob/main/docs/FLOATING_BROWSER_ORCHESTRATOR.md"
    const val BEGIN="Ajanlara görev ver:"
    const val END="Görev dağılımı bu kadar."
    const val DONE="Görevimi tamamladım."
    val slots=setOf("A1","A2","A3")
    data class Assignment(val slot:String,val reference:String)
    private val line=Regex("^(A[123])['’](?:e|ye) şu görevi ver: (https://github\\.com/[^\\s]+)$")
    private fun repo(ref:String):String?=runCatching{
        val u=URI(ref)
        require(u.scheme=="https"&&u.host=="github.com"&&u.rawUserInfo==null&&u.port==-1&&u.rawQuery==null&&u.rawFragment==null)
        val path=u.rawPath
        require(path.matches(Regex("/[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+/(?:issues/[1-9][0-9]*|blob/[A-Za-z0-9._/-]+\\.md)")))
        require(path.split('/').drop(1).none{it.isEmpty()||it=="."||it==".."})
        val parts=path.split('/')
        val name=parts[1]+"/"+parts[2]
        require(!name.equals("TheOsmanYILDIRIM/agy-vault",ignoreCase=true))
        name.lowercase()
    }.getOrNull()
    private fun referenceKey(ref:String):String{
        val parts=URI(ref).rawPath.split('/')
        // GitHub repository owner/name is case-insensitive; ref/path is not.
        return parts[1].lowercase()+"/"+parts[2].lowercase()+"/"+parts.drop(3).joinToString("/")
    }
    private fun outsideFence(lines:List<String>)=lines.count{it.trimStart().startsWith("```")||it.trimStart().startsWith("~~~")}%2==0
    fun parse(text:String):List<Assignment>?=runCatching{
        var lines=text.trimEnd().lines()
        val last=lines.lastOrNull().orEmpty()
        if(last.startsWith(BEGIN+" ")&&last.endsWith(" "+END)){
            val body=last.removePrefix(BEGIN+" ").removeSuffix(" "+END)
            require(line.matches(body))
            lines=lines.dropLast(1)+listOf(BEGIN,body,END)
        }
        require(lines.lastOrNull()==END&&lines.count{it==BEGIN}==1&&lines.count{it==END}==1)
        val start=lines.indexOf(BEGIN)
        require(outsideFence(lines.take(start)))
        val body=lines.subList(start+1,lines.lastIndex).filter{it.isNotEmpty()}
        require(body.size in 1..3)
        val assignments=body.map{
            val m=line.matchEntire(it)?:error("assignment")
            val (slot,ref)=m.destructured
            require(ref.length<=500&&repo(ref)!=null)
            Assignment(slot,ref)
        }
        require(assignments.map{it.slot}.distinct().size==assignments.size)
        require(assignments.map{referenceKey(it.reference)}.distinct().size==assignments.size)
        require(assignments.map{repo(it.reference)}.distinct().size==1)
        assignments
    }.getOrNull()
    fun hasPlan(text:String)=text.contains(BEGIN)||text.contains(END)
    fun workerDone(text:String):Boolean{
        var lines=text.trimEnd().lines()
        val loop=lines.indexOfLast{it==RelayProtocol.BEGIN}
        if(loop>=0&&lines.lastOrNull()==RelayProtocol.END){
            val tail=lines.subList(loop+1,lines.lastIndex).filter{it.isNotEmpty()}
            if(tail.size!=1||tail[0] !in setOf("Döngüyü tamamla.","Döngüyü durdur."))return false
            lines=lines.take(loop).dropLastWhile{it.isEmpty()}
        }
        return lines.lastOrNull()==DONE&&outsideFence(lines.dropLast(1))&&lines.count{it==DONE}==1
    }
    fun rolePrompt(slot:String)=
        (if(slot=="0")"0-Orkestratör olarak çalış." else "$slot olarak çalış.")+
            " Ortak haberleşme talimatlarını "+RULES+" dosyasından oku ve uygula. Görev takibini ilgili proje reposunda yürüt."
    fun assignmentMessage(a:Assignment)=a.slot+", şu görevi yürüt: "+a.reference+"\n\n"+rolePrompt(a.slot)
    fun completionMessage(slots:List<String>):String{
        val names=slots.joinToString(" ve ")
        return names+(if(slots.size==1)" görevini tamamladı." else " görevlerini tamamladı.")+" Proje reposundaki sonuçları kontrol et."
    }
}
internal data class OrchestratorWorker(
    val assignment:OrchestratorProtocol.Assignment,val tab:String="",val boundUrl:String="",
    val baseline:String="",val baselineKnown:Boolean=false,val expected:String="",
    val state:AgentWork=AgentWork.OPENING,val note:String="",val online:Boolean=true,
    val assignmentTurn:String=""
){
    fun freshTurn(user:String)=baselineKnown&&freshTurnIdentity(user,baseline)
    // Unrelated fresh turns cannot establish a task. Once the task is observed,
    // later manual guidance/loop replies in the same bound conversation may deliver it.
    fun acceptsDelivery(user:String,exactAssignment:Boolean,fresh:Boolean)=
        freshTurn(user)&&(exactAssignment||assignmentTurn.isNotBlank()&&(user==assignmentTurn||fresh))
    // Explicit native user action, not a protocol completion or an automatic
    // grant. Keep the stage baseline and require a real identifiable new turn.
    fun manuallyStarted(url:String,user:String):OrchestratorWorker?{
        if(state !in setOf(AgentWork.BLOCKED,AgentWork.WORKING)||!freshTurn(user)||
            AgentProject.fromChat(url)==null||
            boundUrl.isNotBlank()&&!AgentProject.sameConversation(boundUrl,url))return null
        return copy(boundUrl=url,assignmentTurn=assignmentTurn.ifBlank{user},
            state=AgentWork.WORKING,note="Kullanıcı görevin ulaştığını doğruladı")
    }
    // This is an explicit user decision after inspecting the current reply,
    // not an inferred AI completion. Route/stage/revision are checked natively.
    fun manuallyCompleted(url:String,user:String):OrchestratorWorker?=
        manuallyStarted(url,user)?.copy(state=AgentWork.DONE,note="Kullanıcı görev tamamlanmasını doğruladı")
    fun bindAssignment(user:String,exactAssignment:Boolean):OrchestratorWorker=
        if(exactAssignment&&freshTurn(user)&&assignmentTurn.isBlank())copy(assignmentTurn=user)else this
}
internal data class ManualOrchestratorRecovery(
    val tab:String,val generation:String,val stage:String,val url:String,val user:String,val epoch:Long,val slot:String
)
internal data class OrchestratorStage(val id:String,val workers:List<OrchestratorWorker>,val notice:OutboxState?=null){
    fun worker(tab:String)=workers.firstOrNull{it.tab==tab}
    fun replace(w:OrchestratorWorker)=copy(workers=workers.map{if(it.assignment.slot==w.assignment.slot)w else it})
    fun delivered()=workers.isNotEmpty()&&workers.all{it.state==AgentWork.DONE}
    fun canNotify()=delivered()&&notice==null
    fun message()=OrchestratorProtocol.completionMessage(workers.map{it.assignment.slot})
}
internal data class OrchestratorSession(val rootUrl:String,val project:String,val generation:String,
    val stage:OrchestratorStage?=null,val consumed:Set<String> = emptySet()){
    fun active(url:String)=AgentProject.sameConversation(rootUrl,url)
    fun canStart(user:String)=user.isNotBlank()&&user !in consumed&&consumed.size<1000&&(stage==null||stage.delivered())
}
