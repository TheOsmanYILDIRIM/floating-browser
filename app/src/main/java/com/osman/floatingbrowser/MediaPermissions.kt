package com.osman.floatingbrowser

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.webkit.PermissionRequest
import android.widget.Toast
import java.net.URI
import java.util.Locale
import java.util.UUID

object MediaPolicy {
    fun permissions(resources:List<String>):List<String>? {
        if(resources.isEmpty())return null
        return resources.map { resource ->
            when(resource){
                PermissionRequest.RESOURCE_AUDIO_CAPTURE -> Manifest.permission.RECORD_AUDIO
                PermissionRequest.RESOURCE_VIDEO_CAPTURE -> Manifest.permission.CAMERA
                else -> return null
            }
        }.distinct()
    }
    fun canReuse(approved:Set<String>,requested:List<String>,activeMask:Int,requiredMask:Int):Boolean =
        requested.isNotEmpty()&&requested.all{it in approved}&&requiredMask!=0&&(activeMask and requiredMask)==requiredMask
    fun origin(value:String):String? = runCatching {
        val u=URI(value)
        if(!u.scheme.equals("https",ignoreCase=true)||u.host.isNullOrBlank()||u.rawUserInfo!=null||
            u.port==0||u.port>65535)return null
        val port=if(u.port==-1||u.port==443)"" else ":"+u.port
        "https://"+u.host.lowercase(Locale.ROOT)+port
    }.getOrNull()
}

object RememberedMedia {
    private fun prefs(c:android.content.Context)=c.getSharedPreferences("site_media_permissions",0)
    fun allows(c:android.content.Context,origin:String,permissions:List<String>):Boolean =
        permissions.isNotEmpty()&&MediaPolicy.origin(origin)==origin&&permissions.all{prefs(c).getBoolean(origin+"|"+it,false)}
    fun remember(c:android.content.Context,origin:String,permissions:List<String>){
        if(MediaPolicy.origin(origin)!=origin)return
        val e=prefs(c).edit()
        permissions.filter{it==Manifest.permission.CAMERA||it==Manifest.permission.RECORD_AUDIO}.forEach{e.putBoolean(origin+"|"+it,true)}
        e.apply()
    }
    fun clear(c:android.content.Context){prefs(c).edit().clear().apply()}
}

// A single in-memory, expiring, document-scoped request. All methods run on the UI thread.
object MediaPermissionFlow {
    data class Pending(val id:String,val owner:String,val origin:String,val permissions:List<String>,
                       val answer:(Boolean,Boolean)->Boolean)
    var current:Pending?=null
        private set
    private val handler=Handler(Looper.getMainLooper())
    private var timer:Runnable?=null
    var closeUi:(()->Unit)?=null
    fun begin(owner:String,origin:String,permissions:List<String>,answer:(Boolean,Boolean)->Boolean):String? {
        if(current!=null)return null
        val id=UUID.randomUUID().toString()
        current=Pending(id,owner,origin,permissions,answer)
        timer=Runnable{finish(id,false)}.also{handler.postDelayed(it,90000)}
        return id
    }
    fun finish(id:String,allow:Boolean,webCanceled:Boolean=false):Boolean {
        val p=current?.takeIf{it.id==id}?:return false
        current=null
        timer?.let{handler.removeCallbacks(it)};timer=null
        val close=closeUi;closeUi=null
        return try{p.answer(allow,webCanceled)}finally{close?.invoke()}
    }
    fun cancel(owner:String,webCanceled:Boolean=false){
        current?.takeIf{it.owner==owner}?.let{finish(it.id,false,webCanceled)}
    }
    fun cancelAll(){current?.let{finish(it.id,false)}}
}

