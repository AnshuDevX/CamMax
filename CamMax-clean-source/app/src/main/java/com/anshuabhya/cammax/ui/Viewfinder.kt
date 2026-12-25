package com.anshuabhya.cammax.ui

import android.content.Intent
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.camera.core.ImageCapture
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.*
import com.anshuabhya.cammax.*
import com.anshuabhya.cammax.Frame
import com.anshuabhya.cammax.needsFrames
import com.anshuabhya.cammax.capture
import com.anshuabhya.cammax.imaging.*
import com.anshuabhya.cammax.camera.*
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun Recovery(reason: String, retry: () -> Unit) {
    Column(Modifier.safeDrawingPadding().background(Glass).padding(20.dp),horizontalAlignment=Alignment.CenterHorizontally) {
        Text(reason,color=Color.White)
        TextButton(onClick=retry) { Text("Retry camera") }
    }
}

@Composable
fun Viewfinder(model: CameraModel, ready: Ready, options: Options) {
    val ctx: android.content.Context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val lenses = ready.inventory.selectable
    val lens = lenses.find { it.id == options.lens } ?: lenses.find { it.side == "Rear" } ?: lenses.first()
    val flip = lenses.find { it.front != lens.front }
    val view = remember { PreviewView(ctx).apply {
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        scaleType = PreviewView.ScaleType.FILL_CENTER
    } }
    var panel by remember { mutableStateOf("") }
    var night by remember(lens.id) { mutableStateOf(false) }
    var hdr by remember(lens.id) { mutableStateOf(false) }
    val look by model.look.collectAsStateWithLifecycle()
    val pref by model.prefs.collectAsStateWithLifecycle()
    val preparing by model.preparing.collectAsStateWithLifecycle()
    val access=rememberAccess(model)
    LaunchedEffect(lens.id) { model.catalog(lens.id) }
    DisposableEffect(view,pref.flag("awake",true)) {
        view.keepScreenOn=pref.flag("awake",true)
        onDispose { view.keepScreenOn=false }
    }
    val thermal by model.hot.collectAsStateWithLifecycle()
    val tracking=pref.capture=="Wildlife" && pref.flag("follow") && !pref.flag("afLock") && thermal<3
    val subject by model.analysis.subject.collectAsStateWithLifecycle()
    val processed=tracking || (pref.capture!="RAW" && look.style!=Style.ORIGINAL) || pref.get("assist","Off")!="Off" || pref.get("histogram","Off")!="Off"
    val session = remember(ready,lens.id,night,hdr,owner,processed,pref.get("jpeg"),pref.needsFrames,pref.capture,pref.flag("aeLock"),pref.flag("wbLock")) {
        PhotoSession(ready,lens,night,hdr,processed,view,owner,model)
    }
    DisposableEffect(session) {
        session.start()
        onDispose { model.analysis.subject.value=null;session.close() }
    }
    val live by session.live.collectAsStateWithLifecycle()
    val videoTap:()->Unit={
        if(!preparing && live.open && !live.busy) {
            if(pref.flag("haptic",true)) view.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
            if(pref.audio && !pref.slow && pref.lapse==1) access.audio(true) { model.record(lens.id,session.degrees(),it) }
            else model.record(lens.id,session.degrees(),false)
        }
    }
    val snap:()->Unit={
        if(!preparing && live.open && !live.busy) {
            if(pref.flag("haptic",true)) view.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
            session.shutter(options)
        }
    }
    val action by rememberUpdatedState(if(pref.get("volume")=="Video") videoTap else snap)
    val currentVideo by rememberUpdatedState(videoTap)
    val currentOptions by rememberUpdatedState(options)
    LaunchedEffect(panel,live.busy) {
        model.analysis.paused.value=panel.isNotEmpty() || live.busy
    }
    LaunchedEffect(session) {
        model.analysis.gestures.collect { pose ->
            if(!model.analysis.paused.value && panel.isEmpty()) when(pose) {
                "Palm" -> session.shutter(currentOptions.copy(timer=model.prefs.value.number("countdown",3)))
                "Victory" -> session.shutter(currentOptions.copy(timer=0))
                "Up" -> currentVideo()
            }
        }
    }
    DisposableEffect(panel,pref.get("volume")) {
        val activity=ctx as? MainActivity
        if(panel.isEmpty() && pref.get("volume","System")!="System") activity?.volumeAction={ action() }
        onDispose { activity?.volumeAction=null }
    }
    LaunchedEffect(session,tracking) {
        model.analysis.subject.value=null
        if(tracking) {
            var prev:Subject?=null
            while(true) {
                delay(650)
                val item=model.analysis.subject.value ?: continue
                val old=prev
                if(!item.lost && old!=null && !model.analysis.paused.value &&
                    abs(item.x-old.x)+abs(item.y-old.y)>.03f && session.live.value.manual.focus==null) {
                    session.focus(item.x*view.width,item.y*view.height)
                    prev=item
                } else if(old==null) prev=item
            }
        }
    }
    var stalled by remember(session) { mutableStateOf(false) }
    LaunchedEffect(session,live.open) {
        stalled = false
        if (!live.open) { delay(8000); stalled = true }
    }
    var focus by remember(session) { mutableStateOf<Offset?>(null) }
    val pulse = remember { Animatable(1f) }
    LaunchedEffect(focus) {
        if (focus != null) {
            pulse.snapTo(1.5f)
            pulse.animateTo(1f,tween(210))
            delay(850)
            focus = null
        }
    }
    BackHandler(panel.isNotEmpty() || live.countdown > 0 || live.progress.isNotEmpty()) {
        if (panel.isNotEmpty()) panel = "" else if(live.progress.isNotEmpty()) session.cancelSeries() else session.cancelTimer()
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth > maxHeight
        val frame = if(options.frame==Frame.NATIVE) session.nativeAspect() else options.frame.ratio?.toFloat()
        val previewModifier = if (frame == null) Modifier.fillMaxSize()
            else Modifier.aspectRatio(if (wide) frame else 1f/frame)
        Box(previewModifier.align(Alignment.Center)) {
            AndroidView(factory={ view },modifier=Modifier.fillMaxSize())
            Canvas(Modifier.fillMaxSize().pointerInput(session) {
                detectTransformGestures { _,_,scale,_ ->
                    if (scale != 1f) session.zoom(live.zoom*scale)
                }
            }.pointerInput(session,tracking) {
                detectTapGestures { point ->
                    if (live.open && !live.busy && live.manual.focus == null) {
                        focus = point
                        if(tracking) model.analysis.subject.value=Subject(point.x/size.width,point.y/size.height)
                        session.focus(point.x,point.y)
                    }
                }
            }) {
                val guide=pref.get("guides",if(pref.flag("grid")) "Thirds" else "Off")
                val line=Color.White.copy(.56f)
                when(guide) {
                    "Centre" -> {
                        drawLine(line,center-Offset(22f,0f),center+Offset(22f,0f),2f)
                        drawLine(line,center-Offset(0f,22f),center+Offset(0f,22f),2f)
                    }
                    "Diagonals" -> {
                        drawLine(line,Offset.Zero,Offset(size.width,size.height),2f)
                        drawLine(line,Offset(0f,size.height),Offset(size.width,0f),2f)
                    }
                    "Safe area" -> drawRect(line,Offset(size.width*.08f,size.height*.12f),
                        androidx.compose.ui.geometry.Size(size.width*.8f,size.height*.66f),style=Stroke(2f))
                }
                if(guide=="Thirds" || guide=="Golden") for(i in 1..2) {
                    val factor=if(guide=="Thirds") i/3f else if(i==1) .382f else .618f
                    val x=size.width*factor
                    val y=size.height*factor
                    drawLine(Color.White.copy(.55f),Offset(x,0f),Offset(x,size.height),1.dp.toPx())
                    drawLine(Color.White.copy(.55f),Offset(0f,y),Offset(size.width,y),1.dp.toPx())
                }
                subject?.takeIf { !it.lost && tracking }?.let { target ->
                    drawCircle(Ice,23.dp.toPx(),Offset(target.x*size.width,target.y*size.height),style=Stroke(2.dp.toPx()))
                }
                focus?.let { p ->
                    drawCircle(Color.Black.copy(alpha=.45f),31.dp.toPx()*pulse.value,p,style=Stroke(3.dp.toPx()))
                    drawCircle(Ice,31.dp.toPx()*pulse.value,p,style=Stroke(1.6.dp.toPx()))
                }
            }
        }
        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(8.dp)) {
            if (!live.busy) {
                Row(Modifier.align(Alignment.TopStart).padding(end=52.dp).horizontalScroll(rememberScrollState()),
                    horizontalArrangement=Arrangement.spacedBy(4.dp),verticalAlignment=Alignment.CenterVertically) {
                    if (pref.capture!="RAW" && live.flash && live.manual.iso == null && !live.manual.action) {
                        if (!live.torch) {
                            val off = live.flashMode == ImageCapture.FLASH_MODE_OFF
                            val auto = live.flashMode == ImageCapture.FLASH_MODE_AUTO
                            Tool("Flash " + if (auto) "auto" else if (off) "off" else "on",
                                if (off) Mark.OFF else Mark.FLASH, if (auto) "Auto" else null,!off,session::flash)
                        }
                        Tool("Torch",Mark.TORCH,active=live.torch,action=session::torch)
                    }
                    if (lens.night) Tool("Night extension",Mark.NIGHT,active=night) { model.set("capture","Photo");night = !night; hdr=false }
                    if (lens.hdr) Tool("HDR extension",label="HDR",active=hdr) { model.set("capture","Photo");hdr=!hdr; night=false }
                    Tool("Photo framing ${options.frame.label}",label=options.frame.label,active=frame!=null) {
                        panel="Framing"
                    }
                    Tool("Timer ${options.timer} seconds",Mark.TIMER,
                        if (options.timer==0) null else "${options.timer}s",options.timer>0) {
                        model.update(options.copy(timer=when(options.timer) { 0->3; 3->5; 5->10; else->0 }))
                    }
                }
                Box(Modifier.align(Alignment.TopEnd)) {
                    Tool("Settings",Mark.SETTINGS) { panel = "Settings" }
                }
            }
            if(pref.get("histogram","Off")!="Off" && thermal<3 && !live.busy) {
                val bins by model.analysis.bins.collectAsStateWithLifecycle()
                Canvas(Modifier.align(Alignment.TopEnd).padding(top=60.dp).size(110.dp,54.dp).background(Glass)) {
                    val channels=if(pref.get("histogram")=="RGB") 1..3 else 0..0
                    for(ch in channels) {
                        val tint=when(ch) {1->Color.Red;2->Color.Green;3->Ice;else->Color.White}
                        val peak=(0..63).maxOf { bins[ch*64+it] }.coerceAtLeast(1)
                        for(i in 0..63) {
                            val x=i*size.width/64
                            drawLine(tint.copy(.72f),Offset(x,size.height),Offset(x,size.height*(1f-bins[ch*64+i].toFloat()/peak)),size.width/68)
                        }
                    }
                }
            }
            if(tracking && subject?.lost==true) Text("Tracking lost · tap again",Modifier.align(Alignment.TopCenter)
                .padding(top=84.dp).background(Glass),color=Ice)
            if(pref.flag("level")) Spirit(Modifier.align(Alignment.Center))
            if(thermal>=2) Text(if(thermal>=3) "Hot · analysis paused" else "Warm · lighter processing",
                Modifier.align(Alignment.TopCenter).padding(top=60.dp).background(Glass),color=Color.White)
            if (live.error != null || (stalled && !live.open)) {
                Box(Modifier.align(Alignment.Center)) {
                    Recovery(live.error ?: "Waiting for camera access") { night=false; hdr=false; model.set("assist","Off"); model.set("histogram","Off");model.set("follow",false);model.set("fastBurst",false);model.set("capture","Photo");model.look.value=Look(Style.ORIGINAL); model.messages.tryEmit("Retrying with Original"); model.discover() }
                }
            } else if (!live.open) CircularProgressIndicator(Modifier.align(Alignment.Center),color=Ice)
            if(!live.busy && live.fastSize.isNotEmpty()) Text("Fast · ${live.fastSize}",Modifier.align(Alignment.TopCenter)
                .padding(top=82.dp).background(Glass),color=Ice,fontSize=12.sp)
            if(live.progress.isNotEmpty()) Row(Modifier.align(Alignment.BottomCenter).padding(bottom=98.dp)
                .background(Glass,CircleShape).padding(horizontal=14.dp),verticalAlignment=Alignment.CenterVertically) {
                Text(live.progress,color=Ice,fontSize=13.sp)
                TextButton(onClick=session::cancelSeries){Text("Cancel",color=Color.White)}
            }
            if (live.countdown > 0) {
                Column(Modifier.align(Alignment.Center).background(Glass,CircleShape).padding(24.dp),
                    horizontalAlignment=Alignment.CenterHorizontally) {
                    Text(live.countdown.toString(),fontSize=44.sp,color=Color.White)
                    TextButton(onClick=session::cancelTimer) { Text("Cancel") }
                }
            }
            if (live.open) {
                val dock = if (wide) Alignment.CenterEnd else Alignment.BottomCenter
                val adjust = if (wide) Modifier.align(Alignment.BottomCenter).padding(end=96.dp)
                    else Modifier.align(Alignment.BottomCenter).padding(bottom=96.dp)
                if (!live.busy) Row(adjust.horizontalScroll(rememberScrollState()),
                    horizontalArrangement=Arrangement.spacedBy(5.dp), verticalAlignment=Alignment.CenterVertically) {
                    if(pref.capture!="Photo") Tool("Return to single photo",label=pref.capture,active=true){model.set("capture","Photo")}
                    Tool("Image controls",label=look.style.name.lowercase().replaceFirstChar { it.uppercase() },
                        active=processed) { panel="Image" }
                    if (lenses.size>1) Tool("Choose lens", Mark.LENS) { panel="Lenses" }
                    if (pref.capture!="RAW" && live.max > live.min) {
                        val all = zoomStops(live.min,live.max)
                        val stops = if (all.size > 4) (all.take(3)+all.last()) else all
                        val closest = stops.minBy { abs(it-live.zoom) }
                        stops.forEach { value ->
                            val current = closest == value
                            val label = if (current) live.zoom else value
                            Tool("Zoom $value times",label="${(label*100).roundToInt()/100f}×",active=current) { session.glide(value) }
                        }
                    }
                    Tool("Exposure and manual controls", Mark.TUNE,active=live.manual!=Manual() || live.ev!=0) {
                        panel="Adjust"
                    }
                }
                val thumbnail by model.album.thumbnail.collectAsStateWithLifecycle()
                val buttons: @Composable () -> Unit = {
                    if (!live.busy) {
                        val openGallery:()->Unit={
                            runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW,MediaStore.Images.Media.EXTERNAL_CONTENT_URI)) }
                                .onFailure { model.messages.tryEmit("No gallery app available") }
                        }
                        val bitmap=thumbnail
                        if(bitmap==null) Tool("Open gallery", Mark.GALLERY) { openGallery() }
                        else Box(Modifier.size(52.dp).clip(CircleShape).clickable(role=Role.Button,onClick=openGallery),contentAlignment=Alignment.Center) {
                            Image(bitmap.asImageBitmap(),"Open gallery",Modifier.size(42.dp).clip(CircleShape)
                                .border(1.dp,Color.White,CircleShape),contentScale=androidx.compose.ui.layout.ContentScale.Crop)
                        }
                    }
                    Shutter(live.busy || preparing,snap,{session.burst(options)},session::endBurst)
                    if (!live.busy) {
                        Box(Modifier.size(68.dp).border(2.dp,Color.White,CircleShape)
                            .semantics { contentDescription="Start video" }
                            .clickable(enabled=!preparing,role=Role.Button,onClick=videoTap),contentAlignment=Alignment.Center) {
                            Box(Modifier.size(54.dp).background(Color(0xFFF34E57),CircleShape))
                        }
                        if (flip != null) Tool("Switch to ${flip.side}",Mark.FLIP) { model.update(options.copy(lens=flip.id)) }
                    }
                }
                if (wide) Column(Modifier.align(dock).padding(top=44.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(2.dp),
                    horizontalAlignment=Alignment.CenterHorizontally) { buttons() }
                else Row(Modifier.align(dock).fillMaxWidth().padding(horizontal=2.dp,vertical=6.dp),
                    horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) { buttons() }
            }
        }
        CameraTheme(pref.theme) {
        access.Dialogs()
        if(panel=="Video" || panel=="Audio") VideoSetup(model,lens.id,panel,access) { panel="Settings" }
        else if(panel=="Settings") SettingsPanel(model,lens,options,night,hdr,{ night=it;hdr=false },{ hdr=it;night=false }) { panel=it }
        else if(panel=="Framing") Frames(options.frame,wide) { if(it!=null) model.update(options.copy(frame=it));panel="" }
        else if(panel=="Image") ImagePanel(model,live,session) { panel="" }
        else if (panel.isNotEmpty()) Panel(panel,ready.inventory,lens,options,live,night || hdr,session,
            change={ model.update(it) },navigate={ panel=it })
        }
    }
}

