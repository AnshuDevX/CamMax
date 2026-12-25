@file:Suppress("DEPRECATION")
package com.anshuabhya.cammax.recording

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.hardware.camera2.*
import android.os.Handler
import android.os.HandlerThread
import android.util.Range
import android.view.Surface
import java.io.Closeable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

open class LensConnection(protected val context:Context,private val id:String,
    private val onError:(String)->Unit):Closeable {
    private val manager = context.getSystemService(CameraManager::class.java)
    val characteristics = manager.getCameraCharacteristics(id)
    private val thread = HandlerThread("CamMax-camera").apply { start() }
    protected val handler = Handler(thread.looper)
    protected val closed = AtomicBoolean()
    private val disconnected = CompletableFuture<Unit>()
    private var camera: CameraDevice? = null
    protected var session: CameraCaptureSession? = null
    protected var preview: Surface? = null
    @SuppressLint("MissingPermission")
    protected fun openDevice():CameraDevice {
        check(context.checkSelfPermission(Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED)
        // CameraX unbind returns before every HAL has finished closing its device.
        val available = CompletableFuture<Unit>()
        val availability = object : CameraManager.AvailabilityCallback() {
            override fun onCameraAvailable(cameraId: String) {
                if (cameraId==id) available.complete(Unit)
            }
        }
        manager.registerAvailabilityCallback(availability,handler)
        try { available.get(4,TimeUnit.SECONDS) }
        catch (_: java.util.concurrent.TimeoutException) { error("Lens is still in use. Retry video preview.") }
        finally { manager.unregisterAvailabilityCallback(availability) }
        val opened = CompletableFuture<CameraDevice>()
        manager.openCamera(id,object: CameraDevice.StateCallback() {
            override fun onOpened(device: CameraDevice) {
                if (closed.get() || !opened.complete(device)) device.close()
            }
            override fun onDisconnected(device: CameraDevice) = fail(device,"Camera disconnected")
            override fun onError(device: CameraDevice,error: Int) = fail(device,"Camera unavailable ($error)")
            private fun fail(device: CameraDevice,reason: String) {
                device.close()
                opened.completeExceptionally(IllegalStateException(reason))
                if (!closed.get()) this@LensConnection.onError(reason)
            }
            override fun onClosed(device: CameraDevice) { disconnected.complete(Unit) }
        },handler)
        val device = try { opened.get(6,TimeUnit.SECONDS) }
        catch (e:Exception) {
            opened.whenComplete { late,_ -> late?.close() }
            throw e
        }
        camera = device
        return device
    }

    protected fun configureSession(device:CameraDevice,targets:List<Surface>,highSpeed:Boolean=false):CameraCaptureSession {
        val configured = CompletableFuture<CameraCaptureSession>()
        val callbacks = object: CameraCaptureSession.StateCallback() {
            override fun onConfigured(s: CameraCaptureSession) {
                if (closed.get() || !configured.complete(s)) s.close()
            }
            override fun onConfigureFailed(s: CameraCaptureSession) {
                configured.completeExceptionally(IllegalStateException("Camera rejected this surface combination"))
                s.close()
            }
        }
        if (highSpeed) device.createConstrainedHighSpeedCaptureSession(targets,callbacks,handler)
        else device.createCaptureSession(targets,callbacks,handler)
        val s = configured.get(7,TimeUnit.SECONDS)
        session = s
        return s
    }

    override fun close() {
        if (!closed.compareAndSet(false,true)) return
        runCatching { session?.stopRepeating() }
        runCatching { session?.close() }
        runCatching { camera?.close() }
        if (camera!=null) runCatching { disconnected.get(1200,TimeUnit.MILLISECONDS) }
        preview?.release()
        thread.quitSafely()
    }
}

class CameraFeed(context: Context, private val config: Selection,
    onError: (String)->Unit) : LensConnection(context,config.id,onError) {
    private var builder:CaptureRequest.Builder?=null
    val maxZoom=if(config.mode.constrained) 1f else if(android.os.Build.VERSION.SDK_INT>=30)
        characteristics[CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE]?.upper ?: 1f
        else characteristics[CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM] ?: 1f
    @Volatile private var ratio=1f
    private val pending=AtomicBoolean()
    fun zoom(value:Float) {
        ratio=value.coerceIn(1f,maxZoom.coerceAtLeast(1f))
        if(maxZoom<=1 || closed.get() || !pending.compareAndSet(false,true)) return
        handler.post {
            pending.set(false)
            val b=builder ?: return@post
            val z=ratio
            if(closed.get()) return@post
            try {
                if(android.os.Build.VERSION.SDK_INT>=30) b.set(CaptureRequest.CONTROL_ZOOM_RATIO,z)
                else {
                    val a=characteristics[CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE] ?: return@post
                    val dx=(a.width()*(1-1/z)/2).toInt()
                    val dy=(a.height()*(1-1/z)/2).toInt()
                    b.set(CaptureRequest.SCALER_CROP_REGION,android.graphics.Rect(a.left+dx,a.top+dy,a.right-dx,a.bottom-dy))
                }
                session?.setRepeatingRequest(b.build(),null,handler)
            } catch(_:Exception) { /* A closing session rejects late controls. */ }
        }
    }

    fun start(texture:SurfaceTexture?,output:Surface) {
        val device=openDevice()
        val mode = config.mode
        val targets = if(texture!=null) {
            texture.setDefaultBufferSize(mode.preview.width,mode.preview.height)
            val display=Surface(texture)
            preview=display
            listOf(display,output)
        } else listOf(output)
        val s=configureSession(device,targets,mode.constrained)
        val request = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
            builder=this
            targets.forEach { addTarget(it) }
            val eis=characteristics[CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES]?.toList().orEmpty()
            val ois=characteristics[CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION]?.toList().orEmpty()
            if(!mode.constrained) {
                val flicker=when(config.flicker) { "50 Hz" -> 1; "60 Hz" -> 2; "Auto" -> 3; else -> -1 }
                if(flicker>=0 && characteristics[CameraCharacteristics.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES]?.contains(flicker)==true)
                    set(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE,flicker)
                val useEis=when(config.stabilization) {
                    "Off","Enhanced" -> false
                    "Standard" -> 1 in eis
                    else -> 1 in eis && mode.size.height<=1080 && mode.fps<=30
                }
                if(1 in eis) set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,if(useEis) 1 else 0)
                if(1 in ois) set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                    if(!useEis && config.stabilization!="Off" && config.stabilization!="Enhanced") 1 else 0)
            }
            set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,Range(mode.fps,mode.fps))
        }.build()
        if (mode.constrained) {
            check(s is CameraConstrainedHighSpeedCaptureSession)
            s.setRepeatingBurst(s.createHighSpeedRequestList(request),null,handler)
        } else s.setRepeatingRequest(request,null,handler)
    }

}
