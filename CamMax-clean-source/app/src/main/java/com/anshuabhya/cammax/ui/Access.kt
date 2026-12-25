package com.anshuabhya.cammax.ui

import android.Manifest
import android.content.*
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.anshuabhya.cammax.CameraModel

class Access(private val ctx:Context,private val model:CameraModel) {
    var launch:(String)->Unit={}
    private var pending:((Boolean)->Unit)?=null
    private var denied by mutableStateOf(false)
    private var silent=false
    private var permission=""
    fun has(name:String)=ctx.checkSelfPermission(name)==PackageManager.PERMISSION_GRANTED
    fun audio(recording:Boolean,next:(Boolean)->Unit) {
        if(pending!=null) return
        if(has(Manifest.permission.RECORD_AUDIO)) { next(true);return }
        pending=next
        permission=Manifest.permission.RECORD_AUDIO
        silent=recording
        if(model.prefs.value.flag("micDenied")) denied=true else launch(permission)
    }
    fun bluetooth(next:(Boolean)->Unit) {
        if(pending!=null) return
        if(Build.VERSION.SDK_INT<31 || has(Manifest.permission.BLUETOOTH_CONNECT)) { next(true);return }
        pending=next
        silent=false
        permission=Manifest.permission.BLUETOOTH_CONNECT
        launch(permission)
    }
    private fun finish(value:Boolean?) {
        val cb=pending
        pending=null
        denied=false
        if(value!=null) cb?.invoke(value)
    }
    fun result() {
        if(pending==null) return
        if(permission==Manifest.permission.RECORD_AUDIO) model.set("micDenied",!has(permission))
        if(has(permission)) finish(true) else denied=true
    }
    @Composable fun Dialogs() {
        if(denied) AlertDialog(onDismissRequest={finish(null)},
            title={Text(if(silent) "Record without sound?" else "Permission needed")},
            text={Text(if(silent) "Microphone access is off. You can enable it in App settings."
                else "Allow access in Android App settings to use this input.")},
            confirmButton={TextButton(onClick={
                if(silent) { model.set("audio",false);finish(false) }
                else finish(null)
            }) { Text(if(silent) "Use silent video" else "Cancel") }},
            dismissButton={TextButton(onClick={
                finish(null)
                ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+ctx.packageName)))
            }) { Text("App settings") }})
    }
}
@Composable fun rememberAccess(model:CameraModel):Access {
    val ctx=LocalContext.current
    val gate=remember { Access(ctx,model) }
    val request=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { gate.result() }
    SideEffect { gate.launch={ request.launch(it) } }
    return gate
}
