package com.anshuabhya.cammax.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt

fun interface AudioProcessor {
    // Mono normalized PCM. Process in place without retaining this reusable array.
    fun process(samples: FloatArray, count: Int, rate: Int)
}

// Suppress small scheduler jitter without erasing a genuine route interruption.
fun sampleTime(next:Long, estimate:Long):Long =
    if(next<0 || estimate-next>20_000L) estimate else next

enum class Pcm(val bytes: Int) { S16(2), S24(3), FLOAT(4) }

class PcmBlock(val capacity: Int, val format: Pcm) {
    val input: ByteBuffer = ByteBuffer.allocateDirect(capacity*format.bytes).order(ByteOrder.LITTLE_ENDIAN)
    val samples = FloatArray(capacity)
    var peak = 0f
        private set
    fun convert(bytes: Int, processor: AudioProcessor, rate: Int): Int {
        require(bytes in 1..input.capacity() && bytes % format.bytes == 0)
        input.position(0)
        val n = bytes/format.bytes
        for (i in 0 until n) samples[i] = when (format) {
            Pcm.S16 -> input.short / 32768f
            Pcm.FLOAT -> input.float.let { if (it.isFinite()) it.coerceIn(-1f,1f) else 0f }
            Pcm.S24 -> {
                val lo = input.get().toInt() and 255
                val mid = input.get().toInt() and 255
                val hi = input.get().toInt()
                (lo or (mid shl 8) or (hi shl 16)) / 8388608f
            }
        }
        processor.process(samples,n,rate)
        measure(n)
        return n
    }
    fun measure(n: Int) {
        peak = 0f
        for (i in 0 until n) peak = maxOf(peak,abs(samples[i]))
    }

    fun write16(out: ByteBuffer, n: Int) {
        out.order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until n) {
            val sample = samples[i]
            out.putShort(if (sample.isFinite()) (sample.coerceIn(-1f,1f)*32768f).roundToInt()
                .coerceIn(-32768,32767).toShort() else 0)
        }
    }
}
