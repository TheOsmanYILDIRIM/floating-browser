package com.osman.floatingbrowser

import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.mutableStateMapOf
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

internal enum class ProjectMode(val label:String){ AUTO("Otomatik"), SEMI("Yarı otomatik"), MANUAL("Manuel") }
internal enum class ProjectReview { NONE, SENDING, SENT, UNCERTAIN }
internal enum class ProjectDispatch { MANUAL, QUEUED, SENDING, SENT, UNCERTAIN }
internal enum class ProjectMark(val label:String){
    WAITING("Sonuç bekleniyor"), WORKING("Çalışıyor"), REPORTED("Tamamlandığı bildirildi"),
    VERIFIED("Elle doğrulandı"), ERROR("Hata bildirildi"), APPROVAL("Onay bekliyor")
}
internal data class ProjectTab(val id:String,val title:String,val url:String,val phase:String,val reply:String,val turn:String)
internal data class ProjectMember(val alias:String,val tab:String="",val url:String="",val mark:ProjectMark=ProjectMark.WAITING,val lastTurn:String="",val dispatch:ProjectDispatch=ProjectDispatch.MANUAL)
internal data class ProjectBoard(val root:String,val url:String,val link:String="",val round:Int=1,
    val mode:ProjectMode=ProjectMode.SEMI,val paused:Boolean=false,val members:List<ProjectMember> = emptyList(),val notified:Boolean=false,val review:ProjectReview=ProjectReview.NONE,val safetyStopped:Boolean=false)
