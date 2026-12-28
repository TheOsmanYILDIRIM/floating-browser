package com.osman.floatingbrowser

import android.content.Context
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.apache.commons.text.StringSubstitutor
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal enum class PromptAction { INSERT, PREFIX, REPLACE }
internal data class PromptNode(val id:String,val name:String,val body:String)
internal data class PromptHookPlan(val prefix:String,val suffix:String){
    fun apply(input:String):String{
        val raw=input.trim()
        if(raw.isEmpty())return (prefix+suffix).trim()
        val start=if(raw.startsWith(prefix))"" else prefix
        val end=if(raw.endsWith(suffix))"" else suffix
        return (start+raw+end).trim()
    }
}
internal object PromptHookEngine{
    val keys=setOf("input","selected_text","clipboard","app","date")
    private val tokens=Regex("\\{(input|selected_text|clipboard|app|date)\\}")
    // Apache Commons Text: map-only lookup. No interpolator, nested lookup,
    // shell, network, system properties or expansion of user-provided values.
    fun render(template:String,variables:Map<String,String>):String{
        require(template.length<=8000){"Template too long"}
        val values=keys.associateWith{variables[it].orEmpty()}
        var size=template.length.toLong()
        for(match in tokens.findAll(template))size+=values.getValue(match.groupValues[1]).length-match.value.length
        require(size<=NativeChatInput.MAX_TEXT){"Expanded template too long"}
        return StringSubstitutor(values,"{","}",'\u0000')
            .setEnableSubstitutionInVariables(false)
            .setDisableSubstitutionInValues(true)
            .setValueDelimiter(null as String?)
            .replace(template)
    }
    fun wrap(template:String,input:String,variables:Map<String,String>):String{
        val rendered=render(template,variables+("input" to input)).trim()
        return if(template.contains("{input}"))rendered
            else if(rendered.isBlank())input else if(input.isBlank())rendered
            else rendered+"\n\n"+input
    }
    fun valid(name:String,body:String)=name.trim().length in 1..60&&body.isNotBlank()&&body.length<=8000
    fun hookAllowed(body:String)=!body.contains("{clipboard}")&&Regex("\\{input\\}").findAll(body).count()<=1
    // Automatic hooks are insertion-only wrappers so the web editor never
    // needs to replace or flatten its existing rich content or attachments.
    fun plan(body:String,url:String,date:String=java.time.LocalDate.now().toString()):PromptHookPlan{
        require(hookAllowed(body))
        val vars=mapOf("app" to java.net.URI(url).host.orEmpty(),"date" to date)
        val index=body.indexOf("{input}")
        if(index<0){val text=render(body,vars).trim();return PromptHookPlan(if(text.isEmpty())"" else text+"\n\n","")}
        return PromptHookPlan(render(body.substring(0,index),vars).trimStart().takeUnless{it.isBlank()}.orEmpty(),
            render(body.substring(index+7),vars).trimEnd().takeUnless{it.isBlank()}.orEmpty())
    }
}
internal object PromptHooks{
    val nodes=mutableStateListOf<PromptNode>()
    private val activeIds=mutableStateMapOf<String,String>()
    private var loaded=false
    private var storageReadOnly=false
    var changed:(()->Unit)?=null
    private fun prefs(c:Context)=c.getSharedPreferences("prompt_hooks_v1",0)
    fun scope(url:String):String?{
        if(!NativeChatInput.allowed(url))return null
        val uri=java.net.URI(url)
        return uri.host+uri.rawPath.orEmpty().trimEnd('/').ifEmpty{"/"}
    }
    fun active(url:String):PromptNode?{
        val id=scope(url)?.let{activeIds[it]}?:return null
        return nodes.firstOrNull{it.id==id&&PromptHookEngine.hookAllowed(it.body)}
    }
    fun globalNodes()=nodes.filter{activeIds["global:"+it.id]==it.id&&PromptHookEngine.hookAllowed(it.body)}
    fun isGlobal(id:String)=activeIds["global:"+id]==id
    fun displayName(url:String):String?{
        if(scope(url)==null)return null
        val count=globalNodes().size
        return listOfNotNull(if(count>0)tr("$count genel","$count global")else null,active(url)?.name).joinToString(" · ").ifEmpty{null}
    }
    fun plan(url:String,extraSuffix:String=""):PromptHookPlan{
        if(scope(url)==null)return PromptHookPlan("","")
        val plans=(globalNodes()+listOfNotNull(active(url))).distinctBy{it.id}.map{PromptHookEngine.plan(it.body,url)}
        val prefix=plans.joinToString(""){it.prefix}
        val suffix=plans.asReversed().joinToString(""){it.suffix}+extraSuffix
        require(prefix.length+suffix.length<=16000){"Combined hooks too long"}
        return PromptHookPlan(prefix,suffix)
    }
    fun activateGlobal(c:Context,id:String,enabled:Boolean):Boolean{
        val key="global:"+id
        val next=activeIds.toMutableMap()
        if(!enabled)next.remove(key)else{
            val node=nodes.firstOrNull{it.id==id&&PromptHookEngine.hookAllowed(it.body)}?:return false
            if(key !in next&&next.size>=100)return false
            if((globalNodes().filterNot{it.id==id}+node).sumOf{it.body.length}>7000)return false
            next[key]=id
        }
        return persist(c,nodes.toList(),next)
    }
    fun load(c:Context){
        if(loaded)return
        loaded=true
        val p=prefs(c)
        val rawNodes=p.getString("nodes","[]").orEmpty()
        val rawActive=p.getString("active","{}").orEmpty()
        val parsed=runCatching{
            val a=JSONArray(rawNodes)
            require(a.length()<=100)
            val list=(0 until a.length()).map{i->
                val o=a.getJSONObject(i)
                PromptNode(o.getString("id"),o.getString("name"),o.getString("body")).also{
                    require(it.id.isNotBlank()&&PromptHookEngine.valid(it.name,it.body))
                }
            }
            require(list.map{it.id}.distinct().size==list.size)
            val active=JSONObject(rawActive)
            require(active.length()<=100)
            val ids=active.keys().asSequence().associateWith{key->active.getString(key)}
            list to ids.filterValues{id->list.any{it.id==id&&PromptHookEngine.hookAllowed(it.body)}}
        }
        parsed.onSuccess{(list,ids)->nodes.addAll(list);activeIds.putAll(ids)}.onFailure{
            storageReadOnly=!p.edit().putString("corrupt_nodes_backup",rawNodes).putString("corrupt_active_backup",rawActive).commit()
            android.widget.Toast.makeText(c,tr("Hook kaydı bozuk; eski kayıt korundu.","Hook storage is damaged; original record preserved."),android.widget.Toast.LENGTH_LONG).show()
        }
    }
    private fun persist(c:Context,list:List<PromptNode>,active:Map<String,String>):Boolean{
        if(storageReadOnly)return false
        val a=JSONArray();list.forEach{a.put(JSONObject().put("id",it.id).put("name",it.name).put("body",it.body))}
        val o=JSONObject();active.forEach{(k,v)->o.put(k,v)}
        if(!prefs(c).edit().putString("nodes",a.toString()).putString("active",o.toString()).commit())return false
        nodes.clear();nodes.addAll(list);activeIds.clear();activeIds.putAll(active);changed?.invoke();return true
    }
    fun save(c:Context,id:String?,name:String,body:String):Boolean{
        load(c)
        if(!PromptHookEngine.valid(name,body))return false
        val list=nodes.toMutableList();val i=list.indexOfFirst{it.id==id}
        val node=PromptNode(id?:UUID.randomUUID().toString(),name.trim(),body)
        if(i<0){if(id!=null||list.size>=100)return false;list.add(0,node)}else list[i]=node
        // Editing never silently changes the text injected into other chats.
        val active=if(id==null)activeIds.toMap()else activeIds.filterValues{it!=id}
        return persist(c,list,active)
    }
    fun delete(c:Context,id:String)=persist(c,nodes.filterNot{it.id==id},activeIds.filterValues{it!=id})
    fun activate(c:Context,url:String,id:String?):Boolean{
        if(recentChatKey(url)==null)return false
        val key=scope(url)?:return false
        val next=activeIds.toMutableMap()
        if(id==null)next.remove(key)else{
            if(nodes.none{it.id==id&&PromptHookEngine.hookAllowed(it.body)})return false
            if(key !in next&&next.size>=100)return false
            next[key]=id
        }
        return persist(c,nodes.toList(),next)
    }
}
@Composable internal fun PromptHookPanel(context:Context,url:String,draft:String,previewVariables:()->Map<String,String>,
    onApply:(PromptNode,PromptAction)->Unit,onClose:()->Unit){
    var search by remember{mutableStateOf("")}
    var editing by remember{mutableStateOf(false)}
    var editId by remember{mutableStateOf<String?>(null)}
    var name by remember{mutableStateOf("")}
    var body by remember{mutableStateOf("")}
    var selected by remember{mutableStateOf<PromptNode?>(null)}
    var deleting by remember{mutableStateOf(false)}
    var notice by remember{mutableStateOf("")}
    val active=PromptHooks.active(url)
    val current=selected
    fun edit(node:PromptNode?){editId=node?.id;name=node?.name.orEmpty();body=node?.body.orEmpty();editing=true;notice=""}
    fun reset(){editing=false;selected=null;deleting=false;notice=""}
    Surface(color=Ink,modifier=Modifier.fillMaxSize()){
        Column(Modifier.fillMaxSize().padding(8.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
            Row(verticalAlignment=Alignment.CenterVertically){
                if(editing||current!=null)TextButton(onClick={reset()},contentPadding=PaddingValues(4.dp)){Text("‹",fontSize=22.sp)}
                Text(if(editing)tr("Prompt düzenle","Edit prompt")else tr("Prompt ve Hook","Prompt & Hook"),fontSize=17.sp,fontWeight=FontWeight.SemiBold,modifier=Modifier.weight(1f))
                TextButton(onClick=onClose,contentPadding=PaddingValues(4.dp)){Text(tr("Kapat","Close"))}
            }
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)){
                if(editing){
                    OutlinedTextField(name,{name=it.take(60)},label={Text(tr("Ad","Name"))},singleLine=true,modifier=Modifier.fillMaxWidth())
                    OutlinedTextField(body,{body=it.take(8000)},label={Text(tr("Prompt","Prompt"))},minLines=4,maxLines=12,modifier=Modifier.fillMaxWidth())
                    Text("{input} · {selected_text} · {clipboard} · {app} · {date}",fontSize=11.sp,color=Muted)
                    Text(tr("Genel hook tüm sohbetlerde, yerel hook bu sohbette uygulanır. Düzenleme etkin hook'u kapatır.","Global hooks apply to all chats; local hooks apply to this chat. Editing disables an active hook."),fontSize=11.sp,color=Muted)
                }else if(current!=null){
                    Text(current.name,fontWeight=FontWeight.Bold,color=Accent)
                    Text(current.body,fontSize=13.sp)
                    if(deleting)Text(tr("Bu şablon silinsin mi?","Delete this template?"),color=Accent)
                    else{
                        val preview=runCatching{if(PromptHookEngine.hookAllowed(current.body))PromptHookEngine.plan(current.body,url).apply(draft) else PromptHookEngine.wrap(current.body,draft,previewVariables())}.getOrElse{tr("Şablon çok uzun.","Template is too long.")}
                        Text(tr("Hook önizleme","Hook preview"),color=Accent,fontSize=12.sp)
                        Text(preview.take(4000),fontSize=12.sp,color=Muted)
                        if(current.body.contains("{clipboard}"))Text(tr("Pano yalnız Ekle/Başa/Değiştir işlemlerinde okunur. Otomatik hook için kullanılamaz.","Clipboard is read only for explicit Insert/Prefix/Replace. Not available in automatic hooks."),fontSize=11.sp,color=Muted)
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)){
                            for((action,label) in listOf(PromptAction.INSERT to tr("Ekle","Insert"),PromptAction.PREFIX to tr("Başa","Prefix"),PromptAction.REPLACE to tr("Değiştir","Replace"))){
                                OutlinedButton(onClick={onApply(current,action)},modifier=Modifier.weight(1f),contentPadding=PaddingValues(4.dp)){Text(label,fontSize=12.sp)}
                            }
                        }
                        if(!PromptHookEngine.hookAllowed(current.body)&&!current.body.contains("{clipboard}"))Text(tr("Otomatik hook yalnız bir {input} alanı kullanabilir.","An automatic hook supports only one {input} placeholder."),fontSize=11.sp,color=Muted)
                        Text(tr("Otomatik hook: seçili metin ve pano okunmaz. Smart Loop komutları değişmez.","Automatic hooks do not read selections or clipboard. Smart Loop commands are unchanged."),fontSize=11.sp,color=Muted)
                        Button(onClick={if(PromptHooks.activate(context,url,current.id)){notice=tr("Hook etkin","Hook enabled")}else notice=tr("Mevcut sohbeti veya şablonu kontrol et.","Check the chat or template.")},enabled=recentChatKey(url)!=null&&PromptHookEngine.hookAllowed(current.body),modifier=Modifier.fillMaxWidth()){Text(tr("Bu sohbette Hook olarak kullan","Use as hook in this chat"))}
                        val global=PromptHooks.isGlobal(current.id)
                        OutlinedButton(onClick={if(PromptHooks.activateGlobal(context,current.id,!global))notice=tr("Genel hook güncellendi","Global hook updated")else notice=tr("Genel hook sınırını veya şablonu kontrol et.","Check global hook limit or template.")},enabled=global||PromptHookEngine.hookAllowed(current.body),modifier=Modifier.fillMaxWidth()){Text(if(global)tr("Tüm sohbetlerde kapat","Disable in all chats")else tr("Tüm sohbetlerde sürekli kullan","Always use in all chats"))}
                        Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){
                            TextButton(onClick={edit(current)}){Text(tr("Düzenle","Edit"))}
                            TextButton(onClick={edit(null);name=(current.name+tr(" kopya"," copy")).take(60);body=current.body}){Text(tr("Çoğalt","Duplicate"))}
                            TextButton(onClick={deleting=true}){Text(tr("Sil","Delete"))}
                        }
                    }
                }else{
                    val globals=PromptHooks.globalNodes()
                    if(globals.isNotEmpty())Text(tr("Sürekli etkin · tüm sohbetler","Always active · all chats"),color=Accent,fontSize=12.sp)
                    for(node in globals)Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        Text(node.name,modifier=Modifier.weight(1f).clickable{selected=node},maxLines=1,overflow=TextOverflow.Ellipsis)
                        TextButton(onClick={if(!PromptHooks.activateGlobal(context,node.id,false))notice=tr("Kaydedilemedi","Could not save")}){Text(tr("Kapat","Off"))}
                    }
                    if(active!=null)Surface(color=Panel,shape=RoundedCornerShape(10.dp)){
                        Row(Modifier.fillMaxWidth().padding(8.dp),verticalAlignment=Alignment.CenterVertically){
                            Column(Modifier.weight(1f)){Text(tr("Etkin Hook","Active hook"),fontSize=11.sp,color=Muted);Text(active.name,color=Accent,maxLines=1,overflow=TextOverflow.Ellipsis)}
                            TextButton(onClick={if(!PromptHooks.activate(context,url,null))notice=tr("Kaydedilemedi","Could not save")}){Text(tr("Kapat","Off"))}
                        }
                    }
                    OutlinedTextField(search,{search=it},singleLine=true,label={Text(tr("Prompt ara","Search prompts"))},modifier=Modifier.fillMaxWidth())
                    Button(onClick={edit(null)},modifier=Modifier.fillMaxWidth()){Text(tr("+ Yeni prompt","+ New prompt"))}
                    if(PromptHooks.nodes.isEmpty())Text(tr("Bir prompt kaydet. Tek dokunuşla taslağa ekle veya bu sohbet için Hook yap.","Save a prompt. Insert it into the draft or enable it as a hook for this chat."),fontSize=12.sp,color=Muted)
                    for(node in PromptHooks.nodes.filter{it.name.contains(search,true)||it.body.contains(search,true)}){
                        Surface(color=Panel,shape=RoundedCornerShape(10.dp),modifier=Modifier.fillMaxWidth().clickable{selected=node;notice=""}){
                            Column(Modifier.padding(10.dp)){Text((if(PromptHooks.isGlobal(node.id))"✦ " else "")+node.name,fontWeight=FontWeight.Medium);Text(node.body,fontSize=11.sp,color=Muted,maxLines=2,overflow=TextOverflow.Ellipsis)}
                        }
                    }
                }
            }
            if(notice.isNotBlank())Text(notice,fontSize=11.sp,color=Accent,maxLines=2)
            if(editing)Button(onClick={if(PromptHooks.save(context,editId,name,body)){reset()}else notice=tr("Adı ve promptu kontrol et.","Check name and prompt.")},enabled=PromptHookEngine.valid(name,body),modifier=Modifier.fillMaxWidth()){Text(tr("Kaydet","Save"))}
            if(deleting&&current!=null)Button(onClick={if(PromptHooks.delete(context,current.id))reset()else notice=tr("Silinemedi","Could not delete")},modifier=Modifier.fillMaxWidth()){Text(tr("Sil","Delete"))}
        }
    }
}
