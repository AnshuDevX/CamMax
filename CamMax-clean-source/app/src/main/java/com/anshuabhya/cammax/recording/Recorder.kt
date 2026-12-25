package com.anshuabhya.cammax.recording

import android.content.Context
import com.anshuabhya.cammax.thermal
import com.anshuabhya.cammax.imaging.*
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics as Key
import android.media.*
import android.os.*
import android.view.Surface
import com.anshuabhya.cammax.audio.*
import com.anshuabhya.cammax.storage.Album
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.math.abs

data class VideoStatus(val stage: Stage = Stage.PHOTO, val config: Selection? = null,
    val duration: Long = 0, val measured: Double = 0.0, val meter: Meter = Meter(),
    val maxZoom:Float=1f,val gpu:String="", val testing: Boolean = false, val result: String = "")

private fun clock() = System.nanoTime()/1000

class Recorder(private val app: Context, private val album: Album,private val analysis:Analysis, private val notify: (String)->Unit,
               private val look: ()->Look, private val validated:(Selection)->Unit) {
    private val state = MutableStateFlow(VideoStatus())
    val status = state.asStateFlow()
    private val stop = AtomicBoolean()
    private val failure = AtomicReference<String?>(null)
    private val checkingMic = AtomicBoolean()
    @Volatile private var worker: Thread? = null
    @Volatile private var paused = false
    @Volatile private var angle = 0
    private var deferredTexture:SurfaceTexture?=null
    @Synchronized fun detach(texture:SurfaceTexture):Boolean {
        finish()
        if(worker==null) return true
        deferredTexture=texture
        return false
    }
    @Volatile private var feedOwner:CameraFeed?=null
    @Volatile private var cancelled=false
    private var alternatives=emptyList<Selection>()
    fun zoom(value:Float) { feedOwner?.zoom(value) }
    private var micChoice = MicChoice()
    private val meter: (Meter)->Unit = { value -> state.update { it.copy(meter=value) } }

    @Synchronized private fun move(next: Stage) {
        check(state.value.stage.allows(next))
        state.update { it.copy(stage=next) }
    }
    @Synchronized fun test(choice: MicChoice) {
        if (state.value.testing || state.value.stage!=Stage.PHOTO) return
        checkingMic.set(true)
        state.update { it.copy(testing=true,meter=Meter()) }
        thread(name="CamMax-mic-test") {
            try { Microphone(app,choice,meter).run({checkingMic.get()}) { _,_,_,_ -> } }
            catch (e: Exception) { notify(e.message ?: "Microphone test failed") }
            finally { state.update { it.copy(testing=false,meter=Meter()) } }
        }
    }
    fun stopTest() { checkingMic.set(false) }

    @Synchronized fun prepare(configs:List<Selection>,choice:MicChoice,degrees:Int) {
        if (state.value.stage!=Stage.PHOTO || state.value.testing) return
        val config=configs.first()
        alternatives=configs.drop(1)
        angle=degrees
        cancelled=false
        stop.set(false)
        paused = false
        failure.set(null)
        micChoice = choice
        state.value = VideoStatus(config=config,result=state.value.result)
        move(Stage.CHECKING)
    }

    @Synchronized fun attach(texture: SurfaceTexture) {
        if (worker!=null || state.value.stage!=Stage.CHECKING) return
        val config = requireNotNull(state.value.config)
        val next=thread(start=false,name="CamMax-mux") { record(texture,config) }
        worker=next
        next.start()
    }

    fun pause(value: Boolean) { paused=value }
    @Synchronized fun finish() {
        stopTest()
        cancelled=true
        stop.set(true)
        if (worker==null && state.value.stage==Stage.CHECKING) {
            move(Stage.SAVING)
            move(Stage.PHOTO)
        }
    }
    private fun fail(reason: String) {
        if (!stop.get() || state.value.stage==Stage.SAVING) failure.compareAndSet(null,reason)
        stop.set(true)
    }

    private fun record(texture: SurfaceTexture,c: Selection) {
        var gpu:Stream?=null
        var camera: CameraFeed? = null
        var codec: MediaCodec? = null
        var surface: Surface? = null
        var audio: AacWorker? = null
        var file: Mp4? = null
        var output: MediaFormat? = null
        var result = ""
        val mode = c.mode
        lateinit var geometry:ClipGeometry
        val info = MediaCodec.BufferInfo()
        var offset: Long? = null
        var window = -1L
        var count = 0
        var lastFrame = clock()
        var lastUi = 0L
        var nextStorage = 0L
        var startDeadline = Long.MAX_VALUE
        var lastKeyRequest = 0L
        var lastActive = 0L
        var measured = 0.0
        fun requestKey(encoder: MediaCodec) {
            encoder.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME,0) })
            lastKeyRequest = clock()
        }
        fun drain(encoder: MediaCodec,wait: Long): Boolean {
            val index = encoder.dequeueOutputBuffer(info,wait)
            if (index==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val actual = encoder.outputFormat
                output = actual
                check(actual.getInteger(MediaFormat.KEY_WIDTH)==geometry.encodedWidth &&
                    actual.getInteger(MediaFormat.KEY_HEIGHT)==geometry.encodedHeight &&
                    actual.getString(MediaFormat.KEY_MIME)==mode.mime) { "Encoder changed video format" }
            }
            if (index<0) return false
            try {
                if (info.size>0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG==0) {
                    val now = clock()
                    val raw = info.presentationTimeUs
                    if (offset==null) {
                        val real = camera?.characteristics?.get(Key.SENSOR_INFO_TIMESTAMP_SOURCE)==Key.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME
                        val delta = now-SystemClock.elapsedRealtimeNanos()/1000
                        offset = when {
                            real && abs(raw+delta-now)<1_000_000 -> delta
                            abs(raw-now)<1_000_000 -> 0L
                            else -> now-raw
                        }
                    }
                    lastFrame = now
                    if (window<0) window=raw else count++
                    if (raw-window>=400_000) {
                        measured = count*1_000_000.0/(raw-window)
                        window=raw
                        count=0
                        if (state.value.stage==Stage.CHECKING && !stop.get() &&
                            measured >= mode.fps*.95 && measured <= mode.fps*1.05) {
                            move(Stage.READY)
                            move(Stage.STARTING)
                        }
                    }
                    if (file?.started==true && state.value.stage!=Stage.PAUSED && !paused)
                        file?.video(requireNotNull(encoder.getOutputBuffer(index)),info,raw+requireNotNull(offset))
                }
                return info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0
            } finally { encoder.releaseOutputBuffer(index,false) }
        }
        try {
            val encoder = MediaCodec.createByCodecName(mode.encoder)
            codec = encoder
            val feed = CameraFeed(app,c,::fail)
            camera = feed
            feedOwner=feed
            val sensor=requireNotNull(feed.characteristics[Key.SENSOR_ORIENTATION])
            val front=feed.characteristics[Key.LENS_FACING]==Key.LENS_FACING_FRONT
            val transpose=c.processed && runCatching {
                encoder.codecInfo.getCapabilitiesForType(mode.mime).videoCapabilities
                    ?.areSizeAndRateSupported(c.crop.height,c.crop.width,mode.fps.toDouble())==true
            }.getOrDefault(false)
            geometry=ClipGeometry(c.crop.width,c.crop.height,sensor,angle,front,c.processed,transpose,c.mirror)
            val format = MediaFormat.createVideoFormat(mode.mime,geometry.encodedWidth,geometry.encodedHeight).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE,c.bitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE,mode.fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,1)
                if (Build.VERSION.SDK_INT>=29) setInteger(MediaFormat.KEY_MAX_B_FRAMES,0)
            }
            encoder.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE)
            val sink = encoder.createInputSurface()
            surface = sink
            encoder.start()
            state.update { it.copy(maxZoom=feed.maxZoom) }
            if (stop.get()) return
            if(!c.processed) feed.start(texture,sink)
            else {
                check(!mode.constrained) { "High-speed sessions require Original" }
                val stream=Stream(look,mode.fps,analysis,::fail)
                gpu=stream
                val gyro=c.stabilization=="Enhanced"
                if(gyro) check(feed.characteristics[Key.SENSOR_INFO_TIMESTAMP_SOURCE]==Key.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME) {
                    "Select Auto stabilization for this camera"
                }
                feed.start(null,stream.connect(texture,sink,mode.size.width,mode.size.height,mode.preview.width,mode.preview.height,geometry,c.crop.width,c.crop.height,gyro,front))
            }
            val opened = clock()
            lastFrame = opened
            val storage = StatFs(Environment.getExternalStorageDirectory().absolutePath)
            val reserve = maxOf(32L*1024*1024,c.bitrate.toLong()/2)
            while (!stop.get()) {
                val now = clock()
                val stage = state.value.stage
                if (now>=nextStorage) {
                    if(app.thermal()>=4) { cancelled=true;error("Phone too hot. Let it cool before recording.") }
                    storage.restat(Environment.getExternalStorageDirectory().absolutePath)
                    check(storage.availableBytes>reserve) { "Low storage · recording stopped" }
                    nextStorage = now+1_000_000
                }
                check(now-lastFrame<4_000_000) { "Video stream interrupted" }
                if (stage==Stage.CHECKING) check(now-opened<8_000_000) { "Requested frame rate was not sustained" }
                if (stage==Stage.STARTING && file==null) {
                    check(measured in mode.fps*.95..mode.fps*1.05) { "Frame rate changed · check this mode again" }
                    val target = runBlocking { album.beginVideo() }
                    if (c.sound) audio = AacWorker(app,micChoice,meter,::fail)
                    file = Mp4(target,c,audio)
                    audio?.start()
                    startDeadline = clock()+12_000_000
                }
                val active = file
                if (active!=null && stage==Stage.STARTING) {
                    check(now<startDeadline) { "Timed out waiting for microphone or video keyframe" }
                    if (!active.started && output!=null && (!c.sound || audio?.format!=null)) {
                        active.begin(requireNotNull(output),geometry.metadata,clock())
                        gpu?.lapse=c.lapse
                        requestKey(encoder)
                    }
                    if (active.frames>0 && (!c.sound || active.audioCount>0)) {
                        move(Stage.RECORDING)
                        validated(c)
                        lastActive=now
                    }
                }
                if (stage==Stage.RECORDING && paused) {
                    active?.pause(now)
                    move(Stage.PAUSED)
                } else if (stage==Stage.PAUSED && !paused && active!=null) {
                    if (!active.needsKey) {
                        active.resume()
                        requestKey(encoder)
                    }
                    move(Stage.RECORDING)
                    lastActive=now
                }
                if (stage==Stage.RECORDING && active?.needsKey==true) {
                    check(now-lastActive<5_000_000) { "Encoder did not resume" }
                    if (now-lastKeyRequest>1_000_000) requestKey(encoder)
                }
                drain(encoder,5000)
                active?.drainAudio()
                if (now-lastUi>150_000) {
                    state.update { it.copy(duration=active?.duration ?: 0,measured=measured,gpu=gpu?.diagnostic.orEmpty()) }
                    lastUi=now
                }
            }
        } catch (e: Exception) { fail(e.cause?.message ?: e.message ?: "Video session failed") }
        finally {
            val retry=state.value.stage==Stage.CHECKING && failure.get()!=null && alternatives.isNotEmpty()
            feedOwner=null
            move(Stage.SAVING)
            audio?.stop()
            runCatching { camera?.close() }
            runCatching { gpu?.shutdown(true) }
            val active = file
            if (active!=null && active.started && codec!=null) {
                runCatching {
                    codec.signalEndOfInputStream()
                    val end = clock()+2_000_000
                    var drained = false
                    while (clock()<end && !drained) {
                        drained = drain(codec,5000)
                        active.drainAudio()
                    }
                    if (!drained) failure.compareAndSet(null,"Final encoder frames may be missing")
                }.onFailure { failure.compareAndSet(null,"Final video drain interrupted") }
            }
            audio?.await()
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { surface?.release() }
            if (active!=null) {
                runCatching { active.drainAudio() }
                runCatching { active.close() }.onFailure { failure.compareAndSet(null,"MP4 finalization interrupted") }
                try {
                    val properties = runBlocking { album.endVideo(active.target,active.frames>0,geometry) }
                    result = if (active.frames==0L) "Recording ended before a keyframe"
                        else "${active.target.name} · $properties"
                    if (c.sound && active.frames>0 && (active.audioCount==0L || properties.endsWith("silent")))
                        failure.compareAndSet(null,"Audio missing · saved video for recovery")
                } catch (e: Exception) { result = "Pending recovery · ${active.target.name}" }
            }
            val message = listOfNotNull(failure.get(),result.takeIf { it.isNotEmpty() }).joinToString("\n")
            synchronized(this) {
                if(retry && !cancelled) {
                    val next=alternatives.first()
                    alternatives=alternatives.drop(1)
                    failure.set(null)
                    stop.set(false)
                    state.value=VideoStatus(stage=Stage.CHECKING,config=next)
                    val nextThread=thread(start=false,name="CamMax-mux") { record(texture,next) }
                    worker=nextThread
                    nextThread.start()
                    return
                }
                deferredTexture?.release()
                deferredTexture=null
                worker=null
                state.update { it.copy(result=message.ifEmpty { it.result },meter=Meter()) }
                move(Stage.PHOTO)
            }
            if (message.isNotEmpty()) notify(when {
                result.startsWith("Pending") -> "Save interrupted. Reopen CamMax to retry."
                failure.get()!=null -> failure.get()?.takeIf { it.length<86 } ?: "Could not record. Try Automatic in Video settings."
                result.startsWith("CAMX") -> "Video saved"
                else -> result
            })
        }
    }
}
