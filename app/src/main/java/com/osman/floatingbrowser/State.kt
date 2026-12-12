package com.osman.floatingbrowser

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.roundToInt

enum class Mode { FLOAT, MINI, FULL }
enum class Phase(val label: String) {
    IDLE("Boşta"), BUSY("Üretiyor"), READY("Sıra sende"), ACTION("Onay bekliyor"), ERROR("Hata"), UNKNOWN("Belirsiz")
}
fun clampedDrag(startX:Int,startY:Int,dx:Float,dy:Float,left:Int,top:Int,right:Int,bottom:Int,width:Int,height:Int):Pair<Int,Int> =
    (startX+dx.roundToInt()).coerceIn(left,(right-width).coerceAtLeast(left)) to
    (startY+dy.roundToInt()).coerceIn(top,(bottom-height).coerceAtLeast(top))

data class Position(val x: Float, val y: Float) {
    fun resolve(w: Int, h: Int, itemW: Int, itemH: Int): Pair<Int,Int> =
        (x.coerceIn(0f,1f) * (w-itemW).coerceAtLeast(0)).roundToInt() to
        (y.coerceIn(0f,1f) * (h-itemH).coerceAtLeast(0)).roundToInt()
    companion object {
        fun from(x: Int, y: Int, w: Int, h: Int, itemW: Int, itemH: Int) = Position(
            (x.toFloat()/(w-itemW).coerceAtLeast(1)).coerceIn(0f,1f),
            (y.toFloat()/(h-itemH).coerceAtLeast(1)).coerceIn(0f,1f))
    }
}
class Session(val id: String = UUID.randomUUID().toString(), start: String = "https://chatgpt.com/") {
    var url by mutableStateOf(start)
    var title by mutableStateOf("ChatGPT")
    var mode by mutableStateOf(Mode.FLOAT)
    var restoreMode=Mode.FLOAT
    var lastUsed by mutableLongStateOf(0L)
    var phase by mutableStateOf(Phase.UNKNOWN)
    var progress by mutableIntStateOf(0)
    var mini = Position(1f,.35f)
    var floating = Position(.5f,.4f)
    var width = .90f
    var height = .70f
    var zoom by mutableIntStateOf(100)
    var desktop by mutableStateOf(false)
    var opacity by mutableFloatStateOf(1f)
    var error by mutableStateOf("")
}
data class WindowAutomation(val minimizeOutside:Boolean=true,val expandOnReady:Boolean=true) {
    fun outside(mode:Mode,menuOpen:Boolean):Mode? =
        if(minimizeOutside && mode!=Mode.MINI && !menuOpen) Mode.MINI else null
    fun completion(previous:Phase,next:Phase,mode:Mode,restoreMode:Mode,pickerOpen:Boolean):Mode? =
        if(expandOnReady && previous!=Phase.READY && next==Phase.READY && mode==Mode.MINI && !pickerOpen)
            if(restoreMode==Mode.MINI) Mode.FLOAT else restoreMode
        else null
}
object AutomationSettings {
    var value by mutableStateOf(WindowAutomation())
        private set
    fun load(c:Context) {
        val p=c.getSharedPreferences("window_automation",0)
        value=WindowAutomation(p.getBoolean("minimizeOutside",true),p.getBoolean("expandOnReady",true))
    }
    fun save(c:Context,next:WindowAutomation) {
        value=next
        c.getSharedPreferences("window_automation",0).edit()
            .putBoolean("minimizeOutside",next.minimizeOutside)
            .putBoolean("expandOnReady",next.expandOnReady).apply()
    }
}
data class WindowAppearance(
    val bottomBar:Boolean=true,val miniSize:Int=76,val miniOpacity:Float=1f,
    val zoom:Int=100,val width:Float=.90f,val height:Float=.70f,val opacity:Float=1f,
    val floating:Position=Position(.5f,.4f),val deferOldMessages:Boolean=true
) {
    fun normalized()=copy(miniSize=miniSize.coerceIn(52,120),miniOpacity=miniOpacity.coerceIn(.35f,1f),
        zoom=PageZoom.clamp(zoom),width=width.coerceIn(.65f,1f),height=height.coerceIn(.35f,.95f),
        opacity=opacity.coerceIn(.45f,1f),floating=Position(floating.x.coerceIn(0f,1f),floating.y.coerceIn(0f,1f)))
    fun applyTo(s:Session){
        s.zoom=zoom;s.width=width;s.height=height;s.opacity=opacity;s.floating=floating
    }
    fun inherit(s:Session)=copy(zoom=s.zoom,width=s.width,height=s.height,opacity=s.opacity,floating=s.floating).normalized()
}
object AppearanceSettings {
    const val PREFS="window_appearance"
    var value by mutableStateOf(WindowAppearance())
        private set
    fun load(c:Context) {
        val p=c.getSharedPreferences(PREFS,0)
        val common=WindowAppearance(if(p.getBoolean("oneHandLayout",false))p.getBoolean("bottomBar",true)else true,p.getInt("miniSize",76),p.getFloat("miniOpacity",1f),deferOldMessages=p.getBoolean("deferOldMessages",true))
        if(!p.getBoolean("sharedGeometry",false)){
            // One-time migration: keep the most recently used existing window's settings.
            val previous=BrowserState.restore(c).maxByOrNull{it.lastUsed}
            save(c,if(previous!=null)common.inherit(previous) else common)
        }else{
            value=common.copy(zoom=p.getInt("zoom",100),width=p.getFloat("width",.9f),
                height=p.getFloat("height",.7f),opacity=p.getFloat("opacity",1f),
                floating=Position(p.getFloat("floatX",.5f),p.getFloat("floatY",.4f))).normalized()
            if(!p.getBoolean("oneHandLayout",false))save(c,value)
        }
    }
    fun save(c:Context,next:WindowAppearance) {
        value=next.normalized()
        c.getSharedPreferences(PREFS,0).edit()
            .putBoolean("oneHandLayout",true).putBoolean("bottomBar",value.bottomBar).putInt("miniSize",value.miniSize)
            .putFloat("miniOpacity",value.miniOpacity).putBoolean("deferOldMessages",value.deferOldMessages)
            .putBoolean("sharedGeometry",true).putInt("zoom",value.zoom)
            .putFloat("width",value.width).putFloat("height",value.height).putFloat("opacity",value.opacity)
            .putFloat("floatX",value.floating.x).putFloat("floatY",value.floating.y).apply()
    }
}
fun miniTitle(title:String):String = title.trim().replace(Regex("(?i)\\s+[-–—|]\\s+ChatGPT$"),"").ifBlank{"Tarayıcı"}
const val MAX_LIVE_SESSIONS=4
fun orderedSessions(sessions:List<Session>):List<Session> = sessions.sortedByDescending{it.lastUsed}
fun phasePollDelay(phase:Phase,mode:Mode):Long = when {
    phase==Phase.BUSY || phase==Phase.ACTION -> 1200L
    mode!=Mode.MINI -> 2400L
    phase==Phase.UNKNOWN -> 1500L
    else -> 2500L
}
data class DockGeometry(val main:Int,val slot:Int,val strip:Int,val width:Int,val height:Int,val count:Int) {
    fun target(x:Float,y:Float):Int {
        if(count<=1||y>=strip)return 0
        return (1+((x-(width-(count-1)*slot)/2f)/slot).toInt()).coerceIn(1,count-1)
    }
    companion object {
        fun create(main:Int,minSlot:Int,gap:Int,count:Int,maxWidth:Int,maxHeight:Int):DockGeometry {
            val n=count.coerceAtLeast(1)
            val m=main.coerceIn(1,minOf(maxWidth,maxHeight).coerceAtLeast(1))
            val slot=maxOf(m/5+gap,minSlot).coerceAtMost((maxWidth/(n-1).coerceAtLeast(1)).coerceAtLeast(1))
            val strip=if(n>1)minOf(slot,(maxHeight-m).coerceAtLeast(0))else 0
            return DockGeometry(m,slot,strip,maxOf(m,(n-1)*slot).coerceAtMost(maxWidth),m+strip,n)
        }
    }
}
object BrowserState {
    val sessions = mutableStateListOf<Session>()
    var dockPosition=Position(1f,.35f)
    fun loadDock(c:Context){
        val p=c.getSharedPreferences("sessions",0)
        dockPosition=Position(p.getFloat("dockX",1f),p.getFloat("dockY",.35f))
    }
    private fun encode(items:List<Session>):String {
        val a=JSONArray()
        items.forEach { s -> a.put(JSONObject().apply {
            put("lastUsed",s.lastUsed);put("id",s.id); put("url",s.url); put("title",s.title); put("mode",s.mode.name); put("restoreMode",s.restoreMode.name)
            put("mx",s.mini.x);put("my",s.mini.y);put("fx",s.floating.x);put("fy",s.floating.y)
            put("w",s.width);put("h",s.height);put("zoom",s.zoom);put("desktop",s.desktop);put("opacity",s.opacity)
        }) }
        return a.toString()
    }
    fun store(c: Context) {
        c.getSharedPreferences("sessions",0).edit().putString("items",encode(sessions.toList())).putFloat("dockX",dockPosition.x).putFloat("dockY",dockPosition.y).apply()
    }
    fun saveWorkspace(c:Context){
        if(sessions.isNotEmpty())c.getSharedPreferences("sessions",0).edit().putString("savedWorkspace",encode(sessions.toList())).apply()
    }
    fun restore(c:Context):List<Session> = decode(c.getSharedPreferences("sessions",0).getString("items","[]"))
    fun resumeCandidates(c:Context):List<Session> = orderedSessions(restore(c).ifEmpty{
        decode(c.getSharedPreferences("sessions",0).getString("savedWorkspace","[]"))
    })
    private fun decode(raw:String?):List<Session> = runCatching{
        val a=JSONArray(raw?:"[]")
        (0 until a.length()).map { i -> val o=a.getJSONObject(i)
            Session(o.getString("id"),o.getString("url")).apply {
                lastUsed=o.optLong("lastUsed",0L);title=o.optString("title","ChatGPT"); mode=Mode.valueOf(o.optString("mode","MINI"))
                restoreMode=Mode.valueOf(o.optString("restoreMode","FLOAT")).let{if(it==Mode.MINI)Mode.FLOAT else it}
                mini=Position(o.optDouble("mx",1.0).toFloat(),o.optDouble("my",.35).toFloat())
                floating=Position(o.optDouble("fx",.5).toFloat(),o.optDouble("fy",.4).toFloat())
                width=o.optDouble("w",.9).toFloat();height=o.optDouble("h",.7).toFloat()
                zoom=PageZoom.clamp(o.optInt("zoom",100)); desktop=o.optBoolean("desktop")
                opacity=o.optDouble("opacity",1.0).toFloat().coerceIn(.45f,1f)
            }
        }
    }.getOrDefault(emptyList())
}
fun normalizeUrl(text: String): String {
    val t=text.trim()
    val u=Uri.parse(t)
    if (u.scheme=="https" && !u.host.isNullOrBlank()) return t
    if (u.scheme=="http" && !u.host.isNullOrBlank()) return "https://"+t.substringAfter("://")
    if (!t.contains(" ") && t.contains(".") && !t.contains("://")) return "https://"+t
    return "https://www.google.com/search?q="+Uri.encode(t)
}
fun chatHost(host: String?) = host=="chatgpt.com" || host=="chat.openai.com"

