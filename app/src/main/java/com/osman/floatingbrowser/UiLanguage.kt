package com.osman.floatingbrowser

import java.util.Locale

/** Turkish follows the device locale; English is the fallback. */
internal fun isTurkishUi():Boolean = Locale.getDefault().language.equals("tr",ignoreCase=true)
internal fun tr(turkish:String,english:String):String = if(isTurkishUi())turkish else english

/** Keep tab identifiers and persisted enum labels independent of display language. */
private val uiLabels=mapOf(
    "Ana sayfa" to "Home",
    "Favoriler" to "Favorites",
    "Oturumlar" to "Sessions",
    "Ayarlar" to "Settings",
    "Geçmiş" to "History",
    "Kayıtlı sayfalar" to "Saved pages",
    "İndirmeler" to "Downloads",
    "Tümü" to "All",
    "Aktif" to "Active",
    "Tamamlanan" to "Completed",
    "Hatalı" to "Failed",
    "Görseller" to "Images",
    "Videolar" to "Videos",
    "Ses" to "Audio",
    "Boşta" to "Idle",
    "Üretiyor" to "Generating",
    "Sıra sende" to "Your turn",
    "Onay bekliyor" to "Awaiting approval",
    "Hata" to "Error",
    "Belirsiz" to "Unknown",
    "Onay" to "Approval",
    "Tarayıcı" to "Browser",
    "Yanıt popup" to "Reply popup",
    "Genişlet" to "Expand",
    "Sadece renk" to "Indicator only",
    "Geri" to "Back",
    "Oturum" to "Sessions",
    "Küçült" to "Minimize",
    "Büyüt" to "Expand",
    "Yüzen" to "Float",
    "Menü" to "Menu",
    "Yaz" to "Write",
    "Görev" to "Task",
    "Hazır" to "Ready",
    "İndiriliyor" to "Downloading",
    "İptal ediliyor" to "Cancelling",
    "Tamamlandı" to "Completed",
    "Başarısız" to "Failed",
    "İptal edildi" to "Cancelled",
    "Medya" to "Media"
)
internal fun ui(label:String):String = if(isTurkishUi())label else uiLabels[label]?:label
