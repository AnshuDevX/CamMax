package com.anshuabhya.cammax

import com.anshuabhya.cammax.imaging.*
import org.junit.Assert.*
import org.junit.Test

class CaptureTest {
    @Test fun captureRateIgnoresDuplicatesAndBackwardsFrames() {
        val c=Cadence()
        listOf(0L,1L,1L,100000001L,2L,200000001L).forEach { c.admit(it) }
        assertEquals(3,c.count)
        assertEquals(10.0,c.fps,0.0)
    }
    @Test fun cropsFitWithoutRotating() {
        assertEquals(1080 to 1080,cropDimensions(1920,1080,1.0))
        assertEquals(1080 to 1440,cropDimensions(1080,1920,4.0/3))
        assertEquals(1920 to 802,cropDimensions(1920,1080,2.39).let { it.first to it.second })
    }
    @Test fun sharpDetailBeatsClippingOrNoiseAndNearDuplicates() {
        fun field(f:(Int)->Int)=Luma(IntArray(1024,f),32,32)
        val detail=field { if(it%32<16) 65 else 172 }
        val white=field {255}
        val noise=field { if(it%2==0) 40 else 195 }
        val items=listOf(white,noise,detail,detail)
        assertSame(detail,bestMoments(items,1) { it }.single())
        assertEquals(3,bestMoments(items,3) { it }.distinct().size)
    }
    @Test fun registrationFindsTranslatedDetailAndRejectsMotion() {
        val a=IntArray(64*48) { val x=it%64; val y=it/64; (x*x+13*y+17*x*y)%180+36 }
        val b=IntArray(a.size) { a[(it+2*64-3+a.size)%a.size] }
        val m=align(Luma(a,64,48),Luma(b,64,48))
        assertEquals(3,m.dx)
        assertEquals(-2,m.dy)
        assertEquals(0f,confidence(60,24),.001f)
        assertEquals(1f,confidence(2,24),.001f)
        assertEquals(0xff808080.toInt(),blend(-0x1000000,-1,.5f))
    }
    @Test fun panoramaNeedsRealOverlap() {
        val random=kotlin.random.Random(7741)
        val texture=IntArray(96*48){random.nextInt(237)}
        fun tile(start:Int)=Luma(IntArray(64*48) { texture[it/64*96+it%64+start] },64,48)
        val result=requireNotNull(overlap(tile(0),tile(28)))
        assertEquals(28,result.dx)
        assertEquals(0,result.dy)
        // A periodic pattern has multiple exact offsets. It must not be stitched.
        for(i in texture.indices) texture[i]=(i*83+i*i*7)%237
        assertNull(overlap(tile(0),tile(28)))
        val flat=Luma(IntArray(64*48){140},64,48)
        assertNull(overlap(flat,flat))
    }
    @Test fun panRejectionAndStaleGyroData() {
        val f=RollFilter()
        f.sample(1_000_000_000L,.3f)
        f.sample(1_010_000_000L,.3f)
        assertTrue(f.correction(1_015_000_000L)>0)
        assertEquals(0f,f.correction(1_100_000_000L),0f)
        for(i in 2..40) f.sample(1_000_000_000L+i*10_000_000L,3f)
        assertTrue(kotlin.math.abs(f.roll)<.0001f)
    }

    @Test fun encoderCropRespectsCapabilities() {
        val crop=com.anshuabhya.cammax.recording.alignedCrop(1920,1080,4.0/3,16,8) { w,h -> w%16==0 && h%8==0 }
        assertEquals(1440 to 1080,crop)
        assertNull(com.anshuabhya.cammax.recording.alignedCrop(1920,1080,1.0,2,2){_,_->false})
    }
    @Test fun histogramHasIndependentChannelsAndPresetsStayUnique() {
        val bins=histogram(intArrayOf(0xffff0000.toInt(),0xff00ff00.toInt(),0xff0000ff.toInt()))
        assertEquals(1,bins[127])
        assertEquals(1,bins[191])
        assertEquals(1,bins[255])
        assertEquals(12,bins.sum())
        assertEquals(14,Grade.entries.map { listOf(it.saturation,it.contrast,it.warmth,it.lift,it.detail,it.split,it.green) }.distinct().size)
        assertEquals(Grade.NATURAL,Look().grade)
    }
    @Test fun reconstructionRequiresDistinctSamplingPhases() {
        assertEquals(.25,fractionalOffset(1.5625,.0625,.5625),.0001)
        assertEquals(0.0,fractionalOffset(1.0,1.0,1.0),0.0)
        assertEquals(1f,phaseWeight(-.5,.5,1,1),0f)
        assertEquals(0f,phaseWeight(0.0,0.0,1,1),0f)
    }
    @Test fun boundedYuvAllocation() {
        assertEquals(0,capacity(32,1280,720))
        assertEquals(150,capacity(Long.MAX_VALUE,1280,720))
        assertEquals(3,capacity(1920L*1080*3*3/2,1920,1080))
    }
    @Test fun patchTracksMotionAndFlagsLoss() {
        val patch=PatchTracker()
        fun image(dx:Int)=IntArray(80*60) { val x=it%80-dx; val y=it/80
            if(x in 35..45 && y in 25..35) if((x+y)%2==0) -1 else 0xff606060.toInt() else 0 }
        val a=patch.update(image(0),80,60,Subject(.5f,.5f))
        val b=patch.update(image(5),80,60,a)
        assertEquals(45f/80,b.x,.01f)
        assertTrue(patch.update(IntArray(80*60),80,60,b).lost)
    }
    @Test fun rawSharesTheAlbumSequence() {
        assertEquals("CAMX_004.dng",fileName(nextNumber(1,3),Format.RAW))
        assertEquals(5L,nextNumber(0,requireNotNull(mediaNumber("CAMX_004.DNG"))))
    }
    @Test fun obsoleteModesReturnToOrdinaryPhotoWithoutErasingOtherChoices() {
        val settings=Settings(mapOf("capture" to "Document", "scanAuto" to "true", "theme" to "Dark")
            .filterNot { retiredSetting(it.key,it.value) })
        assertEquals("Photo",settings.capture)
        assertFalse(settings.flag("scanAuto"))
        assertEquals("Dark",settings.theme)
        assertFalse(retiredSetting("capture","Macro"))
    }
}