/** A fresh native document challenge rejects delayed bridge/snapshot state. */
internal class PhaseChannel{
    var token=UUID.randomUUID().toString()
        private set
    private var sequence=-1L
    fun reset(){token=UUID.randomUUID().toString();sequence=-1L}
    fun accept(incoming:String,next:Long):Boolean{
        if(incoming!=token||next<0||next<sequence)return false
        sequence=next;return true
    }
}


/** Local, bounded monitor telemetry. Never stores URLs, text, cookies or message IDs. */
internal class MiniMonitorTrace{
    var requests=0L
    var callbacks=0L
    var events=0L
    var failures=0L
    var timeouts=0L
    private val history=ArrayDeque<String>()
    private var latest="Henüz örnek yok"
    private var mini="Henüz mini örnek yok"
    private var miniBusy="—"
    private var miniReady="—"
    fun record(event:String,mode:Mode,phase:Phase){
        val row=mode.name+" / "+phase.name+" / "+event
        if(history.lastOrNull()==row)return
        if(history.size>=12)history.removeFirst()
        history.addLast(row)
    }
    fun sample(d:JSONObject,published:String,mode:Mode){
        val state=d.optString("state").takeIf{v->Phase.entries.any{it.name==v}}?:"?"
        val pub=published.takeIf{v->Phase.entries.any{it.name==v}}?:"?"
        val role=d.optString("role").takeIf{it in setOf("user","assistant","none")}?: "?"
        fun bit(k:String)=if(d.optBoolean(k))"1" else "0"
        val row="DOM="+state+" / JS="+pub+" / rol="+role+
            "\nDur="+bit("stop")+" Akış="+bit("stream")+" Yazı="+bit("composer")+" Bitiş="+bit("terminal")+
            "\nÜretim="+bit("busySeen")+" Çıkarım="+bit("inferredBusy")+" Yanıt="+bit("responseSeen")+
            " Gizli="+bit("hidden")+"\nTarama="+d.optLong("scanCount").coerceAtLeast(0)+" Gönder="+d.optLong("sendCount").coerceAtLeast(0)
        latest=row
        if(mode==Mode.MINI){
            mini=row
            if(pub=="BUSY")miniBusy=row
            if(pub=="READY")miniReady=row
        }
    }
    fun report(phase:Phase,mode:Mode,acceptedAt:Long,now:Long):String =
        "Mini tanılama v2\nNative="+phase.name+" / "+mode.name+
        "\nSorgu="+requests+" Cevap="+callbacks+" Olay="+events+" Hata="+failures+" Aşım="+timeouts+
        "\nSon kabul="+(if(acceptedAt==0L)"yok" else ((now-acceptedAt).coerceAtLeast(0)/1000).toString()+" sn")+
        "\n\nSon örnek:\n"+latest+"\n\nSon mini örnek:\n"+mini+
        "\n\nMini BUSY:\n"+miniBusy+"\n\nMini READY:\n"+miniReady+
        "\n\nOlaylar:\n"+history.joinToString("\n")
}
