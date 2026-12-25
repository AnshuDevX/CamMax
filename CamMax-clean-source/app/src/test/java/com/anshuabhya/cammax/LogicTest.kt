package com.anshuabhya.cammax

import org.junit.Assert.*
import org.junit.Test
import com.anshuabhya.cammax.imaging.*
import com.anshuabhya.cammax.audio.sampleTime
import com.anshuabhya.cammax.recording.*
import com.anshuabhya.cammax.audio.*
import java.nio.ByteBuffer
import java.nio.ByteOrder

class LogicTest {
    @Test fun uprightFaceMapsToSensorPixels() {
        val w=640f
        val h=480f
        for((angle,point) in listOf(0 to (120f to 70f),90 to (410f to 120f),
            180 to (520f to 410f),270 to (70f to 520f))) {
            val f=sourceFace(point.first,point.second,35f,angle,w,h)
            assertEquals(120f,f.x,.01f)
            assertEquals(70f,f.y,.01f)
            assertEquals(35f,f.span,.01f)
        }
    }
    @Test fun trackingRejectsJumpsAndDampsJitter() {
        val f=Portrait(100f,110f,24f,0f)
        val near=f.copy(x=105f)
        assertTrue(f.blend(near).x in 101f..104f)
        val other=f.copy(x=200f)
        assertEquals(other,f.blend(other))
    }
    @Test fun loadAdaptationHasHysteresis() {
        val budget=Budget(60)
        repeat(6) { budget.tick(17_000_000L) }
        assertTrue(budget.light)
        budget.tick(3_000_000)
        assertTrue(budget.light)
        repeat(30) { budget.tick(3_000_000) }
        assertFalse(budget.light)
    }
    @Test fun audioClockFiltersJitterButPreservesInterruptions() {
        assertEquals(50000L,sampleTime(-1,50000))
        assertEquals(60000L,sampleTime(60000,60530))
        assertEquals(70000L,sampleTime(70000,69100))
        assertEquals(230000L,sampleTime(80000,230000))
    }

    @Test fun videoRequiresPreparationAndFinalization() {
        val path = listOf(Stage.PHOTO,Stage.CHECKING,Stage.READY,Stage.STARTING,Stage.RECORDING,
            Stage.PAUSED,Stage.RECORDING,Stage.SAVING,Stage.PHOTO)
        assertTrue(path.zipWithNext().all { (a,b) -> a.allows(b) })
        assertFalse(Stage.CHECKING.allows(Stage.RECORDING))
        assertFalse(Stage.PAUSED.allows(Stage.PHOTO))
        assertFalse(Stage.SAVING.allows(Stage.STARTING))
        for (stage in Stage.entries - Stage.PHOTO - Stage.SAVING) assertTrue(stage.allows(Stage.SAVING))
    }

    @Test fun requestedDeviceMustMatch() {
        assertEquals(RouteDecision.ACCEPT,routeDecision(6,6,false,false))
        assertEquals(RouteDecision.WAIT,routeDecision(6,1,false,true))
        assertEquals(RouteDecision.STOP,routeDecision(6,1,true,false))
        assertEquals(RouteDecision.FALLBACK,routeDecision(6,null,true,true))
        assertEquals(RouteDecision.ACCEPT,routeDecision(null,8,true,false))
        assertEquals(RouteDecision.STOP,routeDecision(null,null,true,true))
    }

    @Test fun pauseRemovesOneSharedGapAndWaitsForSyncSample() {
        val t = Timeline(1000)
        assertNull(t.stamp(1100,false))
        assertNull(t.stamp(1200,true))
        assertEquals(0L,t.stamp(1500,true,true))
        assertEquals(100L,t.stamp(1600,false))
        assertEquals(500L,t.stamp(2000,true))
        t.pause(2500)
        assertNull(t.stamp(3100,false))
        t.resume()
        assertNull(t.stamp(5500,true))
        assertEquals(1000L,t.stamp(6000,true,true))
        assertNull(t.stamp(5800,false))
        assertEquals(1100L,t.stamp(6100,false))
        assertEquals(1101L,t.stamp(6100,false))
    }

    @Test fun realTimeAndSlowMotionHaveDifferentTimebases() {
        for (scale in listOf(1.0,4.0)) {
            val t = Timeline(0,scale)
            t.stamp(0,true,true)
            assertEquals((1_000_000*scale).toLong(),t.stamp(1_000_000,true))
        }
    }

