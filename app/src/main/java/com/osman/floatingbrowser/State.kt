package com.osman.floatingbrowser

import android.content.Context
import android.net.Uri
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.runtime.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.roundToInt

enum class Mode { FLOAT, MINI, FULL }
enum class Phase(val label: String) {
    IDLE("Boşta"), BUSY("Üretiyor"), READY("Sıra sende"), ACTION("Onay bekliyor"), ERROR("Hata"), UNKNOWN("Belirsiz")
}
internal fun dockDisplayPhase(phase:Phase,replyRevision:Int,readRevision:Int)=
    if(phase==Phase.READY&&replyRevision<=readRevision)Phase.IDLE else phase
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
    // The real WebView favicon, memory-only and scoped to the current origin.
    var siteIcon by mutableStateOf<SiteIcon?>(null)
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
    var agentParent by mutableStateOf("")
    var agentAlias by mutableStateOf("")
    var agentRole by mutableStateOf("")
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
    val floating:Position=Position(.5f,.4f)
) {
    fun normalized()=copy(miniSize=miniSize.coerceIn(52,120),miniOpacity=miniOpacity.coerceIn(.10f,1f),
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
        val common=WindowAppearance(if(p.getBoolean("oneHandLayout",false))p.getBoolean("bottomBar",true)else true,p.getInt("miniSize",76),p.getFloat("miniOpacity",1f))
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
            .putFloat("miniOpacity",value.miniOpacity).remove("reduceMiniDrawing")
            .putBoolean("sharedGeometry",true).putInt("zoom",value.zoom)
            .putFloat("width",value.width).putFloat("height",value.height).putFloat("opacity",value.opacity)
            .putFloat("floatX",value.floating.x).putFloat("floatY",value.floating.y).apply()
    }
}
fun miniTitle(title:String):String = title.trim().replace(Regex("(?i)\\s+[-–—|]\\s+ChatGPT$"),"").ifBlank{ui("Tarayıcı")}
const val MAX_LIVE_SESSIONS=4
fun orderedSessions(sessions:List<Session>):List<Session> = sessions.sortedByDescending{it.lastUsed}
fun phasePollDelay(phase:Phase,mode:Mode,conserve:Boolean=false):Long = when {
    phase==Phase.BUSY || phase==Phase.ACTION -> 1200L
    mode!=Mode.MINI -> 1800L
    phase==Phase.UNKNOWN -> 2400L
    conserve&&phase in setOf(Phase.IDLE,Phase.READY) -> 10000L
    else -> 5000L
}
/** Bounded attention feedback, independent from the chat monitor and hit geometry. */
internal object DockAttention {
    fun duration(previous:Phase,next:Phase):Int = when {
        previous==next -> 0
        next==Phase.READY -> 1450
        next==Phase.BUSY || next==Phase.ACTION || next==Phase.ERROR -> 700
        else -> 0
    }
    // Keep a steady, bounded halo and brighten only for the existing finite pulse.
    fun auraStrength(phase:Phase,fraction:Float):Float {
        val active=phase==Phase.BUSY||phase==Phase.READY||phase==Phase.ACTION||phase==Phase.ERROR
        return if(active)(.74f+.26f*pulse(phase,fraction)).coerceIn(0f,1f) else .28f
    }
    fun flash(phase:Phase,fraction:Float):Float {
        if(!fraction.isFinite()||fraction<=0f||fraction>=.42f||
            phase !in setOf(Phase.READY,Phase.BUSY,Phase.ACTION,Phase.ERROR))return 0f
        val t=fraction/.42f
        val wave=kotlin.math.sin(Math.PI*t).toFloat()
        return wave*wave*(1f-t*.55f)
    }
    fun flow(phase:Phase,fraction:Float):Float {
        if(!fraction.isFinite()||fraction<=0f||fraction>=1f||
            phase !in setOf(Phase.READY,Phase.BUSY,Phase.ACTION,Phase.ERROR))return 0f
        val w=kotlin.math.sin(Math.PI*fraction).toFloat()
        return w*w
    }
    fun pulse(phase:Phase,fraction:Float):Float {
        if(!fraction.isFinite()||fraction<=0f||fraction>=1f)return 0f
        if(phase !in setOf(Phase.READY,Phase.BUSY,Phase.ACTION,Phase.ERROR))return 0f
        val cycles=if(phase==Phase.READY)2 else 1
        val wave=kotlin.math.sin(Math.PI*fraction*cycles).toFloat()
        // Smooth start/end; the second READY pulse is slightly softer.
        return wave*wave*(1f-.30f*fraction)
    }
}
data class DockIconBounds(val left:Int,val top:Int,val size:Int){
    val centerX:Float get()=left+size/2f
    val centerY:Float get()=top+size/2f
    fun contains(x:Float,y:Float):Boolean=x>=left&&x<left+size&&y>=top&&y<top+size
}
data class DockGeometry(val main:Int,val width:Int,val height:Int,val icons:List<DockIconBounds>) {
    fun target(x:Float,y:Float):Int {
        // Draw and hit-test the very same layout. Main is also the drag fallback.
        return icons.indexOfFirst{it.contains(x,y)}.coerceAtLeast(0)
    }
    companion object {
        const val MAIN_ICON_RATIO=.85f
        const val SECONDARY_RATIO=.34f
        fun create(main:Int,minSlot:Int,gap:Int,count:Int,maxWidth:Int,maxHeight:Int):DockGeometry {
            val n=count.coerceIn(1,MAX_LIVE_SESSIONS)
            val w=maxWidth.coerceAtLeast(1);val h=maxHeight.coerceAtLeast(1)
            val m=main.coerceIn(1,minOf(w,h)).toFloat()
            val tiny=maxOf(kotlin.math.ceil(m*SECONDARY_RATIO), (minSlot-gap).coerceAtLeast(1).toFloat()).coerceAtMost(m)
            val radius=(m+tiny)/2f+gap.coerceAtLeast(0)
            val angles=when(n){2->listOf(0.0);3->listOf(-28.0,28.0);4->listOf(-54.0,0.0,54.0);else->emptyList()}
            // Coordinates relative to main center, each satellite follows the upper arc.
            val circles=mutableListOf(Triple(0f,0f,m))
            for(a in angles){
                val angle=a*Math.PI/180.0
                circles.add(Triple((radius*kotlin.math.sin(angle)).toFloat(),(-radius*kotlin.math.cos(angle)).toFloat(),tiny))
            }
            val left=circles.minOf{it.first-it.third/2f};val top=circles.minOf{it.second-it.third/2f}
            val right=circles.maxOf{it.first+it.third/2f};val bottom=circles.maxOf{it.second+it.third/2f}
            val scale=minOf(1f,w/(right-left),h/(bottom-top))
            val width=kotlin.math.ceil((right-left)*scale).toInt().coerceIn(1,w)
            val height=kotlin.math.ceil((bottom-top)*scale).toInt().coerceIn(1,h)
            val icons=circles.map{(x,y,diameter)->
                val size=(diameter*scale).roundToInt().coerceIn(1,minOf(width,height))
                DockIconBounds(((x-diameter/2f-left)*scale).roundToInt().coerceIn(0,width-size),
                    ((y-diameter/2f-top)*scale).roundToInt().coerceIn(0,height-size),size)
            }
            return DockGeometry(icons.first().size,width,height,icons)
        }
    }
}
object BrowserState {
    val sessions = mutableStateListOf<Session>()
    // Keep not-yet-restored and failed saved sessions in the existing workspace
    // payload, never in the live window list. A partial restore cannot erase them.
    private val pendingRestore=linkedMapOf<String,Session>()
    internal fun rememberRestore(items:List<Session>){items.forEach{if(sessions.none{s->s.id==it.id})pendingRestore[it.id]=it}}
    internal fun restored(id:String){pendingRestore.remove(id)}
    internal fun pending(id:String?)=id?.let{pendingRestore[it]}
    internal fun persistedSessions()=(sessions.toList()+pendingRestore.values).distinctBy{it.id}
    var dockPosition=Position(1f,.35f)
    fun loadDock(c:Context){
        val p=c.getSharedPreferences("sessions",0)
        dockPosition=Position(p.getFloat("dockX",1f),p.getFloat("dockY",.35f))
    }
    internal fun encode(items:List<Session>):String {
        val a=JSONArray()
        items.forEach { s -> a.put(JSONObject().apply {
            put("lastUsed",s.lastUsed);put("id",s.id); put("url",s.url); put("title",s.title); put("mode",s.mode.name); put("restoreMode",s.restoreMode.name)
            put("mx",s.mini.x);put("my",s.mini.y);put("fx",s.floating.x);put("fy",s.floating.y)
            put("w",s.width);put("h",s.height);put("zoom",s.zoom);put("desktop",s.desktop);put("opacity",s.opacity)
            put("agentParent",s.agentParent);put("agentAlias",s.agentAlias);put("agentRole",s.agentRole)
        }) }
        return a.toString()
    }
    fun store(c: Context) {
        c.getSharedPreferences("sessions",0).edit().putString("items",encode(persistedSessions())).putFloat("dockX",dockPosition.x).putFloat("dockY",dockPosition.y).apply()
    }
    fun saveWorkspace(c:Context){
        val items=persistedSessions()
        if(items.isNotEmpty())c.getSharedPreferences("sessions",0).edit().putString("savedWorkspace",encode(items)).apply()
    }
    /** Explicit close: persist resume snapshot and clear live state atomically before disposal. */
    internal fun saveAndClearWorkspace(c:Context):Boolean{
        val edit=c.getSharedPreferences("sessions",0).edit()
        val items=persistedSessions()
        if(items.isNotEmpty())edit.putString("savedWorkspace",encode(items))
        val saved=edit.putString("items","[]").putFloat("dockX",dockPosition.x).putFloat("dockY",dockPosition.y).commit()
        if(saved)pendingRestore.clear()
        return saved
    }
    fun restore(c:Context):List<Session> = decode(c.getSharedPreferences("sessions",0).getString("items","[]"))
    fun resumeCandidates(c:Context):List<Session> = orderedSessions(restore(c).ifEmpty{
        decode(c.getSharedPreferences("sessions",0).getString("savedWorkspace","[]"))
    })
    internal fun decode(raw:String?):List<Session> = runCatching{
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
                agentParent=o.optString("agentParent").take(128)
                agentAlias=o.optString("agentAlias").take(2)
                agentRole=o.optString("agentRole").take(48)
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

/** UI-only metadata: do not modify the validated chat phase state machine. */
data class SiteIcon(val image:ImageBitmap,val lightPlate:Boolean)
fun miniPhaseText(phase:Phase)=ui(when(phase){
    Phase.BUSY->"Üretiyor"
    Phase.READY->"Hazır"
    Phase.ACTION->"Onay"
    Phase.ERROR->"Hata"
    Phase.IDLE->"Boşta"
    Phase.UNKNOWN->"Belirsiz"
})

/** Preserve the saved session if a failed renderer has no usable current address. */
internal fun recoveryPageUrl(current:String?,saved:String):String = current?.takeIf{it.startsWith("https://")||it.startsWith("http://")}?:saved