internal object ProjectMessages {
    const val GUIDE="https://github.com/TheOsmanYILDIRIM/floating-browser/blob/automation-v2/Vault/FloatingBrowser/Orkestrator.md"
    fun setup()="Mevcut konuşmamıza göre projeyi planla. Rehber: $GUIDE. Yetkili GitHub erişiminle proje dosyalarını hazırla, görev dosyasının bağlantısını paylaş ve başlatma onayımı bekle."
    fun automaticAgent(link:String,id:String,round:Int)="Floating Browser otomatik görev bildirimi. Çalışma turu: $round. "+agent(link,id)
    fun agent(link:String,id:String)="GitHub'daki $id görevlerini incele: $link. Ajan rehberi: "+GUIDE.substringBeforeLast('/')+"/Ajan.md. Sonucunu kendi dosyana kaydet."
    fun automaticReview(link:String)="Floating Browser otomatik proje bildirimi: Atanmış ajanlar sonuç bildirdi; GitHub doğrulaması gerekiyor. "+review(link)
    fun review(link:String)="GitHub'daki görevleri ve güncel sonuçları incele: $link. Tamamlananları doğrula, gerekirse yeni görevleri kaydet ve bana bildir."
    fun valid(link:String):Boolean=runCatching{
        val u=URI(link.trim())
        require(u.scheme=="https"&&u.host=="github.com"&&u.rawUserInfo==null&&u.port in listOf(-1,443)&&u.rawQuery==null&&u.rawFragment==null)
        val p=u.path.split('/').filter{it.isNotBlank()}
        p.size>=6&&p[0].matches(Regex("[A-Za-z0-9_.-]+"))&&p[1].matches(Regex("[A-Za-z0-9_.-]+"))&&p[2]=="blob"&&p.takeLast(2)==listOf(".fb","Gorevler.md")&&p.none{it=="."||it==".."}
    }.getOrDefault(false)
    fun find(text:String)=Regex("https://github\\.com/[^\\s<>\\[\\]()]+").findAll(text).map{it.value.trimEnd('.',',',';')}.filter(::valid).distinct().take(2).toList().singleOrNull()
    private fun finalPlainLine(text:String):String?{
        if(text.length>32000||AutomationSafetyStop.detected(text))return null
        val lines=text.trimEnd().lines();val last=lines.lastOrNull()?:return null
        if(last!=last.trim())return null
        var fence:Char?=null
        for(line in lines.dropLast(1)){
            val value=line.trimStart()
            val ch=when{value.startsWith("~~~")->'~';value.startsWith("\u0060\u0060\u0060")->'\u0060';else->null}
            if(ch!=null){if(fence==null)fence=ch else if(fence==ch)fence=null}
        }
        return last.takeIf{fence==null}
    }
    fun proposedCount(text:String):Int?=finalPlainLine(text)?.let{Regex("^Görevler hazır\\. ([1-3]) ajanı başlat\\.$").matchEntire(it)?.groupValues?.get(1)?.toIntOrNull()}
    // These are status observations, never executable commands or proof of GitHub writes.
    fun reported(text:String):ProjectMark?=when(finalPlainLine(text)){
        "Görevimi tamamladım, sonuçları kaydettim."->ProjectMark.REPORTED
        "Görevimi tamamlayamadım, hatayı kaydettim."->ProjectMark.ERROR
        "Devam etmek için kullanıcı onayı gerekiyor."->ProjectMark.APPROVAL
        else->null
    }
}
internal fun projectAllReported(board:ProjectBoard)=board.members.isNotEmpty()&&board.members.all{it.mark in setOf(ProjectMark.REPORTED,ProjectMark.VERIFIED)}
internal fun projectReviewEligible(b:ProjectBoard)=b.mode==ProjectMode.AUTO&&!b.paused&&!b.safetyStopped&&b.review==ProjectReview.NONE&&ProjectMessages.valid(b.link)&&projectAllReported(b)&&b.members.all{it.tab.isNotBlank()&&it.url.isNotBlank()&&it.dispatch in setOf(ProjectDispatch.MANUAL,ProjectDispatch.SENT)}
internal fun projectTransferRoute(from:String,to:String):Boolean{
    if(!NativeChatInput.allowed(from)||!NativeChatInput.allowed(to)||from==to)return false
    val origin=runCatching{URI(from).host}.getOrNull()?:return false
    if(runCatching{URI(to).host}.getOrNull()!=origin)return false
    val project=AgentProject.fromChat(from)?:AgentProject.fromHome(from)
    return if(project!=null)AgentProject.fromChat(to)==project else AgentProject.fromChat(to)==null&&runCatching{URI(to).rawPath.matches(Regex("^/c/(?!new$)[A-Za-z0-9_-]+/?$"))}.getOrDefault(false)
}
internal object ProjectTrackStore {
    val boards=mutableStateMapOf<String,ProjectBoard>()
    private var loaded=false
    private fun prefs(c:Context)=c.getSharedPreferences("project_tracking_v3",Context.MODE_PRIVATE)
    fun load(c:Context){
        if(loaded)return
        loaded=true
        runCatching{
            val a=JSONArray(prefs(c).getString("boards","[]"))
            for(i in 0 until minOf(a.length(),64)){
                val o=a.getJSONObject(i);val m=o.getJSONArray("members")
                val members=(0 until minOf(m.length(),12)).map{j->val x=m.getJSONObject(j)
                    ProjectMember(x.getString("alias"),x.optString("tab"),x.optString("url"),ProjectMark.valueOf(x.getString("mark")),x.optString("lastTurn"),runCatching{ProjectDispatch.valueOf(x.optString("dispatch","MANUAL"))}.getOrDefault(ProjectDispatch.UNCERTAIN).let{if(it==ProjectDispatch.SENDING)ProjectDispatch.UNCERTAIN else it})}
                val board=ProjectBoard(o.getString("root"),o.getString("url"),o.optString("link"),o.optInt("round",1),ProjectMode.valueOf(o.getString("mode")),true,members,o.optBoolean("notified"),runCatching{ProjectReview.valueOf(o.optString("review","NONE"))}.getOrDefault(ProjectReview.UNCERTAIN).let{if(it==ProjectReview.SENDING)ProjectReview.UNCERTAIN else it},o.optBoolean("safetyStopped",false))
                boards[board.root]=board
            }
        }.onFailure{boards.clear()}
    }
    private fun persist(c:Context,durable:Boolean=false):Boolean{
        val a=JSONArray()
        for(b in boards.values){
            val m=JSONArray()
            for(x in b.members)m.put(JSONObject().put("alias",x.alias).put("tab",x.tab).put("url",x.url).put("mark",x.mark.name).put("lastTurn",x.lastTurn).put("dispatch",x.dispatch.name))
            a.put(JSONObject().put("root",b.root).put("url",b.url).put("link",b.link).put("round",b.round).put("mode",b.mode.name).put("members",m).put("notified",b.notified).put("review",b.review.name).put("safetyStopped",b.safetyStopped))
        }
        val edit=prefs(c).edit().putString("boards",a.toString())
        return if(durable)edit.commit() else {edit.apply();true}
    }
    fun set(c:Context,b:ProjectBoard){
        require(b.members.size<=12&&b.members.map{it.alias}.distinct().size==b.members.size)
        val existing=boards[b.root]
        boards[b.root]=if(existing?.safetyStopped==true)b.copy(paused=true,safetyStopped=true)else b;persist(c)
    }
    fun claimAssignment(c:Context,root:String,round:Int,alias:String):Boolean{
        val b=boards[root]?:return false
        val m=b.members.firstOrNull{it.alias==alias}?:return false
        if(b.round!=round||b.paused||b.safetyStopped||b.mode==ProjectMode.MANUAL||m.dispatch!=ProjectDispatch.QUEUED||!ProjectMessages.valid(b.link))return false
        boards[root]=b.copy(members=b.members.map{if(it.alias==alias)it.copy(dispatch=ProjectDispatch.SENDING)else it})
        if(!persist(c,true)){boards[root]=b.copy(paused=true,members=b.members.map{if(it.alias==alias)it.copy(dispatch=ProjectDispatch.UNCERTAIN)else it});return false}
        return true
    }
    fun finishAssignment(c:Context,root:String,round:Int,alias:String,url:String,confirmed:Boolean){
        val b=boards[root]?:return
        val m=b.members.firstOrNull{it.alias==alias}?:return
        if(b.round!=round||m.dispatch!=ProjectDispatch.SENDING)return
        val route=if(confirmed&&NativeChatInput.destination(m.url,url))url else m.url
        boards[root]=b.copy(paused=b.paused||!confirmed,members=b.members.map{if(it.alias==alias)it.copy(url=route,dispatch=if(confirmed)ProjectDispatch.SENT else ProjectDispatch.UNCERTAIN,mark=if(confirmed)ProjectMark.WORKING else ProjectMark.ERROR)else it})
        persist(c,true)
    }
    fun claimReview(c:Context,root:String,round:Int):Boolean{
        val b=boards[root]?:return false
        if(b.round!=round||!projectReviewEligible(b))return false
        boards[root]=b.copy(review=ProjectReview.SENDING)
        if(!persist(c,true)){boards[root]=b.copy(paused=true,review=ProjectReview.UNCERTAIN);return false}
        return true
    }
    fun finishReview(c:Context,root:String,round:Int,confirmed:Boolean){
        val b=boards[root]?:return
        if(b.round!=round||b.review!=ProjectReview.SENDING)return
        boards[root]=b.copy(review=if(confirmed)ProjectReview.SENT else ProjectReview.UNCERTAIN,paused=b.paused||!confirmed)
        persist(c,true)
    }
    fun safetyStop(c:Context,root:String){
        val b=boards[root]?:return
        if(!b.safetyStopped){boards[root]=b.copy(paused=true,safetyStopped=true);persist(c,true)}
    }
    fun transfer(c:Context,root:String,target:ProjectTab):Boolean{
        val b=boards[root]?:return false
        if(b.safetyStopped||!b.paused||b.review in setOf(ProjectReview.SENDING,ProjectReview.UNCERTAIN)||b.members.any{it.dispatch in setOf(ProjectDispatch.SENDING,ProjectDispatch.UNCERTAIN)}||!projectTransferRoute(b.url,target.url)||target.phase!="READY"||target.turn.isBlank()||b.members.any{it.tab==target.id}||rootFor(target.id)?.let{it!=root}==true)return false
        val next=b.copy(root=target.id,url=target.url,paused=true,members=b.members.map{if(it.dispatch==ProjectDispatch.QUEUED)it.copy(dispatch=ProjectDispatch.MANUAL)else it})
        boards.remove(root);boards[target.id]=next
        if(!persist(c,true)){boards.remove(target.id);boards[root]=b;return false}
        return true
    }
    fun rootFor(tab:String):String?=boards.values.firstOrNull{it.root==tab||it.members.any{m->m.tab==tab}}?.root
    fun diagnostic(root:String):JSONObject?=boards[root]?.let{b->JSONObject().put("round",b.round).put("mode",b.mode.name).put("paused",b.paused).put("linkPresent",b.link.isNotBlank()).put("review",b.review.name).put("safetyStopped",b.safetyStopped).put("members",JSONArray(b.members.map{m->JSONObject().put("alias",m.alias).put("tab",m.tab).put("state",m.mark.name).put("dispatch",m.dispatch.name).put("route",diagnosticRoute(m.url))}))}
    fun remove(c:Context,root:String){boards.remove(root);persist(c)}
    fun watches(tab:String,url:String)=boards.values.any{!it.paused&&(it.root==tab&&it.url==url||it.members.any{m->m.tab==tab&&m.url==url})}
    fun bind(c:Context,b:ProjectBoard,alias:String,t:ProjectTab):Boolean{
        if(!NativeChatInput.allowed(t.url)||t.id==b.root||t.url==b.url||boards.values.any{other->other.root==t.id||other.members.any{it.tab==t.id&&(other.root!=b.root||it.alias!=alias)}})return false
        val p=AgentProject.fromChat(b.url)
        if(p!=null&&AgentProject.fromChat(t.url)!=p)return false
        set(c,b.copy(members=b.members.map{if(it.alias==alias)it.copy(tab=t.id,url=t.url,mark=ProjectMark.WAITING,lastTurn=t.turn,dispatch=ProjectDispatch.MANUAL)else it},notified=false))
        return true
    }
    fun observe(c:Context,tab:String,url:String,turn:String,text:String,truncated:Boolean){
        if(AutomationSafetyStop.detected(text)){
            boards.values.firstOrNull{it.root==tab&&it.url==url||it.members.any{m->m.tab==tab&&(m.url==url||NativeChatInput.destination(m.url,url))}}?.let{if(!it.safetyStopped){safetyStop(c,it.root);Toast.makeText(c,"Güvenlik bildirimi: proje otomasyonu durduruldu.",Toast.LENGTH_LONG).show()}}
            return
        }
        if(truncated||turn.isBlank())return
        val own=boards[tab]?.takeIf{it.url==url&&!it.paused&&it.mode!=ProjectMode.MANUAL}
        if(own!=null&&own.link.isBlank())ProjectMessages.find(text)?.let{set(c,own.copy(link=it))}
        for(b in boards.values.toList()){
            if(b.paused||b.mode==ProjectMode.MANUAL)continue
            val m=b.members.firstOrNull{it.tab==tab&&it.lastTurn!=turn&&it.dispatch in setOf(ProjectDispatch.MANUAL,ProjectDispatch.SENT)&&(it.url==url||it.dispatch==ProjectDispatch.SENT&&NativeChatInput.destination(it.url,url))}?:continue
            val mark=ProjectMessages.reported(text)
            if(mark==null){if(m.url!=url)set(c,b.copy(members=b.members.map{if(it.alias==m.alias)it.copy(url=url)else it}));continue}
            val next=b.copy(members=b.members.map{if(it.alias==m.alias)it.copy(url=url,mark=mark,lastTurn=turn)else it})
            val complete=projectAllReported(next)&&!next.notified
            set(c,next.copy(notified=next.notified||complete))
            if(complete)Toast.makeText(c,"Proje: tüm ajanlar sonuç bildirdi. GitHub doğrulaması için orkestratöre danış.",Toast.LENGTH_LONG).show()
            else if(mark==ProjectMark.ERROR||mark==ProjectMark.APPROVAL)Toast.makeText(c,m.alias+" · "+mark.label,Toast.LENGTH_LONG).show()
        }
    }
}
