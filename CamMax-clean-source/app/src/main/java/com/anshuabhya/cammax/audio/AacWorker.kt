package com.anshuabhya.cammax.audio

import android.content.Context
import android.media.*
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class Packet {
    val buffer: ByteBuffer = ByteBuffer.allocateDirect(4096)
    var pts = 0L
    var flags = 0
}

// Bounded compressed output. A stalled storage device cannot consume unbounded memory.
class AacWorker(context: Context, choice: MicChoice, meter: (Meter)->Unit, private val fail: (String)->Unit) {
    private val mic = Microphone(context,choice,meter)
    private val running = AtomicBoolean(true)
    private val info = MediaCodec.BufferInfo()
    private var codec: MediaCodec? = null
    private var last = -1L
    @Volatile var format: MediaFormat? = null
        private set
    val packets = ArrayBlockingQueue<Packet>(256)
    private val pool = ArrayBlockingQueue<Packet>(256).apply { repeat(256) { add(Packet()) } }
    fun recycle(packet: Packet) { pool.add(packet) }
    private val worker = thread(start=false,name="CamMax-PCM") {
        try {
            mic.run({running.get()}) { block,n,hz,pts ->
                try { encode(block,n,hz,pts) }
                catch (e: Exception) { running.set(false); fail(e.message ?: "Audio encoder failed") }
            }
        } catch (e: Exception) { fail(e.message ?: "Microphone failed") }
        finally {
            codec?.let { encoder ->
                try {
                    val end = System.nanoTime()+1_000_000_000L
                    var queued = false
                    var ended=false
                    while (System.nanoTime()<end) {
                        if (!queued) {
                            val i = encoder.dequeueInputBuffer(1000)
                            if (i>=0) {
                                encoder.queueInputBuffer(i,0,0,last+1,MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                queued = true
                            }
                        }
                        if (drain(encoder,2000)) { ended=true;break }
                    }
                    if(!ended) fail("AAC final drain timed out")
                } catch (e: Exception) { fail("Audio drain interrupted") }
                finally { runCatching { encoder.stop() }; encoder.release() }
            }
        }
    }
    fun start() = worker.start()
    fun stop() { running.set(false) }
    fun await() { worker.join(3500); if (worker.isAlive) fail("Microphone shutdown delayed") }

    private fun encode(block: PcmBlock,n: Int,hz: Int,pts: Long) {
        val encoder = codec ?: MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).also {
            codec = it
            val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC,hz,1).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE,MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE,if (hz>=44100) 128000 else 64000)
                setInteger(MediaFormat.KEY_PCM_ENCODING,AudioFormat.ENCODING_PCM_16BIT)
            }
            it.configure(f,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE)
            it.start()
        }
        drain(encoder,0)
        val index = encoder.dequeueInputBuffer(30_000)
        check(index>=0) { "AAC encoder input stalled" }
        val input = requireNotNull(encoder.getInputBuffer(index))
        input.clear()
        block.write16(input,n)
        last = maxOf(last+1,pts)
        encoder.queueInputBuffer(index,0,n*2,last,0)
        drain(encoder,0)
    }

    private fun drain(encoder: MediaCodec, wait: Long): Boolean {
        while (true) {
            val index = encoder.dequeueOutputBuffer(info,wait)
            when {
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> format = encoder.outputFormat
                index < 0 -> return false
                else -> try {
                    if (info.size>0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG==0) {
                        val buffer = requireNotNull(encoder.getOutputBuffer(index))
                        buffer.position(info.offset)
                        val packet=pool.poll(50,TimeUnit.MILLISECONDS) ?: error("Storage too slow for audio")
                        check(info.size<=packet.buffer.capacity()) { "Unexpected AAC buffer size" }
                        buffer.limit(info.offset+info.size)
                        packet.buffer.clear()
                        packet.buffer.put(buffer)
                        packet.buffer.flip()
                        packet.pts=info.presentationTimeUs
                        packet.flags=info.flags
                        packets.add(packet)
                    }
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0) return true
                } finally { encoder.releaseOutputBuffer(index,false) }
            }
        }
    }
}
