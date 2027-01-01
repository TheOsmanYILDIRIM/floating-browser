package com.osman.floatingbrowser

import java.net.URI

internal object NativeChatInput {
    const val MAX_TEXT=32000
    private fun uri(url:String)=runCatching{URI(url)}.getOrNull()?.takeIf{
        it.scheme=="https"&&it.host in setOf("chatgpt.com","chat.openai.com")&&it.rawUserInfo==null&&it.port in listOf(-1,443)
    }
    private fun path(u:URI)=u.rawPath.orEmpty().trimEnd('/').ifEmpty{"/"}
    private val allowedPath=Regex("^/(?:g/[A-Za-z0-9_-]+(?:/project)?(?:/c/[A-Za-z0-9_-]+)?|c/[A-Za-z0-9_-]+)?$")
    fun allowed(url:String):Boolean=uri(url)?.let{allowedPath.matches(path(it))}==true
    fun destination(from:String,to:String):Boolean{
        if(from==to)return allowed(from)
        val a=uri(from)?:return false;val b=uri(to)?:return false
        if(a.host!=b.host||!allowed(from)||!allowed(to))return false
        val old=path(a);val next=path(b)
        if(old==next)return true
        return if(old=="/")Regex("^/c/[A-Za-z0-9_-]+$").matches(next)
        else Regex("^/g/[A-Za-z0-9_-]+(?:/project)?$").matches(old)&&next.startsWith(old.removeSuffix("/project")+"/c/")
    }
}