@Composable
private fun Shutter(busy: Boolean,take:()->Unit,hold:()->Unit,release:()->Unit) {
    val tap by rememberUpdatedState(take)
    val begin by rememberUpdatedState(hold)
    val end by rememberUpdatedState(release)
    val blocked by rememberUpdatedState(busy)
    Box(Modifier.size(78.dp).background(Color.Black.copy(alpha=.48f),CircleShape)
        .border(3.dp,Color.White,CircleShape).semantics { contentDescription = "Take photo" }
        .semantics {
            role=Role.Button
            onClick { if(!busy) take(); !busy }
            if(busy) disabled()
        }
        .pointerInput(Unit) {
            detectTapGestures(onTap={ if(!blocked) tap() },
                onLongPress={ if(!blocked) begin() },
                onPress={ try { tryAwaitRelease() } finally { end() } })
        },contentAlignment=Alignment.Center) {
        if (busy) CircularProgressIndicator(color=Ice)
        else Box(Modifier.size(64.dp).background(Color.White,CircleShape))
    }
}

@Composable
private fun Spirit(modifier:Modifier) {
    val ctx=LocalContext.current
    var angle by remember { mutableStateOf<Float?>(null) }
    DisposableEffect(ctx) {
        val sm=ctx.getSystemService(android.hardware.SensorManager::class.java)
        val sensor=sm.getDefaultSensor(android.hardware.Sensor.TYPE_GRAVITY) ?:
            sm.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER)
        val listener=object:android.hardware.SensorEventListener {
            override fun onAccuracyChanged(sensor:android.hardware.Sensor?,accuracy:Int) {}
            override fun onSensorChanged(event:android.hardware.SensorEvent) {
                val x=event.values[0]
                val y=event.values[1]
                if(x*x+y*y<12f) { angle=null;return }
                val degrees=Math.toDegrees(kotlin.math.atan2(x,y).toDouble()).toFloat()
                angle=degrees-90*(degrees/90).roundToInt()
            }
        }
        if(sensor!=null) sm.registerListener(listener,sensor,android.hardware.SensorManager.SENSOR_DELAY_UI)
        onDispose { sm.unregisterListener(listener) }
    }
    angle?.let { a ->
        Canvas(modifier.size(108.dp,54.dp)) {
            val r=Math.toRadians(a.toDouble())
            val v=Offset(kotlin.math.cos(r).toFloat(),kotlin.math.sin(r).toFloat())*(size.width*.35f)
            drawLine(Color.White.copy(.64f),Offset(0f,center.y),Offset(size.width,center.y),2f)
            drawLine(if(abs(a)<1.5f) Ice else Color.White,center-v,center+v,5f)
        }
    }
}
