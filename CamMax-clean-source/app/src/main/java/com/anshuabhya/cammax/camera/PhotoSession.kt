package com.anshuabhya.cammax.camera

import android.hardware.camera2.CaptureRequest as Request
import android.hardware.camera2.CaptureResult as ResultKey
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.TotalCaptureResult
import kotlin.math.abs
import android.util.Rational
import com.anshuabhya.cammax.imaging.*
import java.io.File
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import android.view.OrientationEventListener
import androidx.camera.camera2.interop.*
import androidx.camera.core.*
import androidx.camera.extensions.ExtensionMode
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Observer
import com.anshuabhya.cammax.*
import com.anshuabhya.cammax.Frame
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.guava.await
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine

data class Manual(val iso: Int? = null, val nanos: Long? = null, val focus: Float? = null, val wb: Int? = null, val action:Boolean=false)
data class Live(
    val open: Boolean = false, val error: String? = null, val flash: Boolean = false,
    val torch: Boolean = false, val zoom: Float = 1f, val min: Float = 1f, val max: Float = 1f,
    val ev: Int = 0, val low: Int = 0, val high: Int = 0, val step: Float = 0f,
    val busy: Boolean = false, val countdown: Int = 0, val manual: Manual = Manual(),
    val progress:String="", val fastSize:String="", val fps:Double=0.0,
    val flashMode: Int = ImageCapture.FLASH_MODE_OFF, val size: String = ""
)

@androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
class PhotoSession(
    private val ready: Ready, private val lens: Lens, private val night: Boolean, private val hdr:Boolean, private val processed:Boolean,
    private val view: PreviewView, private val owner: LifecycleOwner,
    private val model: CameraModel
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val telemetry=MutableStateFlow<TotalCaptureResult?>(null)
    private val results=object:CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(session:CameraCaptureSession,request:Request,result:TotalCaptureResult) {
            telemetry.value=result
        }
    }
    private val preview = Preview.Builder().apply {
        if(!night && !hdr) Camera2Interop.Extender(this).setSessionCaptureCallback(results)
    }.setResolutionSelector(ResolutionSelector.Builder()
        .setResolutionStrategy(ResolutionStrategy(android.util.Size(1280,720),
            ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build()).build()
    private val original=Look(Style.ORIGINAL)
    private var stream:Stream?=null
    private var previewRetry=false
    private var watch:Job?=null
    private val photo = ImageCapture.Builder().apply {
        setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
        setJpegQuality(model.prefs.value.number("jpeg",96))
        if(!night && !hdr) setResolutionSelector(ResolutionSelector.Builder()
            .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
            .setAllowedResolutionMode(ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE).build())
    }.build()
    private val worker=java.util.concurrent.Executors.newSingleThreadExecutor()
    private val rolling=RollingFrames(minOf(108L*1024*1024,Runtime.getRuntime().maxMemory()/5))
    private val fast=if(!night && !hdr && lens.yuv && model.prefs.value.needsFrames)
        ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy(
                android.util.Size(1280,720),ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build()).build()
        else null
    private var camera: Camera? = null
    private val state = MutableStateFlow(Live())
    val live = state.asStateFlow()
    private var shot: Job? = null
    private var orientation = view.display?.rotation ?: 0
    private val rotation = object : OrientationEventListener(view.context) {
        override fun onOrientationChanged(angle: Int) {
            orientation = surfaceQuarter(angle,orientation)
            if(angle in 0..359) model.lastQuarter=orientation
        }
    }
    private val zoomObserver = Observer<ZoomState> { z ->
        state.update { it.copy(zoom=z.zoomRatio,min=z.minZoomRatio,max=z.maxZoomRatio) }
    }
    private val torchObserver = Observer<Int> { value -> state.update { it.copy(torch = value == TorchState.ON) } }
    private val status = Observer<CameraState> { value ->
        state.update { it.copy(open = value.type == CameraState.Type.OPEN && value.error == null,
            error = value.error?.let { err -> "Camera unavailable (code ${err.code})" }) }
    }

    fun start() {
        try {
            val selector = if (night || hdr) requireNotNull(ready.extensions).getExtensionEnabledCameraSelector(
                requireNotNull(lens.selector),if(night) ExtensionMode.NIGHT else ExtensionMode.HDR) else requireNotNull(lens.selector)
            preview.setSurfaceProvider(view.surfaceProvider)
            val gpu=if(processed) Stream({if(model.prefs.value.capture=="RAW") original else model.look.value},30,model.analysis) { reason ->
                state.update { it.copy(error="Preview failed. Choose Original. $reason",open=false) }
            } else null
            stream=gpu
            fun bind(analyzer:ImageAnalysis?):Camera {
                val group=UseCaseGroup.Builder().addUseCase(preview).addUseCase(photo)
                if(gpu!=null) group.addEffect(ViewEffect(gpu))
                if(analyzer!=null) group.addUseCase(analyzer)
                return ready.provider.bindToLifecycle(owner,selector,group.build())
            }
            var active=fast
            val cam=try { bind(active) } catch(e:IllegalArgumentException) {
                if(active==null) throw e
                ready.provider.unbind(preview,photo,requireNotNull(active))
                active=null
                notify("Fast frames unavailable with this combination. Normal photos available.")
                bind(null)
            }
            camera = cam
            val info = cam.cameraInfo
            val ev = info.exposureState
            state.value = Live(flash = info.hasFlashUnit() && !night && !hdr,
                low = ev.exposureCompensationRange.lower, high = ev.exposureCompensationRange.upper,
                step = ev.exposureCompensationStep.toFloat(), ev = ev.exposureCompensationIndex,
                fastSize=active?.resolutionInfo?.resolution?.toString().orEmpty(),
                size = photo.resolutionInfo?.resolution?.toString().orEmpty())
            model.fastResolution.value=state.value.fastSize
            active?.setAnalyzer(worker) { image ->
                try {
                    if(!scope.isActive || model.hot.value>=3) rolling.clear()
                    else {
                        val p=model.prefs.value
                        rolling.arm(if(p.capture=="Never Miss" && !model.analysis.paused.value) p.preSeconds else 0.0)
                        rolling.add(image)
                    }
                } catch(_:OutOfMemoryError) { rolling.clear() }
                finally { image.close() }
            }
            info.cameraState.observe(owner,status)
            info.zoomState.observe(owner,zoomObserver)
            info.torchState.observe(owner,torchObserver)
            orientation = model.lastQuarter ?: view.display?.rotation ?: 0
            rotation.enable()
            if(gpu!=null) watchPreview(gpu)
            if(!hdr && !night) {
                val p=model.prefs.value
                if(p.flag("aeLock") || p.flag("wbLock") || p.capture=="Wildlife")
                    control { configure(it,state.value.manual,wildlife=p.capture=="Wildlife") }
            }
        } catch (e: Exception) { state.update { it.copy(error = e.message ?: "Unable to open camera") } }
    }

    // OPEN means that Camera2 owns the lens. It does not mean an EGL frame
    // has reached PreviewView. Retry the same path once if startup stalls.
    private fun watchPreview(gpu:Stream) {
        watch=scope.launch {
            state.first { it.open }
            delay(8000)
            if(gpu.firstSwap || stream!==gpu || !state.value.open) return@launch
            state.first { !it.busy }
            if(gpu.firstSwap || stream!==gpu || !state.value.open) return@launch
            if(previewRetry) {
                state.update { it.copy(open=false,error="No preview frames. Retry with Original.") }
                return@launch
            }
            previewRetry=true
            watch=null
            val previous=state.value
            detach()
            start()
            manual(previous.manual)
            zoom(previous.zoom)
        }
    }

    fun close() {
        scope.cancel()
        detach()
        worker.shutdown()
    }

    private fun detach() {
        watch?.cancel()
        watch=null
        animation?.cancel()
        rotation.disable()
        camera?.cameraInfo?.apply {
            cameraState.removeObserver(status)
            zoomState.removeObserver(zoomObserver)
            torchState.removeObserver(torchObserver)
        }
        fast?.let { it.clearAnalyzer();ready.provider.unbind(it) }
        ready.provider.unbind(preview,photo)
        rolling.clear()
        stream?.shutdown()
        stream=null
        camera = null
    }

    private fun notify(text: String) { model.messages.tryEmit(text) }

    private fun control(block: suspend (CameraControl) -> Unit) {
        val control = camera?.cameraControl ?: return
        if (state.value.busy) return
        scope.launch {
            try { block(control) }
            catch (_: CameraControl.OperationCanceledException) { /* superseded by a newer control */ }
            catch (_: CancellationException) { }
            catch (e: Exception) { notify(e.message ?: "Control unavailable") }
        }
    }

    fun nativeAspect()=photo.resolutionInfo?.resolution?.let { maxOf(it.width,it.height).toFloat()/minOf(it.width,it.height) }
    fun degrees()=(if(rotation.canDetectOrientation()) orientation else view.display?.rotation ?: 0)*90
    private var animation:android.animation.ValueAnimator?=null
    fun zoom(value:Float) {
        animation?.cancel()
        applyZoom(value)
    }
    private fun applyZoom(value:Float) = control { it.setZoomRatio(value.coerceIn(state.value.min,state.value.max)).await() }
    fun glide(value:Float) {
        animation?.cancel()
        val start=state.value.zoom
        animation=android.animation.ValueAnimator.ofFloat(0f,1f).apply {
            duration=durationForZoom(start,value,model.prefs.value.number("speed",100)).toLong()
            interpolator=android.view.animation.LinearInterpolator()
            addUpdateListener { applyZoom(zoomAt(start,value,it.animatedFraction)) }
            start()
        }
    }
    fun ev(index: Int) = control { c ->
        val applied = c.setExposureCompensationIndex(index).await()
        state.update { it.copy(ev = applied) }
    }
    fun torch() = control { it.enableTorch(!state.value.torch).await() }
    fun flash() {
        val mode = when(photo.flashMode) {
            ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_ON
            ImageCapture.FLASH_MODE_ON -> ImageCapture.FLASH_MODE_AUTO
            else -> ImageCapture.FLASH_MODE_OFF
        }
        photo.flashMode = mode
        state.update { it.copy(flashMode = mode) }
    }
    fun focus(x: Float, y: Float) = control { c ->
        val point = view.meteringPointFactory.createPoint(x,y)
        val action = FocusMeteringAction.Builder(point).apply {
            if(model.prefs.value.flag("afLock")) disableAutoCancel() else setAutoCancelDuration(4,TimeUnit.SECONDS)
        }.build()
        if (camera?.cameraInfo?.isFocusMeteringSupported(action) == true) {
            if (!c.startFocusAndMetering(action).await().isFocusSuccessful) notify("Focus not confirmed")
        } else notify("Tap metering unavailable on this lens")
    }

    fun manual(value: Manual) = control { c ->
        configure(c,value)
        state.update { it.copy(manual=value) }
    }

    private suspend fun configure(c:CameraControl,value:Manual,stack:Boolean=false,wildlife:Boolean=false) {
        val options = CaptureRequestOptions.Builder().apply {
            if(lens.aeLock && value.iso==null && (stack || model.prefs.value.flag("aeLock"))) setCaptureRequestOption(Request.CONTROL_AE_LOCK,true)
            if(lens.awbLock && value.wb==null && (stack || model.prefs.value.flag("wbLock"))) setCaptureRequestOption(Request.CONTROL_AWB_LOCK,true)
            if(wildlife && lens.continuous && value.focus==null) setCaptureRequestOption(Request.CONTROL_AF_MODE,Request.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            if(value.action) {
                setCaptureRequestOption(Request.CONTROL_MODE,Request.CONTROL_MODE_USE_SCENE_MODE)
                setCaptureRequestOption(Request.CONTROL_SCENE_MODE,Request.CONTROL_SCENE_MODE_ACTION)
            }
            if (value.iso != null && value.nanos != null) {
                setCaptureRequestOption(Request.CONTROL_AE_MODE,Request.CONTROL_AE_MODE_OFF)
                setCaptureRequestOption(Request.SENSOR_SENSITIVITY,value.iso)
                setCaptureRequestOption(Request.SENSOR_EXPOSURE_TIME,value.nanos)
            }
            value.focus?.let {
                setCaptureRequestOption(Request.CONTROL_AF_MODE,Request.CONTROL_AF_MODE_OFF)
                setCaptureRequestOption(Request.LENS_FOCUS_DISTANCE,it)
            }
            value.wb?.let { setCaptureRequestOption(Request.CONTROL_AWB_MODE,it) }
        }.build()
        Camera2CameraControl.from(c).setCaptureRequestOptions(options).await()
    }

    private suspend fun settle(distance:Float) {
        val tolerance=maxOf(.04f,lens.manualFocus*.02f)
        val after=telemetry.value?.frameNumber ?: -1
        var stable=0
        val ok=withTimeoutOrNull(1800) {
            telemetry.filterNotNull().first { r ->
                val d=r[ResultKey.LENS_FOCUS_DISTANCE]
                val valid=r.frameNumber>after && d!=null && abs(d-distance)<=tolerance &&
                    r[ResultKey.LENS_STATE]!=ResultKey.LENS_STATE_MOVING
                stable=if(valid) stable+1 else 0
                stable>=2
            }
        }
        check(ok!=null) { "Lens did not settle at the requested focus" }
    }

    private fun aspect(options:Options)=if(options.frame==Frame.NATIVE)
        photo.resolutionInfo?.resolution?.let { maxOf(it.width,it.height) to minOf(it.width,it.height) }
        else options.frame.ratio?.let { it.numerator to it.denominator }

    fun cancelTimer() { if (state.value.countdown > 0) shot?.cancel() }

    @Volatile private var released=false
    fun endBurst() { released=true }
    fun cancelSeries() { released=true; shot?.cancel() }
    fun burst(options:Options)=sequence(options,"Burst")

    private suspend fun jpeg(file:File,ratio:Double?,mirror:Boolean):Moment=withContext(NonCancellable) {
        // One image in flight. Always close it before resuming, including on cancellation.
        suspendCoroutine { cont ->
            photo.takePicture(ContextCompat.getMainExecutor(view.context),object:ImageCapture.OnImageCapturedCallback() {
                override fun onError(exception:ImageCaptureException)=cont.resumeWithException(exception)
                override fun onCaptureSuccess(image:ImageProxy) {
                    val time=image.imageInfo.timestamp
                    if(!scope.isActive) { image.close(); cont.resumeWithException(CancellationException());return }
                    scope.launch(Dispatchers.IO+NonCancellable) {
                        cont.resumeWith(runCatching {
                            try { storeJpeg(image,file,ratio,mirror) } finally { image.close() }
                            Moment(file,time,measure(file))
                        })
                    }
                }
            })
        }
    }

    private suspend fun publish(file:File,look:Look,quality:Int)=withContext(Dispatchers.IO+NonCancellable) {
        val target=model.album.reserve(Format.PHOTO)
        var ok=false
        try {
            if(look.style==Style.ORIGINAL) file.inputStream().use { it.copyTo(target.stream) }
            else Still.write(file,target.stream,look,view.context,quality)
            ok=true
        } finally { model.album.finish(target,ok) }
    }

    fun sequence(options:Options,kind:String) {
        if(state.value.busy || !state.value.open) return
        if(night || hdr) { notify("Turn off the lens extension before a series");return }
        val p=model.prefs.value
        val control=camera?.cameraControl ?: return
        val initial=state.value
        val manual=initial.manual
        val macro=kind=="Macro"
        val wildlife=kind=="Wildlife"
        val interval=kind=="Interval"
        val pan=kind=="Panorama"
        val down=p.get("pan","Right")=="Down"
        val nightStack=kind in listOf("Night Fusion","Astro","Star Trails","Light Painting","Waterfall")
        val long=nightStack && kind!="Night Fusion"
        if(long && (lens.iso==null || lens.time==null)) { notify("Manual exposure unavailable");return }
        val bracket=kind=="Smart HDR"
        if(macro && lens.manualFocus<=0) { notify("No manual focus on this lens");return }
        if(bracket && (manual.iso!=null || initial.low>=initial.ev || initial.high<=initial.ev || p.flag("aeLock"))) {
            notify("HDR needs automatic unlocked exposure with room on both sides");return
        }
        val quick=kind=="Never Miss" || kind=="Burst" && p.flag("fastBurst")
        if(quick && state.value.fastSize.isEmpty()) { notify("Fast frames unavailable. Select normal burst.");return }
        if(model.hot.value>=3) { notify("Let the phone cool before a series");return }
        released=false
        val frames=mutableListOf<Moment>()
        val files=mutableListOf<File>()
        val countSetting=p.number("steps",5).coerceIn(3,32)
        val near=lens.manualFocus*p.number("near",100).coerceIn(1,100)/100
        val far=lens.manualFocus*p.number("far",30).coerceIn(0,99)/100
        if(macro && near<=far) { notify("Near focus must be closer than far focus");return }
        val seconds=p.number("length",0).coerceIn(0,5)
        val look=model.look.value
        val quality=p.number("jpeg",96).coerceIn(75,100)
        val mirror=options.mirror && lens.front
        val context=view.context
        val ratio=when(options.frame) {
            Frame.NATIVE -> null
            Frame.FULL -> maxOf(view.width,view.height).toDouble()/minOf(view.width,view.height).coerceAtLeast(1)
            else -> options.frame.ratio?.toDouble()
        }
        val clock=Cadence()
        state.update { it.copy(busy=true,progress=kind) }
        shot=scope.launch {
            suspend fun file():File=withContext(Dispatchers.IO) {
                check(context.cacheDir.usableSpace>64L*1024*1024 && android.os.Environment.getExternalStorageDirectory().usableSpace>64L*1024*1024) { "Storage low" }
                File.createTempFile("moment_",".jpg",context.cacheDir).also { files.add(it) }
            }
            fun progress(n:Int,rate:Double) {
                state.update { it.copy(progress="$kind · $n · %.1f fps".format(rate),fps=rate) }
            }
            try {
                if(kind!="Burst" && kind!="Never Miss") for(i in options.timer downTo 1) {
                    state.update { it.copy(progress="$kind in $i s") }
                    delay(1000)
                }
                val physical=degrees()
                photo.targetRotation=physical/90
                val start=android.os.SystemClock.elapsedRealtime()
                fun running():Boolean {
                    val elapsed=android.os.SystemClock.elapsedRealtime()-start
                    if(model.hot.value>=3 || !state.value.open) return false
                    return when {
                        kind=="Never Miss" -> elapsed<450
                        seconds>0 -> elapsed<seconds*1000L
                        else -> !released
                    }
                }
                if(quick) {
                    val size=state.value.fastSize
                    val peak=p.number("peak.${lens.id}.$size",0)
                    val rate=if(kind=="Never Miss") 0 else if(p.get("burstRate","Auto")=="Auto" && model.hot.value>=2) 10 else p.number("burstRate",0)
                    check(rate<=peak || rate==10 && model.hot.value>=2) { "Measure this lens in Auto first" }
                    rolling.start(rate,kind=="Never Miss")
                    do {
                        delay(60)
                        val (n,hz)=rolling.stats()
                        progress(n,hz)
                        check(n>0 || android.os.SystemClock.elapsedRealtime()-start<3000L) { "No camera frames" }
                    } while(running() && !rolling.full())
                    val samples=withContext(Dispatchers.Default) { rolling.take() }
                    val angle=com.anshuabhya.cammax.recording.rotationHint(lens.sensor,physical,lens.front)
                    val summary=state.value.fps
                    if(summary>0) model.set("peak.${lens.id}.$size",maxOf(peak,(summary+.4).toInt()))
                    for((i,sample) in samples.withIndex()) {
                        ensureActive()
                        state.update { it.copy(progress="Ranking $size · ${i+1}/${samples.size}") }
                        val target=file()
                        frames+=withContext(Dispatchers.Default) {
                            sample.jpeg(target,ratio,angle,mirror,quality)
                            Moment(target,sample.stamp,measure(target))
                        }
                    }
                } else {
                    val metering=telemetry.value
                    val iso=metering?.get(ResultKey.SENSOR_SENSITIVITY)
                    val nanos=metering?.get(ResultKey.SENSOR_EXPOSURE_TIME)
                    if((wildlife || nightStack) && manual.iso==null && lens.iso!=null && lens.time!=null && iso!=null && nanos!=null) {
                        val total=nanos.toDouble()*iso
                        val wish=when {
                            wildlife -> minOf(nanos,maxOf(1_600_000L,(total/lens.iso.upper).toLong()))
                            long -> p.number("exposureMs",500).coerceIn(50,4000)*1_000_000L
                            else -> minOf(nanos*2,66_666_667L)
                        }
                        val duration=lens.time.clamp(wish)
                        val sensitivity=lens.iso.clamp((total/duration).toInt())
                        configure(control,manual.copy(iso=sensitivity,nanos=duration,action=false,
                            focus=if(lens.manualFocus>0 && kind in listOf("Astro","Star Trails")) 0f else manual.focus),wildlife=wildlife)
                    } else if(wildlife && lens.action && manual.iso==null) configure(control,manual.copy(action=true))
                    else if(long && manual.iso==null) error("Wait for sensor metering before a long exposure")
                    var targetCount=when(kind) {
                        "Panorama" -> 4
                        "Super Resolution" -> when(p.get("detail")) { "Fast" -> 3; "Detail" -> 8; else -> 5 }
                        "Interval" -> p.number("repeats",10).coerceIn(2,500)
                        "Night Fusion" -> if(model.hot.value>=2) 3 else 8
                        "Star Trails","Light Painting","Waterfall","Astro" -> p.number("stackCount",8).coerceIn(3,32)
                        "Wildlife" -> 5
                        "Burst" -> 100
                        "Macro" -> countSetting
                        "Smart HDR" -> 3
                        "Denoise" -> when(p.get("stackLevel")) { "Low" -> 3; "Medium" -> 8; "High" -> 12; else -> 4 }
                        else -> 5
                    }
                    val evStep=(1.3f/initial.step.coerceAtLeast(.1f)).toInt().coerceAtLeast(1)
                    val evs=intArrayOf(initial.ev,maxOf(initial.low,initial.ev-evStep),minOf(initial.high,initial.ev+evStep))
                    do {
                        ensureActive()
                        val i=clock.count
                        if(macro) {
                            val distance=near+(far-near)*i/(targetCount-1)
                            configure(control,manual.copy(focus=distance,action=false),stack=true)
                            settle(distance)
                        }
                        if(bracket) {
                            val applied=control.setExposureCompensationIndex(evs[i]).await()
                            check(applied==evs[i]) { "Exposure bracket rejected" }
                        }
                        if(pan && i>0) {
                            val direction=if(down) "down" else if(lens.front) "left" else "right"
                            state.update { it.copy(progress="Move $direction by half · $i/4") }
                            delay(1800)
                            state.update { it.copy(progress="Hold steady") }
                            delay(450)
                        }
                        val next=jpeg(file(),ratio,mirror && !pan)
                        check(clock.admit(next.stamp)) { "Camera returned a stale timestamp" }
                        if(interval) {
                            ensureActive()
                            publish(next.file,look,quality)
                            withContext(Dispatchers.IO) { next.file.delete() }
                            state.update { it.copy(progress="Saved ${i+1}/$targetCount") }
                            val gap=p.number("interval",5).coerceIn(1,3600)*1000L
                            if(i+1<targetCount) delay(maxOf(0L,start+(i+1)*gap-android.os.SystemClock.elapsedRealtime()))
                            continue
                        }
                        frames+=next
                        if(i==0 && kind=="Night Fusion" && p.flag("nightAuto") && next.field.mean>105) targetCount=1
                        if(i==1 && kind=="Night Fusion" && next.field.difference(frames.first().field)>15.0) targetCount=3
                        if(i==0 && bracket && p.get("smartHDR","On")=="Auto" && next.field.highlights<.015 && next.field.shadows<.08) targetCount=1
                        if(i==0 && kind=="Denoise" && p.get("stackLevel","Auto")=="Auto")
                            targetCount=if(model.hot.value>=2 || next.field.mean>120) 3 else if(next.field.mean<65) 8 else 4
                        progress(clock.count,clock.fps)
                        if(kind!="Burst" && frames.size<targetCount) state.update { it.copy(progress="$kind · ${frames.size}/$targetCount") }
                    } while(clock.count<targetCount && (kind!="Burst" || running()) && model.hot.value<3)
                    if(interval) { notify("${clock.count} interval photos saved");return@launch }
                    if(bracket) control.setExposureCompensationIndex(initial.ev).await()
                    if(macro || nightStack || wildlife) configure(control,manual)
                }
                check(frames.isNotEmpty()) { "No usable frames" }
                if(pan) {
                    val dest=file()
                    state.update { it.copy(progress="Matching overlap") }
                    withContext(Dispatchers.Default) { panorama(frames,dest,down,mirror) }
                    ensureActive()
                    publish(dest,look,quality)
                    notify("Panorama saved")
                    return@launch
                }
                val choice=when(kind) {
                    "Never Miss","Wildlife" -> "Best Shot"
                    "Burst" -> p.get("keep","Best Shot")
                    else -> "Fusion"
                }
                if(choice=="Fusion") {
                    val ranked=when(kind) {
                        "Smart HDR","Waterfall","Star Trails","Light Painting" -> frames.toList()
                        else -> frames.sortedByDescending { it.field.score }
                    }
                    val dest=file()
                    val used=if(ranked.size<2) 1 else withContext(Dispatchers.Default) {
                        Fusion.combine(ranked.take(32),kind,dest) { index ->
                            state.update { it.copy(progress="Blending · $index/${minOf(ranked.size,32)}") }
                        }
                    }
                    ensureActive()
                    publish(if(used>1) dest else ranked.first().file,look,quality)
                    notify(if(used>1) "Saved · $used frames combined" else "Saved single frame · no reliable fusion")
                    return@launch
                }
                val count=when(choice) { "Save all" -> frames.size; "Best 3" -> 3; "Best 5" -> 5; else -> 1 }
                val selected=withContext(Dispatchers.Default) { bestMoments(frames,count) { it.field } }
                for((i,moment) in selected.withIndex()) {
                    ensureActive()
                    state.update { it.copy(progress="Saving ${i+1}/${selected.size}") }
                    publish(moment.file,look,quality)
                }
                notify("${frames.size} frames · %.1f fps · ${selected.size} saved".format(state.value.fps))
            } catch(_:CancellationException) { notify("Series stopped") }
            catch(_:OutOfMemoryError) { notify("Memory low · series stopped") }
            catch(e:Exception) { notify("Series stopped · ${e.message}") }
            finally {
                withContext(NonCancellable) {
                    if(scope.isActive && bracket) runCatching { control.setExposureCompensationIndex(initial.ev).await() }
                    if(scope.isActive && (macro || nightStack || wildlife)) runCatching { configure(control,manual) }
                }
                withContext(Dispatchers.IO+NonCancellable) {
                    if(quick) rolling.take()
                    files.forEach { it.delete() }
                }
                state.update { it.copy(busy=false,progress="") }
            }
        }
    }

    private fun raw(options:Options) {
        if(state.value.busy || !state.value.open) return
        if(!lens.raw || night || hdr) { notify("RAW unavailable on this lens or extension");return }
        if(model.hot.value>=3) { notify("Let the phone cool first");return }
        val manual=state.value.manual
        val pair=model.prefs.value.flag("rawPair")
        val context=view.context
        state.update { it.copy(busy=true,progress="RAW") }
        shot=scope.launch {
            var detached=false
            try {
                for(i in options.timer downTo 1) {
                    state.update { it.copy(progress="RAW in $i s") }
                    delay(1000)
                }
                val physical=degrees()
                detach()
                detached=true
                val message=withContext(Dispatchers.IO) {
                    RawPhoto(context,lens.id,::notify).use { it.capture(model.album,physical,manual,pair) }
                }
                notify(message)
            } catch(_:TimeoutCancellationException) { notify("RAW camera timed out") }
            catch(_:CancellationException) { }
            catch(e:Exception) { notify("RAW failed · ${e.message}") }
            catch(_:OutOfMemoryError) { notify("Insufficient memory for RAW capture") }
            finally {
                state.update { it.copy(busy=false,progress="") }
                if(detached && scope.isActive) {
                    start()
                    this@PhotoSession.manual(manual)
                }
            }
        }
    }

    fun shutter(options: Options) {
        val kind=model.prefs.value.capture
        if(kind=="RAW") { raw(options);return }
        if(kind!="Photo") { sequence(options,kind);return }
        if (state.value.busy || !state.value.open) return
        state.update { it.copy(busy=true) }
        shot = scope.launch {
            try {
                for (second in options.timer downTo 1) {
                    state.update { it.copy(countdown=second) }
                    delay(1000)
                }
                state.update { it.copy(countdown=0) }
                check(state.value.open) { "Camera closed" }
                val display = view.display?.rotation ?: 0
                photo.targetRotation = when(if(rotation.canDetectOrientation()) orientation else display) {
                    1 -> android.view.Surface.ROTATION_90
                    2 -> android.view.Surface.ROTATION_180
                    3 -> android.view.Surface.ROTATION_270
                    else -> android.view.Surface.ROTATION_0
                }
                val ratio = aspect(options)
                val (w,h) = cropSize(view.width,view.height,display,photo.targetRotation,ratio)
                photo.setCropAspectRatio(Rational(w,h))
                val look=model.look.value
                withContext(NonCancellable) {
                    val target = model.album.reserve(Format.PHOTO)
                    var success = false
                    var temp:File?=null
                    var face=false
                    try {
                        scope.ensureActive()
                        val builder=if(look.style==Style.ORIGINAL) ImageCapture.OutputFileOptions.Builder(target.stream)
                            else {
                                val path=withContext(Dispatchers.IO) {
                                    File.createTempFile("capture_",".jpg",view.context.cacheDir)
                                }
                                temp=path
                                ImageCapture.OutputFileOptions.Builder(path)
                            }
                        val output = builder.setMetadata(
                            ImageCapture.Metadata().apply { isReversedHorizontal = lens.front && options.mirror }
                        ).build()
                        suspendCoroutine<Unit> { cont ->
                            photo.takePicture(output,ContextCompat.getMainExecutor(view.context),
                                object : ImageCapture.OnImageSavedCallback {
                                    override fun onImageSaved(result: ImageCapture.OutputFileResults) = cont.resume(Unit)
                                    override fun onError(error: ImageCaptureException) = cont.resumeWithException(error)
                                })
                        }
                        temp?.let { file ->
                            face=withContext(Dispatchers.IO) { Still.write(file,target.stream,look,view.context,model.prefs.value.number("jpeg",96)) }
                        }
                        success = true
                    } finally {
                        withContext(Dispatchers.IO) { temp?.delete() }
                        model.album.finish(target,success)
                    }
                    if(look.style==Style.BEAUTY && !face) notify("No face found · Natural applied")
                    notify("Saved  ·  ${target.name}")
                }
            } catch (_: CancellationException) { }
            catch (_: OutOfMemoryError) { notify("Insufficient processing memory. Choose Original.") }
            catch (e: Exception) { notify("Photo failed · ${e.message ?: "Check storage"}") }
            finally { state.update { it.copy(busy=false,countdown=0) } }
        }
    }
}
