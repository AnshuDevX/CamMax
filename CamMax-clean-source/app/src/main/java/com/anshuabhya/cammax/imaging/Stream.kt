package com.anshuabhya.cammax.imaging

import com.anshuabhya.cammax.recording.ClipGeometry
import com.anshuabhya.cammax.recording.sensorTexture
import android.graphics.SurfaceTexture
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import androidx.camera.core.*
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

class ViewEffect(stream:Stream): CameraEffect(CameraEffect.PREVIEW,stream.executor,stream,{stream.fail(it)})

// One producer queue. SurfaceTexture.updateTexImage acquires the latest frame and skips stale ones.
class Stream(private val look:()->Look, private val fps:Int, private val analysis:Analysis, private val failed:(String)->Unit): SurfaceProcessor {
    private val thread=HandlerThread("CamMax-EGL").apply { start() }
    private val handler=Handler(thread.looper)
    val executor=Executor { handler.post(it) }
    private val gl=Renderer(true)
    private var opened=false
    private var closed=false
    private var inputs=0
    private var output:SurfaceOutput?=null
    private var preview:EGLSurface?=null
    private var codec:EGLSurface?=null
    private var display:Surface?=null
    private lateinit var clip:ClipGeometry
    private var cropW=0
    private var cropH=0
    private var motion:Motion?=null
    @Volatile var lapse=1
    private var encodedAt=0L
    private var video:Input?=null
    private var source:Input?=null
    @Volatile var firstSwap=false
        private set
    private val original=FloatArray(16)
    private val adjusted=FloatArray(16)
    private val budget=Budget(fps)
    private var tracker:Tracker?=null
    @Volatile var rotation=0
    @Volatile var diagnostic=""

