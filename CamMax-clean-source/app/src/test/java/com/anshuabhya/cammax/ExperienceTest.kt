package com.anshuabhya.cammax

import com.anshuabhya.cammax.recording.*
import com.anshuabhya.cammax.imaging.*
import com.anshuabhya.cammax.audio.VoiceSettings
import org.junit.Assert.*
import org.junit.Test

class ExperienceTest {
    @Test fun bothCamerasFollowDeviceRatherThanRotationLock() {
        val expectedRear=listOf(90,180,270,0)
        val expectedFront=listOf(270,180,90,0)
        for(i in 0..3) {
            val degrees=surfaceQuarter(i*90,0)*90
            assertEquals(expectedRear[i],rotationHint(90,degrees,false))
            assertEquals(expectedFront[i],rotationHint(270,degrees,true))
        }
    }

    @Test fun automaticPrefersFullHdAndCoolerFallback() {
        assertTrue(autoRank(1080,30,false,false)<autoRank(720,30,false,false))
        assertTrue(autoRank(1080,30,true,false)<autoRank(1080,60,false,false))
        assertTrue(autoRank(720,30,false,true)<autoRank(1080,30,false,true))
        assertEquals("Light",Settings().theme)
        assertTrue(VoiceSettings().enabled)
        assertTrue(Settings().audio)
        assertFalse(Settings(mapOf("audio" to "false")).audio)
    }

    @Test fun zoomHasGeometricMidpointAndBoundedTravel() {
        for(target in listOf(2f,3f,10f)) {
            assertEquals(kotlin.math.sqrt(target),zoomAt(1f,target,.5f),.001f)
            assertEquals(1f,zoomAt(target,1f,1f),.001f)
            assertTrue(durationForZoom(1f,target,100) in 250..700)
            var previous=1f
            for(i in 0..100) {
                val z=zoomAt(1f,target,i/100f)
                assertTrue(z>=previous)
                previous=z
            }
        }
    }

    @Test fun gesturesRequireContinuousHoldAndRelease() {
        val gate=Hold()
        assertNull(gate.check("Up",100,700))
        assertNull(gate.check("Up",1100,700))
        assertEquals("Up",gate.check("Up",1800,700))
        assertNull(gate.check("Up",5000,700))
        gate.check("",5500,700)
        gate.check("",6000,700)
        assertNull(gate.check("Down",6500,1600))
        assertNull(gate.check("Down",7300,1600))
        assertEquals("Down",gate.check("Down",8100,1600))
    }

    @Test fun asymmetricTopLeftRightSurviveEncoderAndPlayer() {
        // 3 x 3 view, row-major from top left. T at top, L and R differ, asymmetric bottom.
        val expected="aTbL+Rc_d"
        val fixtures=mapOf(0 to expected,90 to "bRdT+_aLc",180 to "d_cR+LbTa",270 to "cLa_+TdRb")
        for(front in listOf(false,true)) for(i in 0..3) {
            val angle=(if(front) listOf(270,180,90,0) else listOf(90,180,270,0))[i]
            for(gpu in listOf(false,true)) for(swap in listOf(false,true)) for(mirror in listOf(false,true)) {
                val g=ClipGeometry(1920,1080,if(front) 270 else 90,surfaceQuarter(i*90,0)*90,front,gpu,swap,mirror)
                val m=g.vertices
                val pixels=CharArray(9)
                fixtures.getValue(angle).forEachIndexed { at,c ->
                    val x=at%3-1
                    val y=1-at/3
                    var dx=(m[0]*x+m[2]*y).toInt()
                    var dy=(m[1]*x+m[3]*y).toInt()
                    repeat(g.metadata/90) { val old=dx; dx=dy; dy=-old }
                    pixels[(1-dy)*3+1+dx]=c
                }
                assertEquals(if(front && mirror && gpu) "bTaR+Ld_c" else expected,pixels.concatToString())
                assertEquals(i%2==0,(g.encodedHeight>g.encodedWidth) xor (g.metadata%180!=0))
            }
        }
    }

    @Test fun textureCropSurvivesCameraRotationAndReflection() {
        for(transpose in listOf(true,false)) for(x in listOf(.8f,-.8f)) for(y in listOf(.6f,-.6f)) {
            val a=FloatArray(16)
            a[if(transpose) 4 else 0]=x
            a[if(transpose) 1 else 5]=y
            a[12]=if(x<0f) .9f else .1f
            a[13]=if(y<0f) .8f else .2f
            val out=FloatArray(16)
            sensorTexture(a,out)
            assertArrayEquals(floatArrayOf(.8f,0f,0f,0f,0f,-.6f,0f,0f,0f,0f,1f,0f,.1f,.8f,0f,1f),out,.00001f)
        }
    }
}
