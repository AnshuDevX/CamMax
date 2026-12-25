package com.anshuabhya.cammax

import com.anshuabhya.cammax.audio.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

class VoiceTest {
    @Test fun bypassIsExactAndDoesNotChangeTimebase() {
        val input=PcmBlock(441,Pcm.FLOAT)
        input.samples[65]=.382f
        for (conflict in listOf(false,true)) {
            var calls=0
            VoicePipeline(44100,VoiceSettings(enabled=conflict),conflict) { block,n,rate,pts ->
                assertSame(input,block)
                assertEquals(.382f,block.samples[65],0f)
                assertEquals(44100,rate)
                assertEquals(71,n)
                assertEquals(12345L,pts)
                calls++
            }.use { it.push(input,71,12345); it.flush() }
            assertEquals(1,calls)
        }
    }

    private fun render(rate: Int,input: FloatArray,chunk: Int): FloatArray {
        val result=FloatArray((input.size*48000L/rate).toInt()+2)
        var sent=0
        val f=FrameBuffer(rate) { samples,n,pts ->
            assertEquals(480,samples.size)
            assertTrue(abs(pts-sent*1_000_000L/48000)<=1)
            samples.copyInto(result,sent,0,n)
            sent+=n
        }
        var index=0
        while (index<input.size) {
            val end=min(index+chunk,input.size)
            f.push(input.copyOfRange(index,end),end-index,index*1_000_000L/rate)
            index=end
        }
        f.finish()
        f.finish()
        assertEquals((input.size*48000.0/rate).roundToInt(),sent)
        return result.copyOf(sent)
    }

    @Test fun irregularInputAndPartialTail() {
        for (hz in listOf(48000,44100,32000,16000)) {
            val tone=FloatArray(hz+37) { (.5*sin(it*2*PI*440/hz)).toFloat() }
            val out=render(hz,tone,137)
            assertArrayEquals(out,render(hz,tone,hz/100),0f)
            for (i in 100 until out.size-100) assertEquals(.5*sin(i*2*PI*440/48000),out[i].toDouble(),.002)
        }
    }

    @Test fun silenceAndOneSample() {
        for (rate in listOf(16000,32000,44100,48000)) {
            assertTrue(render(rate,FloatArray(987),19).all { it==0f })
            assertEquals(.25f,render(rate,floatArrayOf(.25f),1).first(),.00001f)
        }
    }

    @Test fun sustainedThirtyMinutesNoDrift() {
        var samples=0L
        val f=FrameBuffer(48000) { _,n,pts ->
            assertEquals(samples*1_000_000L/48000,pts)
            samples+=n
        }
        val block=FloatArray(480)
        repeat(180000) { f.push(block,480,it*10000L) }
        f.finish()
        assertEquals(86400000L,samples)
    }

    @Test fun speechFixtureWhenSupplied() {
        val path=System.getenv("CAMMAX_SPEECH_WAV")
        org.junit.Assume.assumeTrue(!path.isNullOrBlank())
        val wav=ByteBuffer.wrap(File(requireNotNull(path)).readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(16000,wav.getInt(24))
        assertEquals(1,wav.getShort(22).toInt())
        assertEquals(16,wav.getShort(34).toInt())
        wav.position(12)
        while (wav.int!=0x61746164) {
            val size=wav.int
            wav.position(wav.position()+size+(size and 1))
        }
        val input=FloatArray(wav.int/2) { wav.short/32768f }
        val output=render(16000,input,87)
        val power=input.sumOf { (it*it).toDouble() }
        assertTrue(power>0)
        assertTrue(output.all { it.isFinite() && abs(it)<=1f })
        assertTrue(output.sumOf { (it*it).toDouble() }/(3*power) in .90..1.10)
        for (i in input.indices) assertEquals(input[i],output[3*i],.00001f)
        System.getenv("CAMMAX_SPEECH_RAW")?.let {
            val data=ByteBuffer.allocate(output.size*4).order(ByteOrder.LITTLE_ENDIAN)
            for (v in output) data.putFloat(v)
            File(it).writeBytes(data.array())
        }
    }
}
