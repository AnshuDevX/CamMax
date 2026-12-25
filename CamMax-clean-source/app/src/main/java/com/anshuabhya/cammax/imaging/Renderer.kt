package com.anshuabhya.cammax.imaging

import android.opengl.*
import android.opengl.EGL14.*
import android.opengl.GLES20.*
import android.view.Surface
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder

// One GL context per stream. The pbuffer also permits thumbnail sampling without touching a window.
internal class Renderer(private val external: Boolean): Closeable {
    private val display=eglGetDisplay(EGL_DEFAULT_DISPLAY)
    private lateinit var config:EGLConfig
    private var context=EGL_NO_CONTEXT
    private var scratch=EGL_NO_SURFACE
    private var program=0
    private val quad=ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(floatArrayOf(-1f,-1f,1f,-1f,-1f,1f,1f,1f)); position(0)
    }
    private val target=if(external) GLES11Ext.GL_TEXTURE_EXTERNAL_OES else GL_TEXTURE_2D
    private val names=arrayOf("transform","flip","region","stepUV","tone","detail","face","bypass","beauty","mouth","outputAxes","film","balance","extras","secondFace","thirdFace")
    private val unrotated=floatArrayOf(1f,0f,0f,1f)
    private val loc=IntArray(names.size)
    val identity=FloatArray(16).also { Matrix.setIdentityM(it,0) }
    private fun checkEgl(ok:Boolean) = check(ok) { "EGL error "+eglGetError().toString(16) }

    fun open(recordable:Boolean=false) {
        checkEgl(eglInitialize(display,null,0,null,0))
        val choices=arrayOfNulls<EGLConfig>(1)
        val attrs=intArrayOf(EGL_RENDERABLE_TYPE,EGL_OPENGL_ES2_BIT,EGL_SURFACE_TYPE,
            if(external) EGL_WINDOW_BIT or EGL_PBUFFER_BIT else EGL_PBUFFER_BIT,
            EGL_RED_SIZE,8,EGL_GREEN_SIZE,8,EGL_BLUE_SIZE,8,EGL_ALPHA_SIZE,8,
            if(recordable) 0x3142 else EGL_NONE,1,EGL_NONE)
        checkEgl(eglChooseConfig(display,attrs,0,choices,0,1,IntArray(1),0))
        config=checkNotNull(choices[0]) { "Compatible GPU surface unavailable" }
        context=eglCreateContext(display,config,EGL_NO_CONTEXT,intArrayOf(EGL_CONTEXT_CLIENT_VERSION,2,EGL_NONE),0)
        val side=if(external) 320 else 1024
        scratch=eglCreatePbufferSurface(display,config,intArrayOf(EGL_WIDTH,side,EGL_HEIGHT,side,EGL_NONE),0)
        current()
        program=glCreateProgram()
        fun attach(type:Int,code:String) {
            val shader=glCreateShader(type)
            glShaderSource(shader,code)
            glCompileShader(shader)
            val status=IntArray(1)
            glGetShaderiv(shader,GL_COMPILE_STATUS,status,0)
            check(status[0]!=0) { glGetShaderInfoLog(shader) }
            glAttachShader(program,shader)
            glDeleteShader(shader)
        }
        attach(GL_VERTEX_SHADER,VERTEX)
        attach(GL_FRAGMENT_SHADER,fragment(external))
        glBindAttribLocation(program,0,"position")
        glLinkProgram(program)
        val status=IntArray(1)
        glGetProgramiv(program,GL_LINK_STATUS,status,0)
        check(status[0]!=0) { glGetProgramInfoLog(program) }
        glUseProgram(program)
        names.forEachIndexed { i,n -> loc[i]=glGetUniformLocation(program,n) }
        glEnableVertexAttribArray(0)
        glVertexAttribPointer(0,2,GL_FLOAT,false,0,quad)
    }

    fun texture():Int {
        val id=IntArray(1)
        glGenTextures(1,id,0)
        glBindTexture(target,id[0])
        glTexParameteri(target,GL_TEXTURE_MIN_FILTER,GL_LINEAR)
        glTexParameteri(target,GL_TEXTURE_MAG_FILTER,GL_LINEAR)
        glTexParameteri(target,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE)
        glTexParameteri(target,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE)
        return id[0]
    }
    fun window(surface:Surface):EGLSurface =
        eglCreateWindowSurface(display,config,surface,intArrayOf(EGL_NONE),0).also { checkEgl(it!=EGL_NO_SURFACE) }
    fun current(out:EGLSurface=scratch) = checkEgl(eglMakeCurrent(display,out,out,context))
    fun swap(out:EGLSurface,pts:Long=0) {
        if(pts>0) checkEgl(EGLExt.eglPresentationTimeANDROID(display,out,pts))
        checkEgl(eglSwapBuffers(display,out))
    }
    fun release(out:EGLSurface) {
        current()
        eglDestroySurface(display,out)
    }

    fun draw(tex:Int,matrix:FloatArray,w:Int,h:Int,look:Look,f:Portrait?,light:Boolean=false,
             x:Int=0,y:Int=0,viewportW:Int=w,viewportH:Int=h,axes:FloatArray=unrotated,guide:Int=0) {
        glViewport(0,0,viewportW,viewportH)
        glBindTexture(target,tex)
        glUniformMatrix4fv(loc[0],1,false,matrix,0)
        glUniform1f(loc[1],if(external) 0f else 1f)
        glUniform4f(loc[2],x.toFloat(),y.toFloat(),w.toFloat(),h.toFloat())
        glUniform2f(loc[3],1f/w,1f/h)
        glUniform4f(loc[4],look.brightness,look.saturation,look.sharpness,look.warmth)
        glUniform4f(loc[5],look.noise,look.glow,look.smooth,if(light) 1f else 0f)
        if(f!=null && look.style==Style.BEAUTY) glUniform4f(loc[6],f.x,f.y,f.span,f.roll)
        else glUniform4f(loc[6],0f,0f,0f,0f)
        glUniform1f(loc[7],if(look.style==Style.ORIGINAL) 1f else 0f)
        glUniform4f(loc[8],look.faceLight,look.texture,look.eyes,look.teeth)
        val mouth=f?.mouth
        if(mouth!=null) glUniform4f(loc[9],mouth.x,mouth.y,mouth.rx,mouth.ry)
        else glUniform4f(loc[9],0f,0f,0f,0f)
        glUniformMatrix2fv(loc[10],1,false,axes,0)
        val grade=look.grade
        glUniform4f(loc[11],grade.saturation,grade.contrast,grade.warmth,grade.lift)
        glUniform4f(loc[12],grade.detail,grade.split,grade.green,look.amount)
        glUniform4f(loc[13],look.shine,guide.toFloat(),if(grade==Grade.NIGHT) look.amount else 0f,0f)
        for(i in 0..1) {
            val extra=f?.others?.getOrNull(i)
            if(extra!=null && look.style==Style.BEAUTY) glUniform4f(loc[14+i],extra.x,extra.y,extra.span,extra.roll)
            else glUniform4f(loc[14+i],0f,0f,0f,0f)
        }
        glDrawArrays(GL_TRIANGLE_STRIP,0,4)
        check(glGetError()==GL_NO_ERROR) { "GPU image processing failed" }
    }

    override fun close() {
        if(display==EGL_NO_DISPLAY) return
        eglMakeCurrent(display,EGL_NO_SURFACE,EGL_NO_SURFACE,EGL_NO_CONTEXT)
        if(scratch!=EGL_NO_SURFACE) eglDestroySurface(display,scratch)
        if(context!=EGL_NO_CONTEXT) eglDestroyContext(display,context)
        eglReleaseThread()
        eglTerminate(display)
    }
}
