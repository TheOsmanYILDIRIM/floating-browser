package com.osman.floatingbrowser

/** One natural scheduling request per fresh, authorized completed answer. */
internal object NaturalLoopProposal {
    const val MESSAGE="Floating Browser zamanlayıcısı: İstenen süre doldu. Önceki yetkili işi kontrol et."
    private val sentence=Regex("^([1-9][0-9]{0,3}) saniye sonra (?:tekrar kontrol edelim|bana tekrar yaz|tekrar yaz)\\.$")
    fun seconds(text:String):Int? {
        if(text.length>32000||AutomationSafetyStop.detected(text))return null
        val lines=text.trimEnd().lines()
        if(lines.isEmpty()||lines.last()!=lines.last().trim())return null
        val last=sentence.matchEntire(lines.last())?:return null
        if(lines.count{sentence.matches(it.trim())}!=1)return null
        var fence:Char?=null
        for(line in lines.dropLast(1)){
            val t=line.trimStart()
            val ch=when{t.startsWith("~~~")->'~';t.startsWith("\u0060\u0060\u0060")->'\u0060';else->null}
            if(ch!=null){if(fence==null)fence=ch else if(fence==ch)fence=null}
        }
        if(fence!=null)return null
        return last.groupValues[1].toIntOrNull()?.takeIf{it in 10..3600}
    }
}
