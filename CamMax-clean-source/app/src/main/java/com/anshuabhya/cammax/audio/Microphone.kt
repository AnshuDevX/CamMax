@file:Suppress("DEPRECATION")
package com.anshuabhya.cammax.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.*
import android.media.audiofx.AudioEffect
import android.media.audiofx.NoiseSuppressor
import android.os.*
import com.anshuabhya.cammax.recording.*
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.*

data class MicChoice(val id: Int? = null, val fallback: Boolean = false, val voice: VoiceSettings = VoiceSettings())
data class Meter(val name: String = "", val peak: Float = 0f, val clip: Boolean = false,
                 val warning: String = "", val input: String = "", val processing: String = "")

fun AudioDeviceInfo.radio() = type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
    (Build.VERSION.SDK_INT >= 31 && type == AudioDeviceInfo.TYPE_BLE_HEADSET)

fun AudioDeviceInfo.label(): String {
    val kind = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Internal"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Headset"
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth SCO"
        else -> if (radio()) "Bluetooth LE" else "Input $id"
    }
    return "$kind · $productName"
}

fun AudioManager.inputs() = getDevices(AudioManager.GET_DEVICES_INPUTS).filter {
    it.isSource && it.type != AudioDeviceInfo.TYPE_TELEPHONY && (Build.VERSION.SDK_INT < 31 || it.type != AudioDeviceInfo.TYPE_REMOTE_SUBMIX)
}

private class Communication(private val am: AudioManager) : Closeable {
    private var previous: AudioDeviceInfo? = null
    private var oldMode = am.mode
    private var changed = false
    private var sco = false

    fun select(device: AudioDeviceInfo) {
        if (!device.radio()) return
        if (Build.VERSION.SDK_INT >= 31) {
            val output = am.availableCommunicationDevices.firstOrNull {
                it.type == device.type && (it.address == device.address || it.productName == device.productName)
            } ?: error("Bluetooth communication route unavailable")
            previous = am.communicationDevice
            am.mode = AudioManager.MODE_IN_COMMUNICATION
            changed = true
            check(am.setCommunicationDevice(output)) { "Bluetooth route rejected" }
        } else {
            am.mode = AudioManager.MODE_IN_COMMUNICATION
            changed = true
            if (!am.isBluetoothScoOn) {
                sco = true
                am.startBluetoothSco()
                am.isBluetoothScoOn = true
            }
        }
    }
    override fun close() {
        if (!changed) return
        changed = false
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                val old = previous
                if (old == null || !am.setCommunicationDevice(old)) am.clearCommunicationDevice()
            } else if (sco) {
                am.isBluetoothScoOn = false
                am.stopBluetoothSco()
            }
        } finally { am.mode = oldMode }
    }
}

private data class Source(val recorder: AudioRecord, val encoding: Pcm)

