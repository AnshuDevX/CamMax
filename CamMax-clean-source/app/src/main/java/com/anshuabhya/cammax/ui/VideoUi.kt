package com.anshuabhya.cammax.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics as Key
import android.hardware.camera2.CameraManager
import android.media.*
import android.os.*
import android.view.*
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anshuabhya.cammax.CameraModel
import com.anshuabhya.cammax.MainActivity
import com.anshuabhya.cammax.inputChoice
import com.anshuabhya.cammax.key as modeKey
import com.anshuabhya.cammax.routeKey
import com.anshuabhya.cammax.durationForZoom
import com.anshuabhya.cammax.zoomAt
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.sp
import com.anshuabhya.cammax.imaging.Style
import com.anshuabhya.cammax.surfaceQuarter
import com.anshuabhya.cammax.audio.*
import com.anshuabhya.cammax.recording.*
import kotlinx.coroutines.*
import kotlin.math.*

private val Red = Color(0xFFFF585C)

@Composable
private fun Level(m: Meter) {
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant).padding(10.dp)) {
        Text(m.name.ifBlank { "Waiting for audio route" },color=MaterialTheme.colorScheme.onSurface,maxLines=1)
        if (m.warning.isNotEmpty()) Text(m.warning,color=Red)
        val db = 20*log10(maxOf(m.peak,.001f))
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Box(Modifier.weight(1f).height(5.dp).background(Color.DarkGray)) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(((db+60)/60).coerceIn(0f,1f))
                    .background(if (m.clip) Red else Ice))
            }
            Text(if (m.clip) "  CLIP" else "  ${db.roundToInt()} dBFS",color=if (m.clip) Red else Ice)
        }
        if (m.input.isNotEmpty()) Text(m.input,color=MaterialTheme.colorScheme.onSurface,style=MaterialTheme.typography.labelSmall)
        if (m.processing.isNotEmpty()) Text(m.processing,color=Ice,style=MaterialTheme.typography.labelSmall)
    }
}

