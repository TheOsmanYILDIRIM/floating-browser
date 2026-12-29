package com.osman.floatingbrowser

import java.net.URI

/** Only verified ChatGPT project routes, not arbitrary URLs or GPT home pages. */
internal object AgentProject {
    private val chat=Regex("^/g/([A-Za-z0-9_-]+)/c/([A-Za-z0-9_-]+)/?$")
    private val home=Regex("^/g/([A-Za-z0-9_-]+)/project/?$")
    private fun uri(value:String)=runCatching{URI(value)}.getOrNull()?.takeIf{
        it.scheme=="https"&&it.host in setOf("chatgpt.com","chat.openai.com")&&it.rawUserInfo==null&&it.port in listOf(-1,443)
    }
    fun fromChat(value:String):String?{
        val u=uri(value)?:return null
        val m=chat.matchEntire(u.rawPath.orEmpty())?:return null
        if(m.groupValues[2]=="new")return null
        return "https://"+u.host+"/g/"+m.groupValues[1]+"/project"
    }
    fun fromHome(value:String):String?{
        val u=uri(value)?:return null
        val m=home.matchEntire(u.rawPath.orEmpty())?:return null
        return "https://"+u.host+"/g/"+m.groupValues[1]+"/project"
    }
    fun same(project:String,url:String)=fromChat(url)==project||fromHome(url)==project
    // Only a post-confirmation read-only result check can use these routes.
    // This does not expand project membership or command/send authority.
    fun deleteLanding(project:String,url:String):Boolean{
        val p=uri(project)?.takeIf{fromHome(project)==project}?:return false
        val u=uri(url)?.takeIf{it.host==p.host}?:return false
        return fromHome(url)==project||u.rawPath.orEmpty().trimEnd('/') in setOf("","/c/new")
    }
    fun sameConversation(a:String,b:String):Boolean{
        val project=fromChat(a)?:return false
        return fromChat(b)==project&&uri(a)?.rawPath?.trimEnd('/')==uri(b)?.rawPath?.trimEnd('/')
    }
    // A same-origin route without a different explicit project is quarantined,
    // not trusted. Neither same(), fromChat() nor send/command scope changes.
    fun routeKind(project:String,url:String):String{
        val p=uri(project)?.takeIf{fromHome(project)==project}?:return "invalid-project"
        val u=uri(url)?.takeIf{it.host==p.host}?:return "different-origin"
        if(same(project,url))return "verified"
        val expected=p.rawPath.removeSuffix("/project").substringAfter("/g/")
        val explicit=Regex("^/g/([A-Za-z0-9_-]+)(?:/|$)").find(u.rawPath.orEmpty())?.groupValues?.get(1)
        return if(explicit!=null&&explicit!=expected)"different-project" else "unverified-route"
    }
}
// Local WebView resource accounting only; never grants project/send authority.
internal const val MAX_AGENT_SESSIONS=3
internal data class LocalTabCapacity(val normal:Int,val agentsByRoot:Map<String,Int>){
    val agents get()=agentsByRoot.values.sum()
    val total get()=normal+agents
    val canOpenNormal get()=normal<MAX_LIVE_SESSIONS
    fun groupAgents(root:String)=agentsByRoot[root]?:0
    fun canOpenAgent(root:String)=root in agentsByRoot&&groupAgents(root)<MAX_AGENT_SESSIONS
    fun summary(root:String)="Normal tabs: $normal/$MAX_LIVE_SESSIONS; this chat's agent tabs: ${groupAgents(root)}/$MAX_AGENT_SESSIONS; total open tabs: $total"
    fun agentNotice(root:String)=if(canOpenAgent(root))null else
        "This chat's agent capacity reached or parent unavailable; "+summary(root)+"; queued, no tab opened. Close an unused local agent tab in this chat to release capacity."
}
internal fun localTabCapacity(sessions:List<Session>):LocalTabCapacity{
    val parents=sessions.filter{it.agentParent.isBlank()&&AgentProject.fromChat(it.url)!=null}.associate{it.id to 0}.toMutableMap()
    var agents=0
    // Count assigned children during navigation too. Other coordinators do
    // not consume this parent's three slots. Orphans count as normal tabs.
    for(child in sessions){
        if(child.agentParent in parents&&child.agentParent!=child.id&&child.agentAlias in setOf("A1","A2","A3")){
            parents[child.agentParent]=parents.getValue(child.agentParent)+1
            agents++
        }
    }
    return LocalTabCapacity(sessions.size-agents,parents)
}
internal fun agentGroupRoot(session:Session,sessions:List<Session>):String{
    val parent=sessions.firstOrNull{it.id==session.agentParent&&it.id!=session.id&&it.agentParent.isBlank()}
        ?:return session.id
    val project=AgentProject.fromChat(parent.url)?:return session.id
    return if(AgentProject.same(project,session.url))parent.id else session.id
}
internal fun agentGroupMembers(root:String,sessions:List<Session>)=sessions.filter{it.id!=root&&agentGroupRoot(it,sessions)==root}
/** The compact dock shows one status dot per child, in stable top-to-bottom order. */
internal fun agentDockChildren(root:String,sessions:List<Session>)=
    agentGroupMembers(root,sessions).sortedWith(compareBy<Session>{it.agentAlias}.thenBy{it.id}).take(3)
internal enum class AgentDockStatus{ STARTING, WORKING, WAITING, RECOVERING, BLOCKED, OFFLINE, DONE, STOPPED }
internal object AgentDotLayout{
    const val X=.87f
    const val RADIUS=.065f
    const val OUTLINE=.018f
    const val SITE_SIZE=.70f
    const val SITE_X=.42f
    fun y(index:Int)=.21f+.19f*index
}
internal fun agentRoleLabel(value:String)=value.replace(Regex("\\s+")," ").trim().take(48).ifBlank{"Alt ajan"}
