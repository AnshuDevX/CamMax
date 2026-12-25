package com.anshuabhya.cammax.imaging

import android.graphics.Bitmap
import android.graphics.Matrix
import android.opengl.GLES20.*
import android.opengl.GLUtils
import java.nio.ByteBuffer
import kotlinx.coroutines.*

internal fun readPreview(w:Int,h:Int):Bitmap {
    val pixels=ByteBuffer.allocateDirect(w*h*4)
    glReadPixels(0,0,w,h,GL_RGBA,GL_UNSIGNED_BYTE,pixels)
    val b=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
    pixels.rewind()
    b.copyPixelsFromBuffer(pixels)
    return Bitmap.createBitmap(b,0,0,w,h,Matrix().apply { setScale(1f,-1f) },true).also { if(it!==b) b.recycle() }
}

// Render one small raw camera sample through the same shader as the saved image.
internal suspend fun swatches(frame:Bitmap):Map<Grade,Bitmap> = withContext(Dispatchers.Default) {
    Renderer(false).use { gl ->
        gl.open()
        val tex=gl.texture()
        GLUtils.texImage2D(GL_TEXTURE_2D,0,frame,0)
        Grade.entries.associateWith { grade ->
            ensureActive()
            gl.draw(tex,gl.identity,frame.width,frame.height,Look(grade=grade),null)
            readPreview(frame.width,frame.height)
        }
    }
}
