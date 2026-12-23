package com.osman.floatingbrowser

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import java.net.URI
import java.util.Locale

object NavigationPolicy {
    private val chat=setOf("chatgpt.com","chat.openai.com")
    private val auth=setOf("auth.openai.com","auth0.openai.com","accounts.google.com","login.microsoftonline.com","login.live.com","appleid.apple.com")
    private fun parse(value:String):URI? = runCatching{URI(value)}.getOrNull()?.takeIf{
        it.scheme?.lowercase(Locale.ROOT) in setOf("http","https")&&!it.host.isNullOrBlank()&&it.rawUserInfo==null
    }
    fun webUrl(value:String)=parse(value)!=null
    fun external(source:String,target:String,gesture:Boolean):Boolean {
        if(!gesture)return false
        val from=parse(source)?.host?.lowercase(Locale.ROOT)?:return false
        val to=parse(target)?.host?.lowercase(Locale.ROOT)?:return false
        if(from==to||from in chat&&to in chat)return false
        // Keep explicit sign-in pages and their return navigation in the same cookie jar.
        if(to in auth||from in auth&&(to in chat||to=="colab.research.google.com"||to in auth))return false
        return true
    }
}

object ExternalBrowser {
    @Suppress("DEPRECATION")
    fun open(context:Context,url:String):Boolean {
        if(!NavigationPolicy.webUrl(url))return false
        val pm=context.packageManager
        val probe=Intent(Intent.ACTION_VIEW,Uri.parse("https://example.invalid/")).addCategory(Intent.CATEGORY_BROWSABLE)
        val browserMain=Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_BROWSER)
        val browserPackages=(pm.queryIntentActivities(browserMain,0).map{it.activityInfo.packageName}+
            pm.queryIntentActivities(probe,PackageManager.MATCH_DEFAULT_ONLY).map{it.activityInfo.packageName}.filter{pkg->
                // A generic HTTPS handler must also resolve a second unrelated domain.
                Intent(Intent.ACTION_VIEW,Uri.parse("https://example.org/")).addCategory(Intent.CATEGORY_BROWSABLE)
                    .setPackage(pkg).resolveActivity(pm)!=null
            })
            .distinct().filter{it!=context.packageName}
        val preferred=pm.resolveActivity(probe,PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        val candidates=browserPackages.map{pkg->
            Intent(Intent.ACTION_VIEW,Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)
                .setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }.filter{it.resolveActivity(pm)!=null}
        if(candidates.isEmpty())return false
        val chosen=candidates.firstOrNull{it.`package`==preferred}
        val launch=chosen?:if(candidates.size==1)candidates[0]else
            Intent.createChooser(candidates[0],tr("Tarayıcı seç","Choose browser"))
                .putExtra(Intent.EXTRA_INITIAL_INTENTS,candidates.drop(1).toTypedArray())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching{context.startActivity(launch);true}.getOrDefault(false)
    }
}
