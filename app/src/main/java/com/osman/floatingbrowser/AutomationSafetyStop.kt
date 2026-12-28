package com.osman.floatingbrowser

/** Fail closed on known safety-block notices; never treat them as a completed task. */
internal object AutomationSafetyStop {
    private val notices=listOf("bu içerik güvenlik nedeniyle gösterilemiyor","this content cannot be displayed for safety reasons","this content is not available for safety reasons")
    fun detected(text:String)=notices.any{notice->text.lowercase(java.util.Locale.ROOT).contains(notice)}
}