@Composable
fun Toggle(label: String,value: Boolean,change: (Boolean)->Unit) {
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        Text(label,Modifier.weight(1f))
        Switch(value,change,Modifier.semantics { contentDescription=label })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoSetup(model:CameraModel,id:String,page:String,access:Access,close:()->Unit) {
    val ctx=LocalContext.current
    val p by model.prefs.collectAsStateWithLifecycle()
    val video by model.recorder.status.collectAsStateWithLifecycle()
    val voice by model.voicePrefs.collectAsStateWithLifecycle()
    Sheet(page,close) {
        if(page=="Video") {
            var modes by remember(id) { mutableStateOf<List<VideoMode>?>(null) }
            LaunchedEffect(id) { modes=runCatching { model.catalog(id).await() }.getOrDefault(emptyList()) }
            val list=modes.orEmpty()
            val selected=list.find { it.modeKey()==p.get("mode") }
            Toggle("Automatic quality",p.get("mode").isEmpty()) { auto ->
                if(auto) model.set("mode","") else list.firstOrNull()?.let {
                    model.set("mode",it.modeKey());model.set("bitrate",it.bitrate(.12f));model.set("slow",false)
                }
            }
            if(modes==null) CircularProgressIndicator()
            else if(list.isEmpty()) Text("No compatible recording mode for this camera.")
            else if(p.get("mode").isEmpty()) Text("Prefers 1080p at 30 fps. Chooses a supported alternative when needed.")
            else {
                Text("Resolution · Frame rate · Codec")
                Column(Modifier.heightIn(max=200.dp).verticalScroll(rememberScrollState())) {
                    list.forEach { m ->
                        FilterChip(m==selected,{
                            model.set("mode",m.modeKey())
                            model.set("bitrate",m.bitrate(.12f));model.set("slow",false)
                        },{Text(m.label)})
                    }
                }
                if(selected==null) Text("Choose a mode for this lens or use Automatic.")
                else {
                    if(selected.constrained) Text("High speed needs Original. The camera checks support when recording starts.")
                    if(selected.fps>30) Toggle("Slow motion · silent",p.slow) {model.set("slow",it)}
                    if(p.slow) {
                        Text("Playback fps")
                        Chips(listOf("24","25","30"),p.get("playback","30")) {model.set("playback",it)}
                    }
                    val rate=p.number("bitrate",selected.bitrate(.12f))
                    Text("Bitrate   %.1f Mbps".format(rate/1e6))
                    val lo=selected.bitrate(.035f)
                    val hi=selected.bitrate(.32f)
                    if(lo<hi) Slider(rate.toFloat(),{model.set("bitrate",it.roundToInt().coerceIn(lo,hi))},valueRange=lo.toFloat()..hi.toFloat())
                }
            }
            if(!p.slow && selected?.constrained!=true) {
                Text("Time-lapse · silent above 1×")
                Chips(listOf("1","2","4","8","15","30"),p.lapse.toString()) { model.set("lapse",it) }
            }
            if(!p.slow && p.lapse==1) Toggle("Record sound",p.audio) {model.set("audio",it)}
            if(selected?.constrained!=true) {
                Text("Output crop · turns with the phone")
                Chips(com.anshuabhya.cammax.Frame.entries.map { it.label },p.get("videoCrop","Native")) {model.set("videoCrop",it)}
                Text("Non-native crops reduce saved dimensions. Unsupported encoder crops are rejected.",style=MaterialTheme.typography.bodySmall)
                val support=remember(id) { model.ready.value?.inventory?.lenses?.find { it.id==id } }
                val gyro=remember(support) { support?.realtime==true && ctx.getSystemService(android.hardware.SensorManager::class.java)
                    .getDefaultSensor(android.hardware.Sensor.TYPE_GYROSCOPE)!=null }
                val flicker=listOf("Camera")+support?.flicker.orEmpty().mapNotNull {
                    when(it) { 1 -> "50 Hz";2 -> "60 Hz";3 -> "Auto";else -> null }
                }
                if(flicker.size>1) {
                    Text("Anti-flicker")
                    Chips(flicker,p.get("flicker","Camera")){model.set("flicker",it)}
                }
                if(support?.eis==true || support?.ois==true || gyro || p.stabilization=="Enhanced") {
                    Text("Stabilization")
                    val modes=buildList {
                        add("Off");add("Auto")
                        if(support?.eis==true) add("Standard")
                        if(gyro) add("Enhanced")
                    }
                    Chips(modes,p.stabilization){model.set("stabilization",it)}
                    if(gyro) Text("Enhanced corrects small roll movements with the gyro and adaptive crop. Experimental.")
                    Text("Auto prefers optical stabilization at higher rates. Hardware support varies by mode.")
                }
            }
            Text("Orientation follows the phone when recording starts and stays fixed for that clip.")
            val clip by model.album.lastVideo.collectAsStateWithLifecycle()
            if(clip!=null) {
                val saving by model.extracting.collectAsStateWithLifecycle()
                var at by remember(clip) { mutableFloatStateOf(.5f) }
                Text("Last saved clip · ${(at*100).roundToInt()}%")
                Slider(at,{at=it},enabled=!saving)
                TextButton(onClick={model.extractFrame(at)},enabled=!saving){Text("Save nearest video frame as JPEG")}
            }
            if(p.debug) Text(video.result)
        } else {
            val am=remember {ctx.getSystemService(AudioManager::class.java)}
            var devices by remember {mutableStateOf(am.inputs())}
            DisposableEffect(am) {
                val cb=object:AudioDeviceCallback(){
                    override fun onAudioDevicesAdded(a:Array<out AudioDeviceInfo>){devices=am.inputs()}
                    override fun onAudioDevicesRemoved(a:Array<out AudioDeviceInfo>){devices=am.inputs()}
                }
                am.registerAudioDeviceCallback(cb,Handler(Looper.getMainLooper()))
                onDispose {am.unregisterAudioDeviceCallback(cb);model.recorder.stopTest()}
            }
            if(video.testing) Level(video.meter) else {
                Text("Microphone")
                FilterChip(p.mic.isEmpty(),{model.set("microphone","")},{Text("Automatic · prefer USB or wired")})
                devices.forEach { d ->
                    FilterChip(p.mic==d.routeKey(),{
                        if(d.radio()) access.bluetooth { if(it) model.set("microphone",d.routeKey()) }
                        else model.set("microphone",d.routeKey())
                    },{Text(d.label())})
                }
                if(p.mic.isNotBlank() && devices.none { it.routeKey()==p.mic }) Text("Selected microphone disconnected")
                Toggle("Switch input if disconnected",p.flag("fallback",true)){model.set("fallback",it)}
                VoiceControls(voice,model::saveVoice)
            }
            OutlinedButton(onClick={
                if(video.testing) model.recorder.stopTest()
                else access.audio(false) { if(it) model.recorder.test(ctx.inputChoice(p,voice)) }
            }) {Text(if(video.testing) "Stop test" else "Test microphone")}
        }
    }
}

@Composable
private fun VoiceControls(voice: VoiceSettings, save: (VoiceSettings)->Unit) {
    Toggle("Noise suppression",voice.enabled) { save(voice.copy(enabled=it)) }
    if (!voice.enabled) return
    var wet by remember(voice.mix) { mutableFloatStateOf(voice.mix) }
    var gain by remember(voice.gain) { mutableFloatStateOf(voice.gain) }
    Text("RNNoise   ${(wet*100).roundToInt()}% wet",color=MaterialTheme.colorScheme.primary)
    Slider(value=wet,onValueChange={wet=it},onValueChangeFinished={save(voice.copy(mix=wet))},
        modifier=Modifier.semantics { contentDescription="Suppression strength" })
    Text("Voice gain   %+.1f dB · soft limiter".format(gain))
    Slider(value=gain,onValueChange={gain=it},onValueChangeFinished={save(voice.copy(gain=gain))},
        valueRange=-6f..12f,modifier=Modifier.semantics { contentDescription="Voice gain" })
    for (isWind in listOf(true,false)) {
        Text(if (isWind) "Wind · high-pass" else "Mains hum · notch")
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            val values = if (isWind) listOf(0,80,140) else listOf(0,50,60)
            for (hz in values) FilterChip((if (isWind) voice.wind else voice.hum)==hz,
                {save(if (isWind) voice.copy(wind=hz) else voice.copy(hum=hz))},
                {Text(if (hz==0) "Off" else "$hz Hz")})
        }
    }
    Text("Lower the wet mix to keep more of the original voice. Test before recording.",
        style=MaterialTheme.typography.bodySmall,color=Color.LightGray)
}