class Microphone(private val context: Context, private val choice: MicChoice,
    private val meter: (Meter)->Unit, private val processor: AudioProcessor = AudioProcessor { _,_,_ -> }) {
    private val am = context.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val changed = AtomicBoolean(true)
    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) { changed.set(true) }
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) { changed.set(true) }
    }
    private val routing = AudioRouting.OnRoutingChangedListener { changed.set(true) }

    @SuppressLint("MissingPermission")
    private fun open(preferred: AudioDeviceInfo?, fixedRate: Int?): Source {
        check(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
            { "Microphone permission required" }
        val encodings = buildList {
            if (Build.VERSION.SDK_INT >= 31 && preferred?.encodings?.contains(AudioFormat.ENCODING_PCM_24BIT_PACKED)==true)
                add(AudioFormat.ENCODING_PCM_24BIT_PACKED to Pcm.S24)
            add(AudioFormat.ENCODING_PCM_FLOAT to Pcm.FLOAT)
            add(AudioFormat.ENCODING_PCM_16BIT to Pcm.S16)
        }
        for (rate in fixedRate?.let { listOf(it) } ?: listOf(48000,44100,32000,16000)) {
            for ((encoding,pcm) in encodings) {
                var rec: AudioRecord? = null
                try {
                    val min = AudioRecord.getMinBufferSize(rate,AudioFormat.CHANNEL_IN_MONO,encoding)
                    if (min <= 0) continue
                    val source = when {
                        !choice.voice.enabled -> if (preferred?.radio()==true)
                            MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.MIC
                        preferred?.radio()==true -> MediaRecorder.AudioSource.VOICE_RECOGNITION
                        am.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED)=="true" ->
                            MediaRecorder.AudioSource.UNPROCESSED
                        else -> MediaRecorder.AudioSource.VOICE_RECOGNITION
                    }
                    val r = AudioRecord.Builder().setAudioSource(source)
                        .setAudioFormat(AudioFormat.Builder().setSampleRate(rate)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(encoding).build())
                        .setBufferSizeInBytes(maxOf(min*2,rate/5*pcm.bytes)).build()
                    rec = r
                    check(r.state == AudioRecord.STATE_INITIALIZED && r.channelCount == 1 &&
                        r.sampleRate == rate && r.audioFormat == encoding)
                    if (preferred != null) check(r.setPreferredDevice(preferred))
                    r.addOnRoutingChangedListener(routing,main)
                    r.startRecording()
                    check(r.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                    return Source(r,pcm)
                } catch (e: SecurityException) { rec?.release(); throw e }
                catch (_: Exception) { rec?.release() }
            }
        }
        error("No compatible mono microphone format or route")
    }

    // Called only on the independent PCM worker. No video or filesystem work on this thread.
    fun run(active: ()->Boolean, consume: PcmSink) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        var wanted = choice.id
        var rate: Int? = null
        var warning = ""
        var retries = 0
        var nextPts = -1L
        var encodedRate = 0
        am.registerAudioDeviceCallback(devices,main)
        try {
            while (active()) {
                val selected = am.inputs().find { it.id == wanted }
                try {
                    Communication(am).use { comm ->
                        if (wanted != null) {
                            checkNotNull(selected) { "Selected microphone disconnected" }
                            if (selected.radio() && Build.VERSION.SDK_INT >= 31)
                                check(context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED)
                                    { "Nearby devices permission required" }
                            comm.select(selected)
                        }
                        val (rec,pcm) = open(selected,if(choice.voice.enabled && encodedRate==48000) null else rate)
                        var ns: NoiseSuppressor? = null
                        var pipe: VoicePipeline? = null
                        try {
                            val hz = rec.sampleRate
                            rate = hz
                            val block = PcmBlock(hz/100,pcm)
                            if (choice.voice.enabled && NoiseSuppressor.isAvailable()) {
                                ns = runCatching { NoiseSuppressor.create(rec.audioSessionId) }.getOrNull()
                                runCatching { ns?.enabled=false }
                            }
                            val competing = choice.voice.enabled && runCatching {
                                ns?.enabled==true || (Build.VERSION.SDK_INT>=29 &&
                                    rec.activeRecordingConfiguration?.effects?.any { it.type==AudioEffect.EFFECT_TYPE_NS }==true)
                            }.getOrDefault(true)
                            val voice = VoicePipeline(hz,choice.voice,competing,consume)
                            pipe=voice
                            check(encodedRate==0 || encodedRate==voice.outputRate) { "Input recovery would change AAC rate" }
                            encodedRate=voice.outputRate
                            val timestamp = AudioTimestamp()
                            var frames = 0L
                            var nextMeter = 0L
                            var lastRead = System.nanoTime()
                            var mismatch = 0L
                            var clipUntil = 0L
                            var maxPeak = 0f
                            var actual: AudioDeviceInfo? = null
                            var silenced = false
                            changed.set(true)
                            while (active()) {
                                val now = System.nanoTime()
                                if (changed.getAndSet(false) || now >= nextMeter) {
                                    val oldRoute = actual?.id
                                    actual = rec.routedDevice
                                    if (oldRoute!=null && oldRoute!=actual?.id && wanted==null)
                                        warning = "Input changed · check microphone"
                                    if (Build.VERSION.SDK_INT >= 29) silenced = rec.activeRecordingConfiguration?.isClientSilenced == true
                                    if (actual == null || (wanted != null && actual.id != wanted) || silenced) {
                                        if (mismatch == 0L) mismatch = now
                                    } else mismatch = 0L
                                    val expired = mismatch > 0 && now-mismatch > if (selected?.radio()==true) 4_000_000_000L else 1_000_000_000L
                                    if (silenced && expired) error("Microphone silenced by Android")
                                    when (routeDecision(wanted,actual?.id,expired,choice.fallback)) {
                                        RouteDecision.STOP,RouteDecision.FALLBACK -> error("Microphone disconnected or route rejected")
                                        else -> Unit
                                    }
                                    meter(Meter(actual?.label().orEmpty(),maxPeak,now < clipUntil,
                                        if (silenced) "Audio interrupted" else if (mismatch>0) "Waiting for requested input" else warning,
                                        "$hz Hz · $pcm mono",voice.mode + if (voice.frames>0)
                                            " · ${voice.frames} frames · ${voice.maxMicros} µs peak" else ""))
                                    voice.resetMeter()
                                    nextMeter = now + 80_000_000L
                                    maxPeak = 0f
                                }
                                block.input.clear()
                                val bytes = rec.read(block.input,block.input.capacity(),AudioRecord.READ_NON_BLOCKING)
                                if (bytes == 0) {
                                    check(now-lastRead < 2_000_000_000L) { "Microphone stalled" }
                                    Thread.sleep(3)
                                    continue
                                }
                                check(bytes > 0) { "Audio capture interrupted ($bytes)" }
                                lastRead = now
                                val count = block.convert(bytes,processor,hz)
                                val predicted = if (rec.getTimestamp(timestamp,AudioTimestamp.TIMEBASE_MONOTONIC)==AudioRecord.SUCCESS)
                                    timestamp.nanoTime/1000 + (frames-timestamp.framePosition)*1_000_000L/hz else 0L
                                frames += count
                                if (mismatch != 0L || actual == null) continue
                                val approx = now/1000-count*1_000_000L/hz
                                val estimate=if (abs(predicted-approx)<250_000) predicted else approx
                                val pts=sampleTime(nextPts,estimate)
                                nextPts=pts+count*1_000_000L/hz
                                voice.push(block,count,pts)
                                maxPeak = maxOf(maxPeak,voice.peak)
                                if (block.peak >= .999f) clipUntil = now+1_000_000_000
                                if (frames > hz*3L) retries = 0
                            }
                        } finally {
                            try { pipe?.flush() } finally {
                            pipe?.close()
                            ns?.release()
                            rec.removeOnRoutingChangedListener(routing)
                            runCatching { rec.stop() }
                            rec.release()
                            }
                        }
                    }
                } catch (e: Exception) {
                    if (!active()) break
                    if (wanted != null && choice.fallback) {
                        wanted = null
                        warning = "Selected mic lost · using automatic input"
                    } else {
                        if (++retries > 1) throw e
                        warning = "Audio interrupted · reconnecting"
                    }
                    meter(Meter(warning=warning))
                    Thread.sleep(120)
                }
            }
        } finally { am.unregisterAudioDeviceCallback(devices) }
    }
}
