package com.anshuabhya.cammax.imaging

import android.graphics.*
import android.media.FaceDetector
import android.opengl.GLES20.*
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

// The OS detector consumes a small, upright RGB565 image. No model or user images leave the device.
internal class Faces(val width:Int,val height:Int,val rotation:Int):java.io.Closeable {
    private val scale=320f/maxOf(width,height)
    val w=((width*scale/2).roundToInt()*2).coerceAtLeast(2)
    val h=((height*scale/2).roundToInt()*2).coerceAtLeast(2)
    private val swap=rotation%180!=0
    val bitmap=Bitmap.createBitmap(if(swap) h else w,if(swap) w else h,Bitmap.Config.RGB_565)
    private val canvas=Canvas(bitmap)
    private val paint=Paint(Paint.FILTER_BITMAP_FLAG)
    private val detector=FaceDetector(bitmap.width,bitmap.height,3)
    private val found=arrayOfNulls<FaceDetector.Face>(3)
    private val point=PointF()

    private var mesh:Mesh?=null
    override fun close() { mesh?.close();bitmap.recycle() }
    fun prepare(input:Bitmap,inverted:Boolean) {
        canvas.save()
        canvas.translate(bitmap.width/2f,bitmap.height/2f)
        canvas.rotate(rotation.toFloat())
        canvas.scale(w.toFloat()/input.width,(if(inverted) -h else h).toFloat()/input.height)
        canvas.drawBitmap(input,-input.width/2f,-input.height/2f,paint)
        canvas.restore()
    }
    fun find(input:Bitmap,inverted:Boolean,ctx:android.content.Context,teeth:Boolean):Portrait? {
        prepare(input,inverted)
        val count=detector.findFaces(bitmap,found)
        val candidates=(0 until count).mapNotNull { found[it] }
            .filter { it.confidence()>=.48f && it.eyesDistance()>=7f }.sortedByDescending { it.eyesDistance() }
        val regions=candidates.mapIndexed { index,face ->
            face.getMidPoint(point)
            val mouth=if(teeth && index==0) {
                val model=mesh ?: Mesh(ctx).also { mesh=it }
                model.mouth(bitmap,point.x,point.y,face.eyesDistance())
            } else null
            sourceFace(point.x/scale,point.y/scale,face.eyesDistance()/scale,rotation,width.toFloat(),height.toFloat()).copy(mouth=mouth)
        }
        return regions.firstOrNull()?.copy(others=regions.drop(1))
    }
}

internal class Tracker(val w:Int,val h:Int,val rotation:Int,private val analysis:Analysis) {
    private val worker=Executors.newSingleThreadExecutor()
    val busy=AtomicBoolean()
    @Volatile var ms=0f
    private var hands:Hands?=null
    private val gate=Hold()
    private var reported=false
    @Volatile private var closed=false
    private val detector=Faces(w,h,rotation)
    private val pixels=ByteBuffer.allocateDirect(detector.w*detector.h*4)
    private val thumb=Bitmap.createBitmap(detector.w,detector.h,Bitmap.Config.ARGB_8888)
    private val patch=PatchTracker()
    private val rgb=IntArray(detector.w*detector.h)
    private val raw=Look(Style.ORIGINAL)
    @Volatile private var face:Portrait?=null
    @Volatile private var seen=0L
    private var next=0L

    fun sample(gl:Renderer,tex:Int,m:FloatArray,light:Boolean,look:Look):Portrait? {
        val now=System.nanoTime()
        if(now>=next && busy.compareAndSet(false,true)) {
            next=now+if(light || ms>80f) 350_000_000L else 200_000_000L
            gl.current()
            gl.draw(tex,m,detector.w,detector.h,raw,null)
            pixels.clear()
            glReadPixels(0,0,detector.w,detector.h,GL_RGBA,GL_UNSIGNED_BYTE,pixels)
            worker.execute {
                try {
                    pixels.rewind()
                    thumb.copyPixelsFromBuffer(pixels)
                    val begin=System.nanoTime()
                    val subject=analysis.subject.value
                    if(analysis.histogram || subject!=null) {
                        thumb.getPixels(rgb,0,thumb.width,0,0,thumb.width,thumb.height)
                        if(analysis.histogram) analysis.bins.value=histogram(rgb)
                        if(subject!=null && !subject.lost && !closed) {
                            val next=patch.update(rgb,thumb.width,thumb.height,subject.copy(y=1f-subject.y))
                            analysis.subject.compareAndSet(subject,next.copy(y=1f-next.y))
                        }
                    }
                    val p=analysis.prefs.value
                    val detected=if(look.style==Style.BEAUTY) detector.find(thumb,true,analysis.ctx,look.teeth>0)
                        else { detector.prepare(thumb,true);null }
                    if(analysis.hands && !closed) {
                        val model=hands ?: Hands(analysis.ctx).also {hands=it}
                        val pose=model.recognize(detector.bitmap,p.number("confidence",80)/100f)
                        val wait=p.number("hold",750).toLong()
                        gate.check(pose,now/1_000_000L,if(pose=="Down") maxOf(1600L,wait) else wait)?.let {
                            if(!closed && analysis.hands && p.flag("pose$it",true)) analysis.gestures.tryEmit(it)
                        }
                    }
                    ms=(System.nanoTime()-begin)/1e6f
                    detected?.let {
                        face=if(now-seen<500_000_000L) face?.blend(it) ?: it else it
                        seen=now
                    }
                } catch(e:Exception) {
                    if(!reported) analysis.notices.tryEmit("Image analysis unavailable")
                    reported=true
                } catch(e:LinkageError) {
                    if(!reported) analysis.notices.tryEmit("Offline model unavailable for this device")
                    reported=true
                } finally { busy.set(false) }
            }
        }
        return if(now-seen<480_000_000L) face else null
    }
    fun close() { closed=true;worker.execute { hands?.close();detector.close();thumb.recycle() };worker.shutdown() }
}
