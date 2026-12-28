package com.osman.floatingbrowser

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.util.ArrayDeque
import java.util.UUID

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
// Each export is independent. Never prune, replace or reuse a user download.
internal fun diagnosticFileName(at:Long)="floating-diagnostics-"+at+"-"+UUID.randomUUID()+".json"
internal fun writeDiagnosticJson(folder:File,report:JSONObject,at:Long):File{
    require(folder.mkdirs()||folder.isDirectory)
    val target=File(folder,diagnosticFileName(at))
    check(target.createNewFile())
    try{
        target.writeText(report.toString(2),Charsets.UTF_8)
        return target
    }catch(e:Exception){
        target.delete()
        throw e
    }
}
internal fun saveDiagnosticDownload(c:Context,report:JSONObject,at:Long):String{
    if(Build.VERSION.SDK_INT<29){
        // Android 8–9 require the existing external-storage permission.
        return writeDiagnosticJson(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),report,at).name
    }
    val name=diagnosticFileName(at)
    val resolver=c.contentResolver
    val uri=resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,ContentValues().apply{
        put(MediaStore.Downloads.DISPLAY_NAME,name)
        put(MediaStore.Downloads.MIME_TYPE,"application/json")
        put(MediaStore.Downloads.RELATIVE_PATH,Environment.DIRECTORY_DOWNLOADS)
        put(MediaStore.Downloads.IS_PENDING,1)
    })?:error("Diagnostic download could not be created")
    try{
        val stream=resolver.openOutputStream(uri,"w")?:error("Diagnostic download could not be opened")
        stream.bufferedWriter(Charsets.UTF_8).use{it.write(report.toString(2))}
        check(resolver.update(uri,ContentValues().apply{put(MediaStore.Downloads.IS_PENDING,0)},null,null)>0)
        return name
    }catch(e:Exception){
        runCatching{resolver.delete(uri,null,null)}
        throw e
    }
}