// Real foreground Activity: Android's while-in-use permissions cannot be acquired by a
// background overlay Service. Promote the already-running service while this Activity
// is visible, before granting the WebView request.
class MediaPermissionActivity:Activity(){
    private val ticket get()=intent.getStringExtra("ticket").orEmpty()
    private var approved=false
    private var waiting=false
    private var rememberChoice=false
    private var resumed=false
    private var dialog:AlertDialog?=null
    private val close:()->Unit={if(!isFinishing)finish()}
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        val p=MediaPermissionFlow.current?.takeIf{it.id==ticket}
        if(p==null){finish();return}
        MediaPermissionFlow.closeUi=close
        approved=savedInstanceState?.getBoolean("approved")?:false
        waiting=savedInstanceState?.getBoolean("waiting")?:false
        rememberChoice=savedInstanceState?.getBoolean("rememberChoice")?:false
        if(!approved&&RememberedMedia.allows(this,p.origin,p.permissions)){
            approve(p,false)
        }
        if(!approved){
            val labels=p.permissions.map{if(it==Manifest.permission.CAMERA)tr("Kamera","Camera") else tr("Mikrofon","Microphone")}
            dialog=AlertDialog.Builder(this)
                .setTitle(if(isTurkishUi())labels.joinToString(" ve ")+" izni" else labels.joinToString(" and ")+" permission")
                .setMessage(if(isTurkishUi())p.origin+" sitesine "+labels.joinToString(" ve ")+" erişimi verilsin mi? Her zaman seçeneği yalnızca bu site ve istenen cihazlar için hatırlanır. Android izni yine gereklidir." else "Allow "+p.origin+" to access "+labels.joinToString(" and ")+"? Always allow is remembered only for this site and the requested devices. Android permission is still required.")
                .setNegativeButton(tr("Reddet","Deny")){_,_->MediaPermissionFlow.finish(ticket,false)}
                .setPositiveButton(tr("Her zaman izin ver","Always allow")){_,_->approve(p,true)}
                .setNeutralButton(tr("Bu kez","This time")){_,_->approve(p,false)}
                .setOnCancelListener{MediaPermissionFlow.finish(ticket,false)}
                .create()
            dialog?.show()
        }
    }
    private fun approve(p:MediaPermissionFlow.Pending,remember:Boolean){
        approved=true;rememberChoice=remember
        val missing=p.permissions.filter{checkSelfPermission(it)!=PackageManager.PERMISSION_GRANTED}
        if(missing.isNotEmpty()){waiting=true;requestPermissions(missing.toTypedArray(),41)}
        else window.decorView.post{maybeComplete()}
    }
    override fun onResume(){super.onResume();resumed=true;window.decorView.post{maybeComplete()}}
    override fun onPause(){resumed=false;super.onPause()}
    override fun onWindowFocusChanged(hasFocus:Boolean){super.onWindowFocusChanged(hasFocus);if(hasFocus)window.decorView.post{maybeComplete()}}
    private fun maybeComplete(){
        if(isFinishing||!resumed||!hasWindowFocus()||!approved||waiting)return
        val p=MediaPermissionFlow.current?.takeIf{it.id==ticket}
        if(p==null){finish();return}
        val allowed=p.permissions.all{checkSelfPermission(it)==PackageManager.PERMISSION_GRANTED}
        if(allowed&&rememberChoice)RememberedMedia.remember(this,p.origin,p.permissions)
        if(!MediaPermissionFlow.finish(ticket,allowed)&&allowed)
            Toast.makeText(this,tr("Kamera veya mikrofon erişimi başlatılamadı.","Could not start camera or microphone access."),Toast.LENGTH_LONG).show()
        finish()
    }
    override fun onRequestPermissionsResult(requestCode:Int,permissions:Array<out String>,grantResults:IntArray){
        super.onRequestPermissionsResult(requestCode,permissions,grantResults)
        if(requestCode==41){waiting=false;window.decorView.post{maybeComplete()}}
    }
    override fun onSaveInstanceState(outState:Bundle){super.onSaveInstanceState(outState);outState.putBoolean("approved",approved);outState.putBoolean("waiting",waiting);outState.putBoolean("rememberChoice",rememberChoice)}
    override fun onDestroy(){
        if(MediaPermissionFlow.closeUi===close)MediaPermissionFlow.closeUi=null
        if(isFinishing)MediaPermissionFlow.finish(ticket,false)
        dialog?.setOnCancelListener(null);dialog?.dismiss()
        super.onDestroy()
    }
}
