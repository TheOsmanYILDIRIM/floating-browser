package com.osman.floatingbrowser
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

object Picker {
    var callback:ValueCallback<Array<Uri>>?=null
    var finished:(()->Unit)?=null
    fun complete(value:Array<Uri>?){ val cb=callback;callback=null;cb?.onReceiveValue(value);val end=finished;finished=null;end?.invoke() }
}
class PickerActivity:ComponentActivity(){
    private val picker=registerForActivityResult(ActivityResultContracts.StartActivityForResult()){r ->
        val clip=r.data?.clipData
        val result=if(r.resultCode==Activity.RESULT_OK&&clip!=null)Array(clip.itemCount){clip.getItemAt(it).uri} else WebChromeClient.FileChooserParams.parseResult(r.resultCode,r.data)
        Picker.complete(result);finish()
    }
    override fun onCreate(savedInstanceState:Bundle?){super.onCreate(savedInstanceState)
        if(savedInstanceState==null) {
            val types=intent.getStringArrayExtra("types")?.filter{it.contains("/")&&!it.contains(",")}?.toTypedArray()?:emptyArray()
            val i=Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(if(types.size==1)types[0] else "*/*")
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE,intent.getBooleanExtra("multiple",false))
            if(types.size>1)i.putExtra(Intent.EXTRA_MIME_TYPES,types)
            runCatching{picker.launch(i)}.onFailure{Picker.complete(null);finish()}
        }
    }
}