    fun fail(t:Throwable) { failed(t.message ?: "GPU unavailable. Choose Original.") }
    private fun ensure() {
        if(!opened) { gl.open(codec!=null || display!=null); opened=true }
    }
    private inner class Input(val width:Int,val height:Int) {
        val id=gl.texture()
        val texture=SurfaceTexture(id).apply { setDefaultBufferSize(width,height) }
        val surface=Surface(texture)
        var released=false
        init {
            inputs++
            texture.setOnFrameAvailableListener({
                if(!closed && !released) try { render(this) }
                catch(e:Exception) { texture.setOnFrameAvailableListener(null); fail(e) }
            },handler)
        }
        fun release() {
            if(released) return
            released=true
            if(source===this) source=null
            texture.setOnFrameAvailableListener(null)
            surface.release()
            texture.release()
            GLES20.glDeleteTextures(1,intArrayOf(id),0)
            inputs--
            disposeIfDone()
        }
    }
    private fun render(input:Input) {
        val start=System.nanoTime()
        val st=input.texture
        // CameraX may start its input seconds before the View surface exists.
        // Always acquire in the current pbuffer context. Ignoring the first
        // notification can strand a queue whose later buffers replace it.
        st.updateTexImage()
        val target=preview ?: return
        if(st.timestamp<=0L) return
        st.getTransformMatrix(original)
        val cameraX=output
        val matrix=if(cameraX!=null) {
            cameraX.updateTransformMatrix(adjusted,original)
            adjusted
        } else {
            sensorTexture(original,adjusted)
            com.anshuabhya.cammax.recording.centreTexture(adjusted,input.width,input.height,cropW,cropH)
            motion?.apply(adjusted,st.timestamp,cropW,cropH)
            adjusted
        }
        val w=cameraX?.size?.width ?: cropW
        val h=cameraX?.size?.height ?: cropH
        val settings=look()
        val r=rotation
        val light=analysis.thermal.value>=2 || analysis.prefs.value.profile=="Battery saver" ||
            (budget.light && analysis.prefs.value.profile!="Quality")
        if(cameraX!=null && analysis.requestSample && analysis.thermal.value<3) {
            analysis.requestSample=false
            gl.current()
            val tw=if(w>h) 152 else (152*w/h).coerceAtLeast(1)
            val th=if(h>w) 152 else (152*h/w).coerceAtLeast(1)
            gl.draw(input.id,matrix,tw,th,Look(Style.ORIGINAL),null)
            analysis.sample.value=readPreview(tw,th)
        }
        val face=if(analysis.enabled && (settings.style==Style.BEAUTY || analysis.hands || analysis.histogram || analysis.subject.value?.lost==false)) {
            var t=tracker
            if(t==null || t.w!=w || t.h!=h || t.rotation!=r) {
                t?.close()
                t=Tracker(w,h,r,analysis)
                tracker=t
            }
            t.sample(gl,input.id,matrix,light,settings)
        } else null
        codec?.let {
            if(lapse>1 && st.timestamp-encodedAt<(lapse-.5)*1e9/fps) return@let
            encodedAt=st.timestamp
            gl.current(it)
            gl.draw(input.id,matrix,w,h,settings,face,light,viewportW=clip.encodedWidth,
                viewportH=clip.encodedHeight,axes=clip.vertices)
            gl.swap(it,st.timestamp)
        }
        val submitted=System.nanoTime()
        gl.current(target)
        gl.draw(input.id,matrix,w,h,settings,face,light,viewportW=if(codec==null) w else displayW,viewportH=if(codec==null) h else displayH,
            guide=when(analysis.prefs.value.get("assist")) { "Zebra" -> 1; "Peaking" -> 2; "False colour" -> 3;else -> 0 })
        gl.swap(target)
        firstSwap=true
        budget.tick(System.nanoTime()-start)
        if(!analysis.prefs.value.debug) return
        if(epoch==0L) {epoch=start; first=st.timestamp}
        if(last>0L && st.timestamp>last) skipped+=maxOf(0,((st.timestamp-last)*fps/1e9+.5).toInt()-1)
        last=st.timestamp
        frames++
        if(start-epoch>=1_000_000_000L) {
            diagnostic="Preview %.1f fps · source %.1f fps · submit %.1f ms · encoder path %.1f ms · analysis %.1f ms · pending %d · estimated skips %d · thermal %d · GC %s · allocated %s B · CPU %d ms".format(
                (frames-1)*1e9/(start-epoch),(frames-1)*1e9/(last-first).coerceAtLeast(1),
                budget.millis,if(codec==null) 0.0 else (submitted-start)/1e6,tracker?.ms ?: 0f,
                if(tracker?.busy?.get()==true) 1 else 0,skipped,analysis.thermal.value,
                android.os.Debug.getRuntimeStat("art.gc.gc-count"),android.os.Debug.getRuntimeStat("art.gc.bytes-allocated"),
                android.os.Process.getElapsedCpuTime())
            analysis.stats.value=diagnostic
            frames=0;epoch=0L;skipped=0
        }
    }
    private var epoch=0L
    private var frames=0
    private var skipped=0
    private var first=0L
    private var last=0L
    private var displayW=0
    private var displayH=0
    override fun onInputSurface(request:SurfaceRequest) {
        if(closed) { request.willNotProvideSurface(); return }
        try {
            ensure()
            val input=Input(request.resolution.width,request.resolution.height)
            source=input
            request.provideSurface(input.surface,executor) { input.release() }
        } catch(e:Exception) { request.willNotProvideSurface(); fail(e) }
    }
    override fun onOutputSurface(out:SurfaceOutput) {
        if(closed) { out.close();return }
        try {
            ensure()
            detach()
            val surface=out.getSurface(executor) { if(output===out) detach() else out.close() }
            preview=gl.window(surface)
            output=out
            firstSwap=false
            source?.let { input ->
                if(!input.released && input.texture.timestamp>0L) render(input)
            }
        } catch(e:Exception) { if(output===out) detach() else out.close();fail(e) }
    }

    fun connect(texture:SurfaceTexture,sink:Surface,w:Int,h:Int,pw:Int,ph:Int,geometry:ClipGeometry,cw:Int,ch:Int,stabilize:Boolean,front:Boolean):Surface {
        val result=CompletableFuture<Surface>()
        handler.post {
            try {
                cropW=cw;cropH=ch
                if(stabilize) motion=Motion(analysis.ctx,handler,front)
                clip=geometry
                rotation=clip.upright
                displayW=pw;displayH=ph
                texture.setDefaultBufferSize(pw,ph)
                display=Surface(texture)
                ensure()
                preview=gl.window(requireNotNull(display))
                codec=gl.window(sink)
                val input=Input(w,h)
                video=input
                result.complete(input.surface)
            } catch(e:Exception) { result.completeExceptionally(e) }
        }
        return result.get(6,TimeUnit.SECONDS)
    }
    private fun detach() {
        preview?.let { gl.release(it) }
        preview=null
        output?.close()
        output=null
    }
    private fun disposeIfDone() {
        if(closed && inputs==0) {
            gl.close()
            thread.quitSafely()
        }
    }
    fun shutdown(wait:Boolean=false) {
        handler.post {
            if(!closed) {
                motion?.close()
                tracker?.close()
                detach()
                codec?.let { gl.release(it) }
                display?.release()
                video?.release()
                closed=true
                disposeIfDone()
            }
        }
        if(wait) thread.join(1200)
    }
}