// Constructed only by AndroidView with its owning recorder and immutable selection.
@android.annotation.SuppressLint("ViewConstructor")
private class MoviePreview(ctx: android.content.Context,private val recorder: Recorder,var config: Selection) :
    TextureView(ctx),TextureView.SurfaceTextureListener {
    private var sensor = 0
    private var front = false
    init { surfaceTextureListener=this; keepScreenOn=true }
    fun updateLens(angle: Int,selfie: Boolean) {
        sensor=angle
        front=selfie
        transformPreview()
    }
    private fun transformPreview() {
        if (width<=0 || height<=0) return
        lastDisplay=display?.rotation ?: 0
        val degrees = lastDisplay*90
        val rotation = rotationHint(sensor,degrees,front)
        val size = if(config.processed) config.crop else config.mode.preview
        val swap = rotation%180!=0
        val scale = minOf(width.toFloat()/(if (swap) size.height else size.width),
            height.toFloat()/(if (swap) size.width else size.height))
        val x=width/2f
        val y=height/2f
        setTransform(Matrix().apply {
            // Direct camera TextureViews already include sensor rotation and selfie mirror.
            // The EGL preview is explicitly returned to the sensor axes.
            val transposed=!config.processed && sensor%180!=0
            val w=if(transposed) size.height else size.width
            val h=if(transposed) size.width else size.height
            setScale(w*scale/width,h*scale/height,x,y)
            postRotate(if(config.processed) rotation.toFloat() else -degrees.toFloat(),x,y)
            if (front && config.processed) postScale(-1f,1f,x,y)
        })
    }
    override fun onSurfaceTextureAvailable(t: SurfaceTexture,w: Int,h: Int) {
        transformPreview()
        recorder.attach(t)
    }
    override fun onSurfaceTextureSizeChanged(t: SurfaceTexture,w: Int,h: Int) = transformPreview()
    private var lastDisplay=-1
    override fun onSurfaceTextureUpdated(t: SurfaceTexture) {
        if(display?.rotation!=lastDisplay) transformPreview()
    }
    override fun onSurfaceTextureDestroyed(t: SurfaceTexture): Boolean = recorder.detach(t)
}

