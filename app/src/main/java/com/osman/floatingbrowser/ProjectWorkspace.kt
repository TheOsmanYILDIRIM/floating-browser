package com.osman.floatingbrowser

import java.net.URI

internal enum class ProjectMode(val label:String) { AUTO("Otomatik takip"), SEMI("Yarı otomatik"), MANUAL("Manuel") }
internal enum class ProjectTaskState(val label:String) {
    WAITING("Bekliyor"), WORKING("Çalışıyor"), DONE("Tamamlandı"),
    ERROR("Hata oluştu"), APPROVAL("Onay bekliyor"), UNKNOWN("Doğrulanamadı")
}
internal data class ProjectLocation(val repository:String,val branch:String) {
    init {
        require(repository.matches(Regex("[A-Za-z0-9_.-]{1,100}/[A-Za-z0-9_.-]{1,100}")))
        require(repository.split('/').none{it=="."||it==".."})
        require(branch.matches(Regex("[A-Za-z0-9_-][A-Za-z0-9_.-]{0,99}"))&&!branch.contains("..")&&!branch.endsWith("."))
    }
    val web get()="https://github.com/$repository/blob/$branch/.fb"
    fun raw(path:String):String {
        require(path=="Gorevler.md"||path.matches(Regex("Sonuclar/A[1-9][0-9]?\\.md")))
        return "https://raw.githubusercontent.com/$repository/$branch/.fb/$path"
    }
}
internal data class ProjectAssignment(val agent:String,val task:String)
internal data class ProjectTasks(val round:Int,val assignments:List<ProjectAssignment>)
internal data class ProjectResult(val round:Int,val state:ProjectTaskState)
internal object ProjectMarkdown {
    private val agent=Regex("^### (A[1-9][0-9]?)$")
    private val round=Regex("^Çalışma turu: ([1-9][0-9]{0,5})$")
    private fun lines(text:String):List<String> {
        require(text.length<=128000)
        return text.lineSequence().map{it.trim()}.toList()
    }
    private fun roundOf(lines:List<String>):Int {
        val matches=lines.mapNotNull{round.matchEntire(it)?.groupValues?.get(1)?.toIntOrNull()}
        require(matches.size==1){"Çalışma turu eksik veya belirsiz"}
        return matches.single()
    }
    fun tasks(text:String):ProjectTasks {
        val lines=lines(text);val version=roundOf(lines)
        val assignments=mutableListOf<ProjectAssignment>()
        var name:String?=null
        val body=mutableListOf<String>()
        fun flush(){
            name?.let {
                require(body.any{line->line.isNotBlank()}){"Boş görev"}
                assignments.add(ProjectAssignment(it,body.joinToString("\n").trim()))
            }
            body.clear()
        }
        for(line in lines){
            val header=agent.matchEntire(line)
            if(header!=null){flush();name=header.groupValues[1]}
            else if(name!=null)body.add(line)
        }
        flush()
        require(assignments.isNotEmpty()&&assignments.size<=12&&assignments.map{it.agent}.distinct().size==assignments.size)
        return ProjectTasks(version,assignments)
    }
    fun result(text:String,expectedAgent:String,expectedRound:Int):ProjectResult {
        val lines=lines(text)
        require(lines.firstOrNull{it.isNotBlank()}=="# $expectedAgent")
        val version=roundOf(lines)
        require(version==expectedRound){"Eski çalışma turu"}
        val statuses=lines.filter{it.startsWith("Durum: ")}
        require(statuses.size==1)
        val state=ProjectTaskState.values().firstOrNull{it.label==statuses.single().removePrefix("Durum: ")}?:error("Bilinmeyen durum")
        return ProjectResult(version,state)
    }
    fun allDone(tasks:ProjectTasks,results:Map<String,ProjectResult>)=
        tasks.assignments.isNotEmpty()&&tasks.assignments.all{results[it.agent]?.let{r->r.round==tasks.round&&r.state==ProjectTaskState.DONE}==true}
}
internal object ProjectMessages {
    const val GUIDE="https://github.com/TheOsmanYILDIRIM/floating-browser/blob/v3-project-workspace/Vault/FloatingBrowser/Orkestrator.md"
    fun setup()="Mevcut konuşmamıza göre projeyi planla. Orkestratör rehberini incele: $GUIDE. Depoyu bilmiyorsan sor. Dosyaları hazırla, görev dosyasının bağlantısını paylaş ve çalıştırma onayımı bekle."
    fun agent(project:ProjectLocation,id:String)="GitHub'daki $id görevlerini incele: "+project.web+"/Gorevler.md. Ajan rehberini oku: "+GUIDE.substringBeforeLast('/')+"/Ajan.md. Sonuçlarını kendi dosyana kaydet."
    fun review(project:ProjectLocation)="Ajanların güncel sonuçlarını incele: "+project.web+"/Sonuclar. Yeni görev gerekli mi? Kararını ve varsa görevleri GitHub'a kaydet."
    fun parseLocation(link:String):ProjectLocation?=runCatching{
        val u=URI(link.trim());require(u.scheme=="https"&&u.host=="github.com"&&u.rawUserInfo==null&&u.port in listOf(-1,443))
        val p=u.path.split('/').filter{it.isNotBlank()}
        require(p.size==6&&p[2]=="blob"&&p[4]==".fb"&&p[5]=="Gorevler.md")
        ProjectLocation(p[0]+"/"+p[1],p[3])
    }.getOrNull()
}
