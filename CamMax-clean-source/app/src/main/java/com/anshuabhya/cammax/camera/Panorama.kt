package com.anshuabhya.cammax.camera

import android.graphics.*
import androidx.exifinterface.media.ExifInterface
import com.anshuabhya.cammax.imaging.*
import kotlinx.coroutines.*
import java.io.File
import kotlin.math.*

/** Short, translation-only panorama. Reject ambiguous overlaps instead of guessing. */
internal suspend fun panorama(frames:List<Moment>,dest:File,vertical:Boolean,mirror:Boolean) {
    val parts=ArrayList<Bitmap>()
    val positions=ArrayList<Point>()
    val gains=ArrayList<Float>()
    var previous:Luma?=null
    try {
        for(moment in frames) {
            currentCoroutineContext().ensureActive()
            val f=moment.file
            val opt=BitmapFactory.Options().apply { inJustDecodeBounds=true }
            BitmapFactory.decodeFile(f.path,opt)
            opt.inJustDecodeBounds=false
            while(max(opt.outWidth,opt.outHeight)/opt.inSampleSize>1800) opt.inSampleSize*=2
            val src=requireNotNull(BitmapFactory.decodeFile(f.path,opt))
            val angle=ExifInterface(f).rotationDegrees-(if(vertical) 90 else 0)
            val bitmap=Bitmap.createBitmap(src,0,0,src.width,src.height,Matrix().apply { setRotate(angle.toFloat()) },true)
            if(src!==bitmap) src.recycle()
            val w=bitmap.width
            val h=bitmap.height
            val thumb=Bitmap.createScaledBitmap(bitmap,160,96,true)
            val data=IntArray(160*96)
            thumb.getPixels(data,0,160,0,0,160,96)
            if(thumb!==bitmap) thumb.recycle()
            val field=Luma(IntArray(data.size){ luma(data[it]) },160,96)
            val old=previous
            if(old!=null) {
                val shift=overlap(old,field)
                if(shift==null || w!=parts[0].width || h!=parts[0].height) { bitmap.recycle();continue }
                val last=positions.last()
                positions+=Point(last.x+shift.dx*w/160,last.y+shift.dy*h/96)
                gains+=(gains.last()*(old.mean+12)/(field.mean+12)).toFloat().coerceIn(.84f,1.16f)
            } else { positions+=Point(0,0);gains+=1f }
            parts+=bitmap
            previous=field
        }
        check(parts.size>=2) { "No reliable overlap. Move more slowly across a detailed scene." }
        val top=positions.maxOf { it.y }
        val h=parts[0].height+positions.minOf { it.y }-top
        val w=positions.last().x+parts[0].width
        check(h>0 && w.toLong()*h*4<Runtime.getRuntime().maxMemory()/4) { "Panorama exceeds memory budget" }
        val out=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
        try {
            val canvas=Canvas(out)
            val paint=Paint(Paint.FILTER_BITMAP_FLAG)
            for((i,b) in parts.withIndex()) {
                val gain=gains[i]
                paint.colorFilter=ColorMatrixColorFilter(ColorMatrix().apply { setScale(gain,gain,gain,1f) })
                val x=positions[i].x
                val y=positions[i].y-top
                val overlap=if(i==0) 0 else positions[i-1].x+b.width-x
                val centre=x+overlap/2
                val radius=min(60,overlap/2)
                for(k in -radius until radius) {
                    paint.alpha=255*(k+radius)/(2*radius)
                    canvas.save()
                    canvas.clipRect(centre+k,0,centre+k+1,h)
                    canvas.drawBitmap(b,x.toFloat(),y.toFloat(),paint)
                    canvas.restore()
                }
                paint.alpha=255
                canvas.save()
                canvas.clipRect(centre+radius,0,w,h)
                canvas.drawBitmap(b,x.toFloat(),y.toFloat(),paint)
                canvas.restore()
            }
            dest.outputStream().use { check(out.compress(Bitmap.CompressFormat.JPEG,98,it)) }
            ExifInterface(dest).apply {
                resetOrientation()
                if(vertical) rotate(90)
                if(mirror) flipHorizontally()
                saveAttributes()
            }
        } finally { out.recycle() }
    } finally { parts.forEach { it.recycle() } }
}
