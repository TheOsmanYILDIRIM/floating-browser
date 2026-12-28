package com.osman.floatingbrowser

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.util.ArrayDeque
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

// Only machine-generated codes are passed here, never chat text or draft values.
internal fun diagnosticCode(value:String):String {
    if(value.isBlank())return ""
    return if(value.length<=100&&value.matches(Regex("[A-Za-z0-9_:.> /-]+"))&&
        (value.matches(Regex("[A-Z0-9_-]+(?:->[A-Z0-9_-]+)?"))||
         value.matches(Regex("-?[0-9]+"))||
         value.matches(Regex("(team|grant|scan):[A-Za-z0-9_:-]+"))||
         value.matches(Regex("(ACCEPTED|RETRY|REJECTED|INFO):[A-Za-z0-9_:-]+"))||
         value.matches(Regex("(prepare|commit|confirm): [A-Z_]+"))||
         value in setOf("prepare","confirmed","uncertain","failed_before_confirmation","not_confirmed","team_or_budget","target_unavailable","full","assignment","repair","reminder","event","completion","fresh_user_turn","explicit_recovery","receipt_expired_no_retry","time_limit_partial","stopped","crash","killed","started","no-start-command","already-consumed","truncated","no-user-id","turn-limit","blocked:chat-or-run","reply-not-readable","prepare: starting","commit: sending","delivery: confirmed","identity: confirmed","standalone receipt: confirmed")))value else "OTHER"
}
internal fun diagnosticRoute(url:String):String{
    if(url.isBlank())return "none"
    val uri=runCatching{URI(url)}.getOrNull()?:return "invalid"
    if(uri.host !in setOf("chatgpt.com","chat.openai.com")||uri.scheme!="https")return "other"
    val path=uri.rawPath.orEmpty()
    val kind=when{
        AgentProject.fromChat(url)!=null->"project_chat"
        AgentProject.fromHome(url)!=null->"project_home"
        path.startsWith("/c/")->"chat"
        else->"other_chat_route"
    }
    val digest=MessageDigest.getInstance("SHA-256").digest(path.toByteArray(Charsets.UTF_8))
    return kind+":"+digest.take(6).joinToString(""){"%02x".format(it.toInt() and 255)}
}
internal class GroupDiagnosticLog(private val maxEvents:Int=512,private val maxGroups:Int=16){
    private val rings=LinkedHashMap<String,ArrayDeque<JSONObject>>()
    private var seq=0L
    fun add(root:String,tab:String,event:String,code:String,at:Long){
        val ring=rings.getOrPut(root){ArrayDeque()}
        while(rings.size>maxGroups)rings.remove(rings.keys.first())
        while(ring.size>=maxEvents)ring.removeFirst()
        ring.addLast(JSONObject().put("seq",++seq).put("at",at).put("tab",tab)
            .put("event",event).put("code",diagnosticCode(code)))
    }
    fun snapshot(root:String)=JSONArray(rings[root]?.toList()?:emptyList<JSONObject>())
}
internal fun writeDiagnosticZip(cache:File,report:JSONObject,at:Long):File{
    val dir=File(cache,"diagnostic_exports")
    require(dir.mkdirs()||dir.isDirectory)
    val existing=dir.listFiles()?.filter{it.isFile&&it.name.startsWith("floating-diagnostics-")}.orEmpty().sortedByDescending{it.lastModified()}
    existing.drop(4).forEach{it.delete()}
    existing.filter{at-it.lastModified()>86400000L}.forEach{it.delete()}
    val target=File(dir,"floating-diagnostics-"+at+".zip")
    val tmp=File(dir,target.name+".tmp")
    try{
        ZipOutputStream(tmp.outputStream().buffered()).use{zip->
            zip.putNextEntry(ZipEntry("diagnostics.json"))
            zip.write(report.toString(2).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        check(tmp.renameTo(target))
        return target
    }finally{if(tmp.exists())tmp.delete()}
}