    @Test fun cameraRotationAccountsForFacing() {
        assertEquals(0,rotationHint(90,90,false))
        assertEquals(0,rotationHint(270,90,true))
        assertEquals(180,rotationHint(270,270,true))
        assertEquals(270,rotationHint(90,180,false))
    }

    @Test fun streamDurationLimitsFixedRate() {
        assertTrue(rateFits(33_333_334,30))
        assertFalse(rateFits(33_333_334,60))
        assertFalse(rateFits(0,120))
        assertTrue(rateFits(8_333_333,120))
    }

    @Test fun signed24BitAndMono16Conversion() {
        val b = PcmBlock(3,Pcm.S24)
        b.input.put(byteArrayOf(0,0,-128, -1,-1,127, 0,0,0))
        val n=b.convert(9,AudioProcessor { _,_,_ -> },48000)
        assertEquals(3,n)
        assertEquals(1f,b.peak,0f)
        val out=ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN)
        b.write16(out,n)
        assertEquals(-32768,out.getShort(0).toInt())
        assertEquals(32767,out.getShort(2).toInt())
        assertEquals(0,out.getShort(4).toInt())
    }

    @Test fun floatSanitizingAndProcessing() {
        val b=PcmBlock(3,Pcm.FLOAT)
        b.input.putFloat(Float.NaN).putFloat(-2f).putFloat(.5f)
        b.convert(12,AudioProcessor { a,count,_ -> for (i in 0 until count) a[i]*=.5f },48000)
        assertArrayEquals(floatArrayOf(0f,-.5f,.25f),b.samples,0f)
    }

    @Test(expected=IllegalArgumentException::class) fun malformed24BitRejected() {
        PcmBlock(1,Pcm.S24).convert(2,AudioProcessor { _,_,_ -> },48000)
    }

    @Test fun sharedVideoCounterAfterRestartAndCollision() {
        val existing=listOf("CAMX_002.mp4","CAMX_004.jpg","CAMX_010.mp4","other.mp4")
        val next=nextNumber(2,existing.mapNotNull(::mediaNumber).maxOrNull()!!)
        assertEquals("CAMX_011.mp4",fileName(next,Format.VIDEO))
        assertEquals("CAMX_012.jpg",fileName(nextNumber(next,10),Format.PHOTO))
    }
    @Test fun cropFollowsUprightOutput() {
        assertEquals(3 to 4, cropSize(1080,2400,0,0,4 to 3))
        assertEquals(16 to 9, cropSize(1080,2400,0,3,16 to 9))
        assertEquals(2400 to 1080, cropSize(2400,1080,1,3,null))
        assertEquals(4 to 3, cropSize(1280,800,0,0,4 to 3))
        assertEquals(1 to 1, cropSize(1080,2400,0,2,1 to 1))
    }

    @Test fun inaccessibleOrOldNamesDoNotResetSequence() {
        assertEquals(52L,nextNumber(51,0))
        assertEquals(501L,nextNumber(8,500))
        assertNull(mediaNumber("CAMX_999999999999999999999.jpg"))
    }
    @Test fun ratesAreSizeSpecific() {
        val modes = listOf(Speed(3840,2160,30,30), Speed(1920,1080,120,120), Speed(1280,720,30,120))
        assertFalse(modes.supportsFixed(3840,2160,120))
        assertFalse(modes.supportsFixed(1280,720,120))
        assertTrue(modes.supportsFixed(1920,1080,120))
    }

    @Test fun rotationsIncludeReverseAndHysteresis() {
        assertEquals(listOf(0,3,2,1,0), listOf(0,90,180,270,359).map { surfaceQuarter(it, 0) })
        assertEquals(3, surfaceQuarter(46,3))
        assertEquals(1, surfaceQuarter(-1,1))
    }

    @Test fun namesShareCounter() {
        assertEquals("CAMX_001.jpg", fileName(nextNumber(0,0), Format.PHOTO))
        assertEquals("CAMX_002.mp4", fileName(nextNumber(1,0), Format.VIDEO))
        assertEquals("CAMX_1000.jpg", fileName(nextNumber(0,mediaNumber("camx_999.MP4")!!),Format.PHOTO))
        assertNull(mediaNumber("CAMX_003 (1).jpg"))
        assertNull(mediaNumber("other_002.jpg"))
    }

    @Test fun stopsRespectLens() {
        assertEquals(listOf(1f),zoomStops(1f,1f))
        assertEquals(listOf(0.6f,1f,2f,2.5f),zoomStops(0.6f,2.5f))
    }

    @Test(expected = ArithmeticException::class) fun sequenceNeverWraps() { nextNumber(Long.MAX_VALUE,0) }
}
