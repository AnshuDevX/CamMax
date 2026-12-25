@file:Suppress("DEPRECATION")
package com.anshuabhya.cammax.imaging

import android.graphics.*
import androidx.exifinterface.media.ExifInterface
import android.opengl.GLES20.*
import android.opengl.GLUtils
import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer

// Bound GPU memory independently of JPEG dimensions. Four pixels of overlap cover every shader tap.
object Still {
    fun write(file:File,out:OutputStream,look:Look,ctx:android.content.Context,quality:Int):Boolean {
        val original=ExifInterface(file.absolutePath)
        val decoder=requireNotNull(BitmapRegionDecoder.newInstance(file.absolutePath,false))
        val w=decoder.width
        val h=decoder.height
        val bitmap=try {
            check(w.toLong()*h*4+32_000_000 < Runtime.getRuntime().maxMemory()) {
                "Photo exceeds processing memory. Choose Original for full resolution."
            }
            Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
        } catch(e:Throwable) { decoder.recycle();throw e }
        val face=try {
            val f=if(look.style==Style.BEAUTY) {
                val options=BitmapFactory.Options().apply {
                    inSampleSize=Integer.highestOneBit(maxOf(1,maxOf(w,h)/400))
                }
                val thumb=requireNotNull(BitmapFactory.decodeFile(file.absolutePath,options))
                val rotation=original.rotationDegrees
                try { Faces(w,h,rotation).use { it.find(thumb,false,ctx,look.teeth>0f) } } finally { thumb.recycle() }
            } else null
            Renderer(false).use { gl ->
                gl.open()
                val tex=gl.texture()
                val canvas=Canvas(bitmap)
                val buffer=ByteBuffer.allocateDirect(1024*1024*4)
                val tile=Bitmap.createBitmap(1024,1024,Bitmap.Config.ARGB_8888)
                val options=BitmapFactory.Options().apply { inPreferredConfig=Bitmap.Config.ARGB_8888 }
                for(y in 0 until h step 1016) for(x in 0 until w step 1016) {
                    val bounds=Rect(maxOf(x-4,0),maxOf(y-4,0),minOf(x+1020,w),minOf(y+1020,h))
                    val source=requireNotNull(decoder.decodeRegion(bounds,options))
                    GLUtils.texImage2D(GL_TEXTURE_2D,0,source,0)
                    source.recycle()
                    val tw=bounds.width()
                    val th=bounds.height()
                    gl.draw(tex,gl.identity,tw,th,look,f,false,bounds.left,bounds.top)
                    buffer.clear()
                    glReadPixels(0,0,tw,th,GL_RGBA,GL_UNSIGNED_BYTE,buffer)
                    check(glGetError()==GL_NO_ERROR) { "Photo readback failed" }
                    tile.reconfigure(tw,th,Bitmap.Config.ARGB_8888)
                    buffer.rewind()
                    tile.copyPixelsFromBuffer(buffer)
                    canvas.save()
                    canvas.clipRect(x,y,x+1016,y+1016)
                    canvas.translate(bounds.left.toFloat(),bounds.bottom.toFloat())
                    canvas.scale(1f,-1f)
                    canvas.drawBitmap(tile,0f,0f,null)
                    canvas.restore()
                }
                tile.recycle()
            }
            file.outputStream().buffered().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG,quality,it)) }
            f
        } finally { bitmap.recycle();decoder.recycle() }
        val exif=ExifInterface(file.absolutePath)
        for(tag in listOf("Orientation","DateTime","DateTimeOriginal","DateTimeDigitized","OffsetTimeOriginal",
            "Make","Model","ExposureTime","FNumber","PhotographicSensitivity","ISOSpeedRatings","Flash",
            "FocalLength","WhiteBalance","ExposureBiasValue","LensModel","SubSecTimeOriginal")) {
            original.getAttribute(tag)?.let { exif.setAttribute(tag,it) }
        }
        exif.saveAttributes()
        file.inputStream().use { it.copyTo(out) }
        return face!=null
    }
}
