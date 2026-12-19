package com.osman.floatingbrowser

import java.net.URI

/** One explicit, temporary transfer shared by live browser windows. Never persisted. */
internal class ChatContextTransfer {
    companion object {
        const val MAX_CHARS=4*1024*1024
        const val CHUNK_CHARS=16*1024
        const val TTL=30*60*1000L
        const val STAGE_TTL=2*60*1000L
    }
    data class Route(val host:String,val conversation:String?,val project:String?)
    data class Ready(val id:String,val source:Route,val text:String,val expires:Long)
    private data class Stage(val id:String,val source:Route,val expected:Int,val expires:Long,val text:StringBuilder=StringBuilder())
    private var stage:Stage?=null
    private var ready:Ready?=null

    fun route(url:String):Route? {
        val u=runCatching{URI(url)}.getOrNull()?:return null
        val host=u.host?.lowercase()?:return null
        if(u.scheme!="https"||host !in setOf("chatgpt.com","chat.openai.com")||u.userInfo!=null||u.port !in listOf(-1,443))return null
        val parts=u.path.orEmpty().split('/').filter{it.isNotEmpty()}
        val project=parts.getOrNull(1)?.takeIf{parts.firstOrNull()=="g"&&it.startsWith("g-p-")&&it.matches(Regex("[A-Za-z0-9_-]+"))}
            ?.let{Regex("^g-p-[0-9a-fA-F]{24,32}(?=-|$)").find(it)?.value?.lowercase()?:it}
        val c=parts.indexOf("c")
        val conversation=parts.getOrNull(c+1)?.takeIf{c>=0&&it!="new"&&it.matches(Regex("[A-Za-z0-9_-]+"))}
        if(parts.isNotEmpty()&&parts.first() !in setOf("c","g"))return null
        return Route(host,conversation,project)
    }
    fun prune(now:Long){
        if(stage?.let{now>=it.expires}==true)stage=null
        if(ready?.let{now>=it.expires}==true)ready=null
    }
    fun nextExpiry(now:Long):Long? {
        prune(now)
        return listOfNotNull(stage?.expires,ready?.expires).minOrNull()?.let{(it-now).coerceAtLeast(1L)}
    }
    fun available(now:Long):Ready?{prune(now);return ready}
    fun begin(id:String,url:String,length:Int,now:Long):Boolean {
        prune(now)
        val source=route(url)?:return false
        if(source.conversation==null||id.isBlank()||length !in 1..MAX_CHARS)return false
        stage=Stage(id,source,length,now+STAGE_TTL)
        return true
    }
    fun append(id:String,offset:Int,value:String,now:Long):Boolean {
        prune(now);val s=stage?:return false
        if(s.id!=id||offset!=s.text.length||value.isEmpty()||value.length>CHUNK_CHARS||s.text.length+value.length>s.expected)return false
        s.text.append(value);return true
    }
    fun finish(id:String,now:Long):Boolean{
        prune(now);val s=stage?:return false
        if(s.id!=id||s.text.length!=s.expected)return false
        ready=Ready(id,s.source,s.text.toString(),now+TTL);stage=null;return true
    }
    fun destination(item:Ready,url:String):String {
        val target=route(url)?:return "INVALID"
        if(target.host!=item.source.host)return "INVALID"
        if(target.conversation!=null&&target.conversation==item.source.conversation)return "SAME"
        if(item.source.project!=null&&target.project!=item.source.project)return "PROJECT"
        return "OK"
    }
    fun consume(id:String){if(ready?.id==id)ready=null}
    fun clear(){stage=null;ready=null}
}
