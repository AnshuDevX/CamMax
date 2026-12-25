package com.anshuabhya.cammax.audio

import java.io.Closeable
import kotlin.math.*

data class VoiceSettings(val enabled: Boolean = true, val mix: Float = .8f, val gain: Float = 0f,
                         val wind: Int = 0, val hum: Int = 0)

internal object NativeVoice {
    val loaded = try { System.loadLibrary("cammax_audio"); true }
        catch (_: LinkageError) { false }
        catch (_: SecurityException) { false }
    external fun create(mix: Float, db: Float, cutoff: Int, notch: Int): Long
    external fun runFrame(handle: Long, input: FloatArray, output: FloatArray): Float
    external fun destroy(handle: Long)
}

fun interface PcmSink {
    fun accept(block: PcmBlock, count: Int, rate: Int, pts: Long)
}

// Each supported input rate has an integral number of samples in 10 ms.
// Keep the previous 12 samples and look into the next block for a centered sinc kernel.
internal class RateConverter(val rate: Int) {
    val size = rate/100
    private val tail = FloatArray(12)
    private val weights = FloatArray(480*24)
    init {
        require(rate==48000 || rate==44100 || rate==32000 || rate==16000)
        if (rate!=48000) for (i in 0 until 480) {
            val fraction = (i*size % 480)/480.0
            var sum=0.0
            for (j in 0 until 24) {
                val x = PI*(j-11-fraction)
                val v = if (abs(x)<1e-8) 1.0 else sin(x)/x*(.5+.5*cos(x/12))
                weights[i*24+j]=v.toFloat()
                sum+=v
            }
            for (j in 0 until 24) weights[i*24+j] /= sum.toFloat()
        }
    }

    fun convert(frame: FloatArray, next: FloatArray, dst: FloatArray) {
        if (rate==48000) { frame.copyInto(dst,0,0,480); return }
        for (i in 0 until 480) {
            val base=i*size/480-11
            var y=0f
            for (j in 0 until 24) {
                val k=base+j
                val x=when {
                    k<0 -> tail[12+k]
                    k>=size -> next[k-size]
                    else -> frame[k]
                }
                y+=x*weights[i*24+j]
            }
            dst[i]=y.coerceIn(-1f,1f)
        }
        frame.copyInto(tail,0,size-12,size)
    }
}

// Fixed-capacity framing for arbitrary AudioRecord reads. Carries original source PTS across lookahead.
internal class FrameBuffer(val rate: Int, val submit: FrameSink) {
    fun interface FrameSink { fun send(frame: FloatArray, count: Int, pts: Long) }
    private val converter=RateConverter(rate)
    private val size=converter.size
    private val buffer=FloatArray(size)
    private val pending=FloatArray(size)
    private val converted=FloatArray(480)
    private var filled=0
    private var start=0L
    private var pendingPts=0L
    private var waiting=false

    fun push(samples: FloatArray,n: Int,pts: Long) {
        require(n in 0..samples.size)
        var offset=0
        while (offset<n) {
            if (filled==0) start=pts+offset*1_000_000L/rate
            val take=min(size-filled,n-offset)
            samples.copyInto(buffer,filled,offset,offset+take)
            offset+=take
            filled+=take
            if (filled==size) {
                if (rate==48000) submit.send(buffer,480,start)
                else {
                    if (waiting) {
                        converter.convert(pending,buffer,converted)
                        submit.send(converted,480,pendingPts)
                    }
                    waiting=true
                    pendingPts=start
                    buffer.copyInto(pending)
                }
                filled=0
            }
        }
    }

    fun finish() {
        buffer.fill(0f,filled)
        if (waiting) {
            converter.convert(pending,buffer,converted)
            submit.send(converted,480,pendingPts)
            waiting=false
        }
        if (filled>0) {
            pending.fill(0f)
            converter.convert(buffer,pending,converted)
            submit.send(converted,(filled*480+size/2)/size,start)
            filled=0
        }
    }
}

internal class VoicePipeline(private val hz: Int, private val settings: VoiceSettings,
    conflict: Boolean, private val sink: PcmSink) : Closeable {
    private var handle=if (!settings.enabled || conflict || !NativeVoice.loaded) 0L else try {
        NativeVoice.create(settings.mix,settings.gain,settings.wind,settings.hum)
    } catch (_: UnsatisfiedLinkError) { 0L }
    private val frame=PcmBlock(480,Pcm.FLOAT)
    private val zeros=FloatArray(480)
    private var previousSize=0
    private var previousPts=0L
    private val stream=if (handle!=0L) FrameBuffer(hz,::send) else null
    val outputRate = if (stream!=null) 48000 else hz
    var peak=0f
        private set
    var speech=0f
        private set
    var frames=0L
        private set
    var maxMicros=0L
        private set
    val mode=when {
        !settings.enabled -> "Processing off"
        conflict -> "Bypass · device suppression active"
        stream==null -> "Bypass · RNNoise unavailable"
        else -> "RNNoise · 48 kHz · ${(settings.mix*100).roundToInt()}% wet"
    }
    fun resetMeter() { peak=0f; maxMicros=0 }
    fun push(input: PcmBlock, count: Int, pts: Long) {
        if (stream==null) {
            peak=maxOf(peak,input.peak)
            sink.accept(input,count,hz,pts)
        } else stream.push(input.samples,count,pts)
    }
    private fun send(samples: FloatArray, count: Int, pts: Long) {
        val begin=System.nanoTime()
        speech=NativeVoice.runFrame(handle,samples,frame.samples)
        maxMicros=maxOf(maxMicros,(System.nanoTime()-begin)/1000)
        if (previousSize>0) {
            frame.measure(previousSize)
            peak=maxOf(peak,frame.peak)
            sink.accept(frame,previousSize,48000,previousPts)
            frames++
        }
        previousSize=count
        previousPts=pts
    }
    fun flush() {
        stream?.finish()
        if (previousSize>0) send(zeros,0,0L)
    }
    override fun close() {
        if (handle!=0L) NativeVoice.destroy(handle)
        handle=0
    }
}
