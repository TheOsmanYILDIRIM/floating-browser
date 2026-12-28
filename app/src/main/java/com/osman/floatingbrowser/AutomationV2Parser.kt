package com.osman.floatingbrowser

internal enum class V2Op { ASSIGN, MESSAGE, STOP_TASK, CLOSE, REPORT, DONE, WAIT, ERROR,
    LOOP_SET, LOOP_DONE, LOOP_STOP, STOP_AGENT_LOOP, LIST, READ }
internal data class V2Command(val line:Int,val op:V2Op,val target:Int?=null,val text:String="",
    val seconds:Int=0,val count:Int=10)
internal data class V2ParsedLine(val number:Int,val command:V2Command?=null,val error:String="")
internal data class V2AssistantTurn(val key:V2TurnKey,val completed:Boolean,val text:String,val userTurnId:String="")

/** Only completed assistant text passed by the trusted adapter is parsed.
 * One trailing envelope, plain commands only. Invalid lines do not poison other lines. */
internal object V2Parser {
    private val slot=Regex("^\\[A([123]) (GÖREV|MESAJ|DUR|KAPAT|LOOP DUR)](?: (.*))?$")
    private val report=Regex("^\\[0 MESAJ] (.+)$")
    private val status=Regex("^\\[DURUM (TAMAM|BEKLE|HATA)] (.+)$")
    private val loop=Regex("^\\[LOOP ([0-9]{1,4}|TAMAM|DUR)]$")
    private val read=Regex("^\\[OKU ([0-9]{1,6})(?: ([0-9]{1,2}))?]$")
    private fun marker(line:String):String {
        val v=line.trim()
        val plain=if(v.startsWith("**")&&v.endsWith("**")&&v.length>4)v.substring(2,v.length-2)else v
        return plain.replace('İ','I').replace('Ş','S')
    }
    fun parse(text:String,source:Int):List<V2ParsedLine>{
        require(source in 0..3)
        if(text.length>128_000)return listOf(V2ParsedLine(0,error="reply too large"))
        val lines=text.replace("\r\n","\n").trimEnd().split('\n')
        val starts=lines.indices.filter{marker(lines[it])=="ISTEKLER"}
        val ends=lines.indices.filter{marker(lines[it])=="ISTEKLER SONU"}
        if(starts.isEmpty()&&ends.isEmpty()){
            return if(lines.any{it.trimStart().matches(Regex("^\\[(?:A[123] |0 MESAJ|DURUM |LOOP |SOHBETLER|OKU ).*"))})
                listOf(V2ParsedLine(0,error="command outside envelope")) else emptyList()
        }
        if(starts.size!=1||ends.size!=1||ends.single()!=lines.lastIndex||starts.single()>=ends.single())
            return listOf(V2ParsedLine(0,error="invalid envelope"))
        val begin=starts.single()
        // Markdown fenced examples (including unclosed fences) never become instructions.
        var fence:Char?=null
        for(line in lines.take(begin)){
            val v=line.trimStart()
            val ch=when{v.startsWith("~~~")->'~';v.startsWith("\u0060\u0060\u0060")->'\u0060';else->null}
            if(ch!=null){if(fence==null)fence=ch else if(fence==ch)fence=null}
        }
        if(fence!=null||lines[begin].startsWith(" ")||lines[begin].startsWith("\t"))
            return listOf(V2ParsedLine(0,error="envelope in code"))
        val body=lines.subList(begin+1,lines.lastIndex)
        if(body.size>24||body.count{it.isNotBlank()}>12||body.sumOf{it.length}>12_000)
            return listOf(V2ParsedLine(0,error="request limit"))
        // An embedded fence makes the envelope ambiguous, so none of its lines execute.
        if(body.any{it.trimStart().startsWith("~~~")||it.trimStart().startsWith("\u0060\u0060\u0060")})
            return listOf(V2ParsedLine(0,error="code fence in envelope"))
        return body.mapIndexedNotNull{i,line->
            if(line.isBlank())null else {
                val n=i+1
                val c=if(line==line.trim()&&line.none{it.isISOControl()})command(line,n,source)else null
                if(c==null)V2ParsedLine(n,error="invalid or forbidden command") else V2ParsedLine(n,c)
            }
        }
    }
    private fun command(line:String,n:Int,source:Int):V2Command?{
        slot.matchEntire(line)?.let{m->
            if(source!=0)return null
            val target=m.groupValues[1].toInt()
            val op=when(m.groupValues[2]){
                "GÖREV"->V2Op.ASSIGN;"MESAJ"->V2Op.MESSAGE;"DUR"->V2Op.STOP_TASK
                "KAPAT"->V2Op.CLOSE;else->V2Op.STOP_AGENT_LOOP
            }
            val value=m.groupValues[3]
            if(op in setOf(V2Op.ASSIGN,V2Op.MESSAGE)){
                if(value.isBlank()||value.length>4000)return null
            }else if(value.isNotEmpty())return null
            return V2Command(n,op,target,value)
        }
        report.matchEntire(line)?.let{m->
            return if(source!=0&&m.groupValues[1].length<=4000)V2Command(n,V2Op.REPORT,0,m.groupValues[1])else null
        }
        status.matchEntire(line)?.let{m->
            if(source==0||m.groupValues[2].length>4000)return null
            val op=when(m.groupValues[1]){"TAMAM"->V2Op.DONE;"BEKLE"->V2Op.WAIT;else->V2Op.ERROR}
            return V2Command(n,op,source,m.groupValues[2])
        }
        loop.matchEntire(line)?.let{m->
            val value=m.groupValues[1]
            if(value=="TAMAM"||value=="DUR")return V2Command(n,if(value=="TAMAM")V2Op.LOOP_DONE else V2Op.LOOP_STOP,source)
            val secs=value.toInt()
            return if(secs in 10..3600)V2Command(n,V2Op.LOOP_SET,source,seconds=secs)else null
        }
        if(source!=0)return null
        if(line=="[SOHBETLER]")return V2Command(n,V2Op.LIST)
        read.matchEntire(line)?.let{m->
            val count=m.groupValues[2].toIntOrNull()?:10
            return if(count in 1..50)V2Command(n,V2Op.READ,m.groupValues[1].toInt(),count=count)else null
        }
        return null
    }
}
