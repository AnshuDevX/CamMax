package com.anshuabhya.cammax.camera

import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.*
import android.hardware.camera2.CameraCharacteristics as Key
import android.media.Image
import android.media.ImageReader
import android.util.Size
import com.anshuabhya.cammax.Format
import com.anshuabhya.cammax.recording.*
import com.anshuabhya.cammax.storage.Album
import kotlinx.coroutines.*
import kotlinx.coroutines.future.await
import java.util.concurrent.CompletableFuture

// CameraX 1.4 does not expose DNG. Use the same exclusive Camera2 connection
// as video. No additional camera is opened until CameraX releases this lens.
internal class RawPhoto(context:Context,id:String,failed:(String)->Unit):LensConnection(context,id,failed) {
    suspend fun capture(album:Album,physical:Int,manual:Manual,pair:Boolean):String {
        val device=openDevice()
        currentCoroutineContext().ensureActive()
        val map=requireNotNull(characteristics[Key.SCALER_STREAM_CONFIGURATION_MAP])
        fun choose(format:Int)=requireNotNull(map.getOutputSizes(format).maxByOrNull { it.width.toLong()*it.height })
        val metering=map.getOutputSizes(ImageFormat.YUV_420_888).minBy { it.width.toLong()*it.height }
        val readers=mutableListOf<ImageReader>()
        fun reader(size:Size,type:Int)=ImageReader.newInstance(size.width,size.height,type,2).also {readers+=it}
        fun receive(r:ImageReader):CompletableFuture<Image> {
            val f=CompletableFuture<Image>()
            r.setOnImageAvailableListener({ source ->
                runCatching {
                    val image=source.acquireNextImage()
                    if(image!=null && !f.complete(image)) image.close()
                }.onFailure { f.completeExceptionally(it) }
            },handler)
            return f
        }
        try {
            val raw=reader(choose(ImageFormat.RAW_SENSOR),ImageFormat.RAW_SENSOR)
            val jpg=if(pair) reader(choose(ImageFormat.JPEG),ImageFormat.JPEG) else null
            val meter=reader(metering,ImageFormat.YUV_420_888)
            meter.setOnImageAvailableListener({runCatching { it.acquireLatestImage()?.close() }},handler)
            val session=configureSession(device,readers.map { it.surface })
            val front=characteristics[Key.LENS_FACING]==Key.LENS_FACING_FRONT
            val rotation=rotationHint(requireNotNull(characteristics[Key.SENSOR_ORIENTATION]),physical,front)
            fun request(still:Boolean):CaptureRequest {
                val type=if(still) CameraDevice.TEMPLATE_STILL_CAPTURE else CameraDevice.TEMPLATE_PREVIEW
                return device.createCaptureRequest(type).apply {
                    if(still) {
                        addTarget(raw.surface)
                        if(jpg!=null) {
                            addTarget(jpg.surface)
                            set(CaptureRequest.JPEG_ORIENTATION,rotation)
                        }
                    } else addTarget(meter.surface)
                    if(manual.iso!=null && manual.nanos!=null) {
                        set(CaptureRequest.CONTROL_AE_MODE,CaptureRequest.CONTROL_AE_MODE_OFF)
                        set(CaptureRequest.SENSOR_SENSITIVITY,manual.iso)
                        set(CaptureRequest.SENSOR_EXPOSURE_TIME,manual.nanos)
                    }
                    manual.wb?.let { set(CaptureRequest.CONTROL_AWB_MODE,it) }
                    if(manual.focus!=null) {
                        set(CaptureRequest.CONTROL_AF_MODE,CaptureRequest.CONTROL_AF_MODE_OFF)
                        set(CaptureRequest.LENS_FOCUS_DISTANCE,manual.focus)
                    } else if(characteristics[Key.CONTROL_AF_AVAILABLE_MODES]?.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)==true)
                        set(CaptureRequest.CONTROL_AF_MODE,CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                }.build()
            }
            val settled=CompletableFuture<Unit>()
            session.setRepeatingRequest(request(false),object:CameraCaptureSession.CaptureCallback() {
                var count=0
                override fun onCaptureCompleted(s:CameraCaptureSession,r:CaptureRequest,result:TotalCaptureResult) {
                    val ae=result[CaptureResult.CONTROL_AE_STATE]
                    val af=result[CaptureResult.CONTROL_AF_STATE]
                    if(++count>=5 && ((ae!=CaptureResult.CONTROL_AE_STATE_SEARCHING && af!=CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN) || count>=26))
                        settled.complete(Unit)
                }
            },handler)
            withTimeout(6000) { settled.await() }
            val dng=receive(raw)
            val jpeg=jpg?.let { receive(it) }
            val metadata=CompletableFuture<TotalCaptureResult>()
            session.capture(request(true),object:CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(s:CameraCaptureSession,r:CaptureRequest,result:TotalCaptureResult) { metadata.complete(result) }
                override fun onCaptureFailed(s:CameraCaptureSession,r:CaptureRequest,f:CaptureFailure) {
                    metadata.completeExceptionally(IllegalStateException("RAW request rejected"))
                }
            },handler)
            val result=withTimeout(30000) { metadata.await() }
            session.stopRepeating()
            val stamp=requireNotNull(result[CaptureResult.SENSOR_TIMESTAMP])
            val rawImage=withTimeout(5000) { dng.await() }
            val companion=withTimeout(5000) { jpeg?.await() }
            check(rawImage.timestamp==stamp && (companion==null || companion.timestamp==stamp)) { "Mismatched RAW frame" }
            currentCoroutineContext().ensureActive()
            return withContext(NonCancellable) {
                val target=album.reserve(Format.RAW)
                var written=false
                try {
                    DngCreator(characteristics,result).use { creator ->
                        creator.setOrientation(intArrayOf(1,6,3,8)[rotation/90])
                        creator.writeImage(target.stream,rawImage)
                    }
                    written=true
                } finally { album.finish(target,written) }
                if(companion!=null) runCatching {
                    val other=album.reserve(Format.PHOTO)
                    var ok=false
                    try {
                        val bytes=companion.planes[0].buffer
                        val channel=java.nio.channels.Channels.newChannel(other.stream)
                        while(bytes.hasRemaining()) channel.write(bytes)
                        ok=true
                    } finally { album.finish(other,ok) }
                }.getOrElse { return@withContext "DNG saved · JPEG failed" }
                if(companion!=null) "DNG and JPEG saved" else "Saved · ${target.name}"
            }
        } finally {
            close()
            readers.forEach { it.close() }
        }
    }
}
