package com.anshuabhya.cammax

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anshuabhya.cammax.ui.*
import com.anshuabhya.cammax.recording.Stage

class MainActivity : ComponentActivity() {
    private val model by viewModels<CameraModel>()
    private val permissions = buildList {
        add(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT <= 28) add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
    }.toTypedArray()

    private fun granted() = permissions.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    var volumeAction:(()->Unit)?=null
    override fun onKeyDown(keyCode:Int,event:android.view.KeyEvent):Boolean {
        if((keyCode==24 || keyCode==25) && volumeAction!=null) {
            if(event.repeatCount==0) volumeAction?.invoke()
            return true
        }
        return super.onKeyDown(keyCode,event)
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Ice, surface = Color(0xFF111820))) {
                var permitted by remember { mutableStateOf(granted()) }
                var active by remember { mutableStateOf(false) }
                LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
                    permitted = granted()
                    active = true
                }
                LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { model.cancelStart() }
                LifecycleEventEffect(Lifecycle.Event.ON_STOP) { active = false }
                LaunchedEffect(active) {
                    if(active) while(true) {
                        model.hot.value=thermal()
                        kotlinx.coroutines.delay(2000)
                    }
                }
                val stage by model.recorder.status.collectAsStateWithLifecycle()
                val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
                    permitted = granted()
                }
                val loaded by model.loaded.collectAsStateWithLifecycle()
                val ready by model.ready.collectAsStateWithLifecycle()
                val error by model.failure.collectAsStateWithLifecycle()
                val options by model.options.collectAsStateWithLifecycle()
                LaunchedEffect(permitted) { if (permitted) model.discover() }
                LaunchedEffect(model) {
                    model.messages.collect { Toast.makeText(this@MainActivity,it,Toast.LENGTH_SHORT).show() }
                }
                Box(Modifier.fillMaxSize().background(Color.Black),contentAlignment = Alignment.Center) {
                    when {
                        !permitted -> Column(Modifier.safeDrawingPadding().padding(28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("CamMax",style = MaterialTheme.typography.titleLarge,color = Color.White)
                            Text(if (Build.VERSION.SDK_INT <= 28) "Allow camera and storage to take photos in DCIM/Camera."
                                else "Allow camera access to preview and take photos.",color = Color.White)
                            Button(onClick = { if(granted()) permitted=true else request.launch(permissions.filter {checkSelfPermission(it)!=PackageManager.PERMISSION_GRANTED}.toTypedArray()) }) { Text("Allow access") }
                            TextButton(onClick = {
                                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                            }) { Text("App settings") }
                        }
                        !active -> Unit
                        stage.stage != Stage.PHOTO -> VideoScreen(model,stage)
                        error != null -> Recovery(error.orEmpty(),model::discover)
                        !loaded || ready == null || options == null -> CircularProgressIndicator()
                        else -> Viewfinder(model,requireNotNull(ready),requireNotNull(options))
                    }
                }
            }
        }
    }
}
