package com.anshuabhya.cammax.camera

import android.graphics.*
import androidx.camera.core.ImageProxy
import androidx.exifinterface.media.ExifInterface
import com.anshuabhya.cammax.imaging.*
import java.io.File
import java.util.ArrayDeque
import kotlin.math.*

internal data class Moment(val file:File,val stamp:Long,val field:Luma)

internal fun measure(file:File):Luma {
    val opts=BitmapFactory.Options().apply { inJustDecodeBounds=true }
    BitmapFactory.decodeFile(file.path,opts)
    opts.inJustDecodeBounds=false
    opts.inSampleSize=Integer.highestOneBit(maxOf(1,max(opts.outWidth,opts.outHeight)/160))
    val b=requireNotNull(BitmapFactory.decodeFile(file.path,opts))
    try {
        val w=min(128,b.width)
        val h=min(96,b.height)
        val pixels=IntArray(w*h)
        for(y in 0 until h) for(x in 0 until w) {
            val c=b.getPixel(x*b.width/w,y*b.height/h)
            pixels[y*w+x]=(Color.red(c)*77+Color.green(c)*150+Color.blue(c)*29) shr 8
        }
        return Luma(pixels,w,h)
    } finally { b.recycle() }
}

internal class YuvFrame(val w:Int,val h:Int) {
    val nv21=ByteArray(w*h*3/2)
    var stamp=0L
    fun read(image:ImageProxy) {
        stamp=image.imageInfo.timestamp
        image.planes.forEachIndexed { i,p ->
            val b=p.buffer
            val start=b.position()
            val rows=if(i==0) h else h/2
            val cols=if(i==0) w else w/2
            for(y in 0 until rows) {
                val src=start+y*p.rowStride
                if(i==0 && p.pixelStride==1) {
                    b.position(src)
                    b.get(nv21,y*w,w)
                } else {
                    var dst=if(i==0) y*w else w*h+y*w+(2-i)
                    for(x in 0 until cols) {
                        nv21[dst]=b.get(src+x*p.pixelStride)
                        dst+=if(i==0) 1 else 2
                    }
                }
            }
            b.position(start)
        }
    }
    fun jpeg(file:File,ratio:Double?,degrees:Int,mirror:Boolean,quality:Int) {
        val (cw,ch)=if(ratio==null) w to h else cropDimensions(w,h,ratio)
        val x=(w-cw)/2 and -2
        val y=(h-ch)/2 and -2
        file.outputStream().buffered().use {
            check(YuvImage(nv21,ImageFormat.NV21,w,h,null).compressToJpeg(Rect(x,y,x+cw,y+ch),quality,it))
        }
        ExifInterface(file).apply {
            resetOrientation()
            rotate(degrees)
            if(mirror) flipHorizontally()
            saveAttributes()
        }
    }
}

// Frames in the rolling queue never reach disk. Hand off ownership at shutter time.
// Establish a hard byte ceiling even if CameraX negotiates a larger YUV stream.
internal class RollingFrames(private val budget:Long) {
    private val queue=ArrayDeque<YuvFrame>()
    private var current=false
    private var done=false
    private var duration=0L
    private var cadence=Cadence()
    private var limit=0
    @Synchronized fun arm(seconds:Double) {
        if(!current) duration=(seconds*1e9).toLong()
    }
    @Synchronized fun start(rate:Int,pre:Boolean) {
        if(!pre) queue.clear()
        cadence=Cadence(rate)
        queue.forEach { cadence.admit(it.stamp) }
        current=true
        done=false
    }
    @Synchronized fun add(image:ImageProxy):Boolean {
        val t=image.imageInfo.timestamp
        if(done || (!current && duration==0L) || t<=0L || t<=(queue.peekLast()?.stamp ?: 0L)) return false
        if(image.width%2!=0 || image.height%2!=0 || image.format!=ImageFormat.YUV_420_888) return false
        limit=capacity(budget,image.width,image.height)
        if(limit<=0) { done=true;return false }
        if(current && (queue.size>=limit || !cadence.admit(t))) {
            if(queue.size>=limit) done=true
            return false
        }
        var f:YuvFrame?=null
        if(!current) {
            if(t-(queue.peekLast()?.stamp ?: 0L)<65_000_000L) return false
            while(queue.isNotEmpty() && (queue.size>=max(1,limit/2) || t-queue.first.stamp>duration)) f=queue.removeFirst()
        }
        val frame=if(f!=null && f.w==image.width && f.h==image.height) f else YuvFrame(image.width,image.height)
        frame.read(image)
        queue.addLast(frame)
        if(current && queue.size>=limit) done=true
        return true
    }
    @Synchronized fun full()=done
    @Synchronized fun stats()=queue.size to cadence.fps
    @Synchronized fun take():List<YuvFrame> {
        val items=queue.toList()
        queue.clear()
        current=false
        done=false
        return items
    }
    @Synchronized fun clear() { queue.clear();current=false;done=false;duration=0 }
}
internal fun storeJpeg(image:ImageProxy,file:File,ratio:Double?,mirror:Boolean) {
    check(image.format==ImageFormat.JPEG) { "JPEG bursts unavailable on this lens" }
    file.outputStream().channel.use { out ->
        val buffer=image.planes.first().buffer
        while(buffer.hasRemaining()) out.write(buffer)
    }
    if(ratio!=null) {
        @Suppress("DEPRECATION")
        val decoder=requireNotNull(BitmapRegionDecoder.newInstance(file.path,false))
        val w=decoder.width
        val h=decoder.height
        val (cw,ch)=cropDimensions(w,h,ratio)
        if(w-cw>2 || h-ch>2) {
            val x=(w-cw)/2
            val y=(h-ch)/2
            val b=try { requireNotNull(decoder.decodeRegion(Rect(x,y,x+cw,y+ch),null)) }
                finally { decoder.recycle() }
            try { file.outputStream().buffered().use { check(b.compress(Bitmap.CompressFormat.JPEG,99,it)) } }
            finally { b.recycle() }
        } else decoder.recycle()
    }
    ExifInterface(file).apply {
        resetOrientation()
        rotate(image.imageInfo.rotationDegrees)
        if(mirror) flipHorizontally()
        saveAttributes()
    }
}
