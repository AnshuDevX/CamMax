package com.anshuabhya.cammax.recording

import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics as Key
import android.hardware.camera2.CameraManager
import android.media.*
import android.os.Build
import android.util.Size
import kotlin.math.abs

data class VideoMode(val size: Size, val preview: Size, val fps: Int, val constrained: Boolean,
    val mime: String, val encoder: String, val low: Int, val high: Int) {
    val codec get() = if (mime == MediaFormat.MIMETYPE_VIDEO_HEVC) "HEVC" else "H.264"
    val label get() = "$size  ·  $fps fps  ·  $codec" + if (constrained) "  HS" else ""
    fun bitrate(quality: Float) = (size.width.toDouble()*size.height*fps*quality*
        (if (codec=="HEVC") .7 else 1.0)).toInt().coerceIn(low,high)
}
data class Selection(val id: String, val mode: VideoMode, val bitrate: Int, val slow: Boolean, val processed:Boolean=false, val sound:Boolean=!slow, val stabilization:String="Auto", val mirror:Boolean=false,
    val crop:Size=mode.size,val lapse:Int=1,val playback:Int=30,val flicker:String="Camera") {
    init {
        require(!slow || mode.fps > 30)
        require(lapse==1 || (!slow && !sound && processed))
        require(bitrate in mode.low..mode.high)
    }
}

fun candidates(context: Context,id: String): List<VideoMode> {
    val c = context.getSystemService(CameraManager::class.java).getCameraCharacteristics(id)
    val map = c[Key.SCALER_STREAM_CONFIGURATION_MAP] ?: return emptyList()
    val views = map.getOutputSizes(SurfaceTexture::class.java).orEmpty().toList()
    val rates = c[Key.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES].orEmpty()
        .filter { it.lower == it.upper && it.lower > 0 }.map { it.lower }
    val encoders = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter {
        it.isEncoder && if (Build.VERSION.SDK_INT>=29) it.isHardwareAccelerated
        else !it.name.startsWith("OMX.google.") && !it.name.startsWith("c2.android.")
    }
    val result = mutableListOf<VideoMode>()
    fun match(size: Size, view: Size, fps: Int, hs: Boolean) {
        for (mime in listOf(MediaFormat.MIMETYPE_VIDEO_AVC,MediaFormat.MIMETYPE_VIDEO_HEVC)) {
            for (codec in encoders) {
                if (mime !in codec.supportedTypes) continue
                val caps = runCatching { codec.getCapabilitiesForType(mime) }.getOrNull() ?: continue
                if (MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface !in caps.colorFormats) continue
                val v = caps.videoCapabilities ?: continue
                if (!v.areSizeAndRateSupported(size.width,size.height,fps.toDouble())) continue
                result.add(VideoMode(size,view,fps,hs,mime,codec.name,v.bitrateRange.lower,v.bitrateRange.upper))
                break
            }
        }
    }
    val sizes = map.getOutputSizes(MediaCodec::class.java).orEmpty()
    for (size in sizes) {
        val preview = views.filter {
            it.width <= 1920 && it.height <= 1080 && abs(it.width.toDouble()/it.height-size.width.toDouble()/size.height)<.015
        }.maxByOrNull { it.width } ?: views.find { it==size } ?: continue
        val duration = maxOf(map.getOutputMinFrameDuration(MediaCodec::class.java,size),
            map.getOutputMinFrameDuration(SurfaceTexture::class.java,preview))
        for (fps in rates) if (rateFits(duration,fps) || (duration==0L && fps<=30)) match(size,preview,fps,false)
    }
    if (c[Key.REQUEST_AVAILABLE_CAPABILITIES]?.contains(Key.REQUEST_AVAILABLE_CAPABILITIES_CONSTRAINED_HIGH_SPEED_VIDEO)==true) {
        for (size in map.highSpeedVideoSizes) {
            for (range in map.getHighSpeedVideoFpsRangesFor(size)) {
                if (range.lower == range.upper) match(size,size,range.upper,true)
            }
        }
    }
    return result.distinct().sortedWith(compareBy({abs(it.size.height-1080)},{abs(it.fps-30)},{it.codec}))
}
