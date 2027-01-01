package com.osman.floatingbrowser

import org.json.JSONArray
import org.json.JSONObject

/** Strict natural-language envelope. Text outside it is never an instruction. */
internal object RelayProtocol {
    const val BEGIN="Senden şunları istiyorum:"
    const val END="İsteklerim bu kadar."
    const val HELP="Kullanabileceğim istekleri bana göster."
    const val LOOP="N saniye sonra bana tekrar yaz."
    data class Batch(val commands:List<AgentTeamProtocol.Command>,val loop:String?)
    private val address=Regex("^(A[123])['’](?:e|ye) (.+)$")
    private val owner=Regex("^(A[123])['’](?:in|nin|ün) (.+)$")
    private val seconds=Regex("^([1-9][0-9]{0,3}) saniye sonra bana tekrar yaz\\.$")
    private val wait=Regex("^(A[123](?: ve A[123]|, A[123]){0,2}) bitince (?:cevabını|cevaplarını) bana ilet\\.$")
    private fun cmd(op:String,id:String?=null,field:String?=null,value:String=""):AgentTeamProtocol.Command{
        val data=JSONObject()
        if(id!=null)data.put("id",id)
        if(field!=null)data.put(field,value)
        return AgentTeamProtocol.Command(op,data)
    }
    // Markdown can collapse soft line breaks into a single visible paragraph.
    // Recover only an unambiguous, fixed single request. Never split free-form
    // task text or treat an inline/quoted example in prose as a command.
    private fun frameLines(text:String):List<String>{
        val lines=text.trimEnd().lines()
        val last=lines.lastOrNull().orEmpty()
        if(!last.startsWith(BEGIN+" ")||!last.endsWith(" "+END))return lines
        val body=last.removePrefix(BEGIN+" ").removeSuffix(" "+END)
        if(!seconds.matches(body)&&body !in setOf(HELP,"Döngüyü tamamla.","Döngüyü durdur.","Yanıtımı bekle."))return lines
        return lines.dropLast(1)+listOf(BEGIN,body,END)
    }
    fun hasEnvelope(text:String)=text.contains(BEGIN)||text.contains(END)
    fun parse(text:String,worker:Boolean):Batch?=runCatching{
        val lines=frameLines(text)
        require(lines.lastOrNull()==END&&lines.count{it==BEGIN}==1&&lines.count{it==END}==1)
        val start=lines.indexOf(BEGIN)
        require(lines.take(start).count{it.trimStart().startsWith("```")||it.trimStart().startsWith("~~~")}%2==0)
        // Markdown paragraphs may render with empty separator lines. Only
        // empty lines are ignored; command spelling and both fences stay exact.
        val rawBody=lines.subList(start+1,lines.lastIndex)
        require(rawBody.size in 1..26&&rawBody.sumOf{it.length}<=3500)
        val body=rawBody.filter{it.isNotEmpty()}
        require(body.size in 1..12&&body.distinct().size==body.size)
        val commands=mutableListOf<AgentTeamProtocol.Command>()
        val plans=JSONArray()
        val planOptions=mutableListOf<Triple<String,String,Any>>()
        var loop:String?=null
        for(line in body){
            require(line==line.trim()&&line.isNotBlank()&&line.none{it.isISOControl()})
            val timing=seconds.matchEntire(line)?.groupValues?.get(1)?.toInt()
            val action=when{
                timing!=null->{require(timing in 10..3600);"WAKE:"+timing}
                line=="Döngüyü tamamla."->"DONE"
                line=="Döngüyü durdur."->"STOP"
                line=="Yanıtımı bekle."->"NEED_USER"
                else->null
            }
            if(action!=null){require(loop==null);loop=action;continue}
            if(line==HELP){require(body.size==1);commands.add(cmd("HELP"));continue}
            if(worker){
                val prefixes=mapOf("Sonucumu ana sohbete ilet: " to "DONE","Ana sohbete beklediğimi söyle: " to "WAIT","Ana sohbete ilerleyemediğimi söyle: " to "BLOCKED","Ana sohbete şu bilgiyi ilet: " to "SIGNAL","Ana sohbete durduğumu söyle: " to "STOP")
                val prefix=prefixes.keys.singleOrNull{line.startsWith(it)}?:error("worker request")
                val note=line.removePrefix(prefix)
                require(note.length in 1..500&&commands.isEmpty())
                commands.add(cmd(prefixes.getValue(prefix),field="note",value=note));continue
            }
            val to=address.matchEntire(line)
            if(to!=null){
                val (id,request)=to.destructured
                val open=listOf("yeni sohbet aç ve şunu yapıştır: ","yeni sohbet aç, takip et ve şunu yapıştır: ").firstOrNull{request.startsWith(it)}
                if(open!=null){
                    val task=request.removePrefix(open);require(task.length in 1..500)
                    plans.put(JSONObject().put("id",id).put("role",id).put("task",task).put("ref","").put("allowLoop",open.contains("takip et")))
                    continue
                }
                val actions=mapOf("şunu yapıştır: " to "WAKE","yeni sohbette devam ettir: " to "HANDOFF","yeniden bağlan: " to "RECOVER")
                val prefix=actions.keys.singleOrNull{request.startsWith(it)}?:error("address")
                val note=request.removePrefix(prefix);require(note.length in 1..500)
                commands.add(cmd(actions.getValue(prefix),id,"note",note));continue
            }
            val own=owner.matchEntire(line)
            if(own!=null){
                val (id,request)=own.destructured
                val option=when{
                    request.startsWith("görev başlığını belirle: ")->"role" to request.removePrefix("görev başlığını belirle: ")
                    request.startsWith("kaynağını belirle: ")->"ref" to request.removePrefix("kaynağını belirle: ")
                    request.startsWith("başlamasını geciktir: ")->"delaySeconds" to (request.removePrefix("başlamasını geciktir: ").removeSuffix(" saniye").toInt())
                    request.startsWith("önce bitmesini beklediği ajanlar: ")->{
                        val value=request.removePrefix("önce bitmesini beklediği ajanlar: ")
                        require(value.matches(Regex("A[123](?: ve A[123])?")))
                        "after" to JSONArray(value.split(" ve "))
                    }
                    request.startsWith("başlangıç düşünme düzeyini ayarla: ")->"reasoning" to request.removePrefix("başlangıç düşünme düzeyini ayarla: ")
                    else->null
                }
                if(option!=null){require(planOptions.none{it.first==id&&it.second==option.first});planOptions.add(Triple(id,option.first,option.second));continue}
                val kinds=mapOf("durumunu bana ilet." to "STATUS","son cevabını bana ilet." to "REPLY","hata kayıtlarını bana ilet." to "ERROR","gönderim kayıtlarını bana ilet." to "LOG","ekranını bana göster." to "SCREEN","taslağını bana ilet." to "DRAFT","bağlantı durumunu bana ilet." to "NETWORK","arayüz durumunu bana ilet." to "UI")
                val kind=kinds[request]
                val c=when{
                    kind!=null->cmd("INSPECT",id,"kind",kind)
                    request=="sekmesini kapat."->cmd("CLOSE",id)
                    request=="görevini durdur."->cmd("STOP",id)
                    request.startsWith("başlığını değiştir: ")->cmd("RENAME",id,"title",request.removePrefix("başlığını değiştir: ")).also{require(AgentTeamProtocol.title(it)!=null)}
                    request.startsWith("düşünme düzeyini ayarla: ")->cmd("REASON",id,"level",request.removePrefix("düşünme düzeyini ayarla: ")).also{require(AgentTeamProtocol.reasoning(it)!=null)}
                    else->error("owner")
                }
                commands.add(c);continue
            }
            val group=wait.matchEntire(line)
            if(group!=null){
                val ids=Regex("A[123]").findAll(group.groupValues[1]).map{it.value}.toList()
                require(ids.distinct().size==ids.size)
                commands.add(AgentTeamProtocol.Command("WAIT",JSONObject().put("ids",JSONArray(ids))));continue
            }
            commands.add(when(line){
                "Ajanların durumunu bildir."->cmd("INSPECT",field="kind",value="TABS")
                "Tüm cevapları bana ilet."->cmd("WAIT")
                "Tamamlanan sekmeleri kapat."->cmd("CLOSE")
                "Tüm görevleri durdur."->cmd("STOP")
                "Bütün görevler tamamlandı."->cmd("DONE")
                else->error("request")
            })
        }
        require(planOptions.isEmpty()||plans.length()>0)
        if(plans.length()>0){
            for((id,field,value) in planOptions){
                val matches=(0 until plans.length()).map{plans.getJSONObject(it)}.filter{it.getString("id")==id}
                require(matches.size==1)
                matches.single().put(field,value)
            }
            val c=AgentTeamProtocol.Command("PLAN",JSONObject().put("agents",plans))
            require(AgentTeamProtocol.plan(c)!=null)
            commands.add(0,c)
        }
        require(commands.isNotEmpty()||loop!=null)
        // Reporting a terminal worker result and ending its own loop are
        // compatible. A terminal worker must never schedule another wake.
        require(!(worker&&loop!=null&&loop !in setOf("DONE","STOP")&&commands.any{it.op in setOf("DONE","STOP","BLOCKED")}))
        Batch(commands,loop)
    }.getOrNull()
    // Passive-team queries/rejections with a loop must use its sole send path.
    // A rejected sibling cannot race the start with a separate composer send.
    fun retainedInventoryBatch(batch:Batch?,fresh:Boolean,wake:Boolean,starting:Boolean):Boolean =
        batch!=null&&batch.commands.isNotEmpty()&&
            batch.commands.none{it.op in setOf("PLAN","HELP","READY","DELETE")}&&
            (wake||fresh&&starting&&batch.loop?.startsWith("WAKE:")==true)
    // A verified wake authorizes eligible operations individually. An ineligible
    // sibling must not veto valid commands; each operation still passes handleTeam.
    // Never authorize privileged setup/help/identity/deletion through a wake.
    fun wakeBatchEligible(commands:List<AgentTeamProtocol.Command>,allows:(AgentTeamProtocol.Command)->Boolean):Boolean =
        commands.isNotEmpty()&&commands.none{it.op in setOf("PLAN","DELETE","READY","HELP")}&&commands.any(allows)
    fun canonical(batch:Batch?,key:String,step:Int?):String?{
        val action=batch?.loop?:return null
        if(!key.matches(Regex("[a-f0-9]{32}")))return null
        if(step==null&&!action.startsWith("WAKE:"))return null
        return if(step==null)"[FB_START:"+key+":"+action+"]" else "[FB_AGENT:"+key+":"+step+":"+action+"]"
    }
    fun envelope()="Gerekiyorsa yanıtın sonunda, kod bloğu dışında "+BEGIN+" satırını yaz; istekleri boş satırla ayır (en çok 12); "+END+" satırıyla bitir. Yetki sınırlarını ve gerçek onayları koru."
    fun loopHelp()="Önce bu turda yapabildiğin işi yap. Yalnız mevcut yetkili iş için gerçek bir sonraki kontrol gerekiyorsa, işlem veya bağımlılığın tahmini hazır olma süresini düşün; her turda aynı kısa aralığı isteme. İlerleme yoksa önceki beklemeye göre aralığı artır; tamamlanma yaklaştığında azalt. Sabit varsayılan süre yok. Tek bir istek: N saniye sonra bana tekrar yaz. (N yerine 10–3600 arasında uygun tam sayı). İş bittiyse Döngüyü tamamla. / Devam gereksiz veya mümkün değilse Döngüyü durdur. / Gerçek kullanıcı bilgisi veya onayı gerekiyorsa Yanıtımı bekle. Döngünün toplam süre ve adet sınırı yok; gerçek onayları atlama."
    fun workerHelp()="Sonucumu ana sohbete ilet: … / Ana sohbete beklediğimi söyle: … / Ana sohbete ilerleyemediğimi söyle: … / Ana sohbete şu bilgiyi ilet: … / Ana sohbete durduğumu söyle: … . Başka ajan veya alt sekme açma yetkin yok."
    fun rootHelp()="A1'e yeni sohbet aç ve şunu yapıştır: … / A2'ye yeni sohbet aç, takip et ve şunu yapıştır: … / A1'e şunu yapıştır: … / A1 ve A2 bitince cevaplarını bana ilet. / Ajanların durumunu bildir. / A1'in hata kayıtlarını bana ilet. / Tamamlanan sekmeleri kapat."
    fun fullHelp(worker:Boolean,project:Boolean)=envelope()+"\n"+loopHelp()+if(!project)"" else if(worker)"\n"+workerHelp() else "\n"+rootHelp()+"\nA1'in durumunu bana ilet. / A1'in son cevabını bana ilet. / A1'in gönderim kayıtlarını bana ilet. / A1'in ekranını bana göster. / A1'in taslağını bana ilet. / A1'in bağlantı durumunu bana ilet. / A1'in arayüz durumunu bana ilet. / A1'in görevini durdur. / A1'in sekmesini kapat. / A1'e yeni sohbette devam ettir: … / A1'e yeniden bağlan: … / A1'in başlığını değiştir: … / A1'in düşünme düzeyini ayarla: high / Tüm cevapları bana ilet. / Tüm görevleri durdur. / Bütün görevler tamamlandı. Açılış istekleri ve seçenekleri diğer isteklerden önce işlenir. İsteğe bağlı: A1'in görev başlığını belirle: Araştırmacı / A1'in kaynağını belirle: https://github.com/owner/repo / A2'nin başlamasını geciktir: 30 saniye / A2'nin önce bitmesini beklediği ajanlar: A1 ve A3 / A1'in başlangıç düşünme düzeyini ayarla: high . Kalıcı silme yok. Gönderim başarı kanıtı değildir."
}