@Composable
fun VideoScreen(model: CameraModel,status: VideoStatus) {
    val config = requireNotNull(status.config)
    val ctx: android.content.Context=LocalContext.current
    val recorder=model.recorder
    val view=remember { MoviePreview(ctx,recorder,config) }
    val prefs by model.prefs.collectAsStateWithLifecycle()
    DisposableEffect(view) {
        val activity=ctx as? MainActivity
        if(prefs.get("volume")=="Video") activity?.volumeAction=recorder::finish
        onDispose { activity?.volumeAction=null; recorder.finish() }
    }
    LaunchedEffect(config) {
        view.config=config
    }
    LaunchedEffect(view,config) {
        val lens=runCatching { withContext(Dispatchers.IO) {
            ctx.getSystemService(CameraManager::class.java).getCameraCharacteristics(config.id)
        } }.getOrNull()
        if (lens!=null) view.updateLens(lens[Key.SENSOR_ORIENTATION] ?: 0,lens[Key.LENS_FACING]==Key.LENS_FACING_FRONT)
    }
    LaunchedEffect(view) {
        model.analysis.paused.value=false
        model.analysis.gestures.collect { if(it=="Down" && recorder.status.value.stage in listOf(Stage.RECORDING,Stage.PAUSED)) recorder.finish() }
    }
    BackHandler { recorder.finish() }
    val stage=status.stage
    val elapsed=status.duration/1_000_000
    val recording=stage==Stage.RECORDING || stage==Stage.PAUSED
    val zoom=remember(config) { ZoomControl(recorder) }
    Box(Modifier.fillMaxSize()) {
        AndroidView(factory={view},modifier=Modifier.fillMaxSize())
        if(recording && status.maxZoom>1f) Box(Modifier.fillMaxSize().pointerInput(status.maxZoom) {
            detectTransformGestures { _,_,scale,_ ->
                if(scale!=1f) {
                    zoom.animation?.cancel()
                    zoom.update(zoom.ratio*scale,status.maxZoom)
                }
            }
        })
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(14.dp),
            horizontalAlignment=Alignment.CenterHorizontally) {
            Column(Modifier.background(Glass).padding(10.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                if(!recording) Text(if(stage==Stage.SAVING) "Saving…" else "Starting…",color=Color.White)
                if(prefs.debug) Text(config.crop.toString()+" · "+config.mode.label+" · %.1f fps ".format(status.measured)+status.gpu,color=Ice)
                if(config.lapse>1) Text("Silent · ${config.lapse}× time-lapse",color=Ice)
                if(!config.sound && !config.slow && config.lapse==1) Text("Sound off",color=Ice)
                if (config.slow) Text("Silent slow motion · playback time",color=Ice)
                if (recording) Text("%s   %02d:%02d:%02d".format(if(stage==Stage.PAUSED) "PAUSED" else "REC",
                    elapsed/3600,elapsed/60%60,elapsed%60),color=if(stage==Stage.PAUSED) Ice else Red)
            }
            Spacer(Modifier.weight(1f))
            if(config.sound && status.meter.warning.isNotEmpty()) Text(status.meter.warning,color=Color.White,modifier=Modifier.background(Glass))
            if(recording && status.maxZoom>1f) MovieZoom(zoom,status.maxZoom,prefs.number("speed",100))
            if(stage!=Stage.SAVING) Row(Modifier.fillMaxWidth().background(Glass).padding(8.dp),
                horizontalArrangement=Arrangement.SpaceEvenly,verticalAlignment=Alignment.CenterVertically) {
                if(recording) {
                    TextButton(onClick={recorder.pause(stage==Stage.RECORDING)}) {
                        Text(if(stage==Stage.PAUSED) "Resume" else "Pause")
                    }
                    Box(Modifier.size(72.dp).border(3.dp,Color.White,CircleShape)
                        .semantics {contentDescription="Stop and save"}
                        .clickable(role=Role.Button){recorder.finish()},contentAlignment=Alignment.Center) {
                        Box(Modifier.size(28.dp).background(Red))
                    }
                } else TextButton(onClick=recorder::finish) {Text("Cancel")}
            }
        }
    }
}

private class ZoomControl(val recorder:Recorder) {
    var ratio by mutableFloatStateOf(1f)
    var animation:Job?=null
    fun update(v:Float,max:Float) {ratio=v.coerceIn(1f,max);recorder.zoom(ratio)}
}
@Composable
private fun MovieZoom(zoom:ZoomControl,max:Float,speed:Int) {
    val ratio=zoom.ratio
    val scope=rememberCoroutineScope()
    fun update(v:Float)=zoom.update(v,max)
    Row(Modifier.fillMaxWidth().background(Glass),verticalAlignment=Alignment.CenterVertically) {
        Text("%.1f×".format(ratio),color=Color.White,modifier=Modifier.padding(8.dp))
        Slider(ratio,{zoom.animation?.cancel();update(it)},Modifier.weight(1f),valueRange=1f..max)
        for(target in listOf(1f,2f,3f,10f).filter {it<=max}) {
            Tool("Zoom to $target",label="${target.toInt()}×") {
                zoom.animation?.cancel()
                zoom.animation=scope.launch {
                    val start=ratio
                    val begin=withFrameNanos {it}
                    val duration=durationForZoom(start,target,speed)*1_000_000L
                    do {
                        val t=(withFrameNanos {it}-begin).toFloat()/duration
                        update(zoomAt(start,target,t))
                    } while(t<1)
                }
            }
        }
    }
}
