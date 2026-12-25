package com.anshuabhya.cammax.camera

import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics as Key
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.MediaCodecList
import android.media.MediaRecorder
import android.os.Build
import android.util.Range
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import com.anshuabhya.cammax.Speed
import com.anshuabhya.cammax.supportsFixed

data class Lens(
    val id: String, val side: String, val selector: CameraSelector?, val details: String,
    val manualFocus: Float = 0f, val white: Map<Int,String> = emptyMap(),
    val iso: Range<Int>? = null, val time: Range<Long>? = null,
    val night: Boolean = false, val hdr:Boolean=false, val action:Boolean=false,val eis:Boolean=false,val ois:Boolean=false,
    val raw:Boolean=false,val yuv:Boolean=false,val sensor:Int=0,val aeLock:Boolean=false,val awbLock:Boolean=false,
    val realtime:Boolean=false,val continuous:Boolean=false,val bracket:Boolean=false,val flicker:List<Int> = emptyList()
) {
    val front get() = side == "Front"
    val label get() = "$side · $id"
}

data class Inventory(val lenses: List<Lens>, val codecs: String) {
    val selectable = lenses.filter { it.selector != null }
}

private val whiteModes = mapOf(1 to "Auto", 2 to "Tungsten", 3 to "Fluorescent",
    4 to "Warm fluorescent", 5 to "Daylight", 6 to "Cloudy", 7 to "Twilight", 8 to "Shade")

@androidx.annotation.OptIn(androidx.camera.camera2.interop.ExperimentalCamera2Interop::class)
fun inspect(context: Context, provider: ProcessCameraProvider, extensions: ExtensionsManager?): Inventory {
    val manager = context.getSystemService(CameraManager::class.java)
    val infos = provider.availableCameraInfos.associateBy { Camera2CameraInfo.from(it).cameraId }
    val ids = manager.cameraIdList.toList().union(infos.keys)
    val physical = if (Build.VERSION.SDK_INT >= 29) ids.flatMap {
        runCatching { manager.getCameraCharacteristics(it).physicalCameraIds }.getOrDefault(emptySet())
    } else emptyList()
    val lenses = (ids + physical).map { id ->
        try {
            val c = manager.getCameraCharacteristics(id)
            val selector = infos[id]?.cameraSelector
            val side = when(c[Key.LENS_FACING]) {
                Key.LENS_FACING_FRONT -> "Front"
                Key.LENS_FACING_BACK -> "Rear"
                else -> "External"
            }
            val map = c[Key.SCALER_STREAM_CONFIGURATION_MAP]
            val flags = c[Key.REQUEST_AVAILABLE_CAPABILITIES]?.toList().orEmpty()
            val keys = c.availableCaptureRequestKeys
            val focus = c[Key.LENS_INFO_MINIMUM_FOCUS_DISTANCE] ?: 0f
            val manualFocus = if (CaptureRequest.LENS_FOCUS_DISTANCE in keys &&
                c[Key.CONTROL_AF_AVAILABLE_MODES]?.contains(CaptureRequest.CONTROL_AF_MODE_OFF) == true) focus else 0f
            val wb = whiteModes.filterKeys { mode -> CaptureRequest.CONTROL_AWB_MODE in keys &&
                c[Key.CONTROL_AWB_AVAILABLE_MODES]?.contains(mode) == true }
            val manual = Key.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in flags &&
                CaptureRequest.SENSOR_EXPOSURE_TIME in keys && CaptureRequest.SENSOR_SENSITIVITY in keys &&
                c[Key.CONTROL_AE_AVAILABLE_MODES]?.contains(CaptureRequest.CONTROL_AE_MODE_OFF) == true
            val speed = map?.highSpeedVideoSizes.orEmpty().flatMap { size ->
                map!!.getHighSpeedVideoFpsRangesFor(size).map { Speed(size.width,size.height,it.lower,it.upper) }
            }
            fun extension(mode: Int) = selector?.let { runCatching { extensions?.isExtensionAvailable(it,mode) }.getOrNull() }
            val night = extension(ExtensionMode.NIGHT)
            val yuv=map?.getOutputSizes(ImageFormat.YUV_420_888).orEmpty()
            val realtime=c[Key.SENSOR_INFO_TIMESTAMP_SOURCE]==Key.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME
            val details = buildString {
                fun row(title: String, value: Any?) { appendLine("$title   ${value ?: "Unknown"}") }
                row("CameraX photo path", if (selector == null) "Unavailable" else "Selectable")
                row("Hardware", listOf("Limited","Full","Legacy","Level 3","External").getOrNull(c[Key.INFO_SUPPORTED_HARDWARE_LEVEL] ?: -1))
                row("Focal lengths (mm)", c[Key.LENS_INFO_AVAILABLE_FOCAL_LENGTHS]?.joinToString())
                row("Sensor rotation", c[Key.SENSOR_ORIENTATION])
                if (Build.VERSION.SDK_INT >= 28) {
                    row("Logical", Key.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA in flags)
                    row("Physical IDs", c.physicalCameraIds.joinToString().ifEmpty { "None listed" })
                }
                row("Flash / torch hardware", c[Key.FLASH_INFO_AVAILABLE])
                row("HDR / Night extensions", "${extension(ExtensionMode.HDR) ?: "?"} / ${night ?: "?"}")
                row("ISO", c[Key.SENSOR_INFO_SENSITIVITY_RANGE])
                row("Exposure (ns)", c[Key.SENSOR_INFO_EXPOSURE_TIME_RANGE])
                row("Manual sensor requests", manual)
                row("Focus range (diopters)", "0 … $focus")
                row("AF modes (Camera2 IDs)", c[Key.CONTROL_AF_AVAILABLE_MODES]?.joinToString())
                row("White balance", wb.values.joinToString().ifEmpty { "No presets" })
                row("Zoom", if (Build.VERSION.SDK_INT >= 30) c[Key.CONTROL_ZOOM_RATIO_RANGE] else "1 … ${c[Key.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM]}")
                row("EV indices / step", "${c[Key.CONTROL_AE_COMPENSATION_RANGE]} / ${c[Key.CONTROL_AE_COMPENSATION_STEP]}")
                row("Optical stabilization", c[Key.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION]?.contains(1))
                row("Electronic stabilization", c[Key.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES]?.any { it > 0 })
                row("Noise reduction", c[Key.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES]?.joinToString {
                    listOf("Off","Fast","High quality","Minimal","ZSL").getOrNull(it) ?: it.toString()
                })
                row("Burst capability",Key.REQUEST_AVAILABLE_CAPABILITIES_BURST_CAPTURE in flags)
                row("Sensor array",c[Key.SENSOR_INFO_ACTIVE_ARRAY_SIZE])
                row("Gyroscope clock compatible",realtime)
                row("AE / AWB lock","${c[Key.CONTROL_AE_LOCK_AVAILABLE]} / ${c[Key.CONTROL_AWB_LOCK_AVAILABLE]}")
                if(Build.VERSION.SDK_INT>=30) row("Concurrent sets",runCatching {
                    manager.concurrentCameraIds.filter { id in it }.joinToString().ifEmpty { "None listed" }
                }.getOrNull())
                if(Build.VERSION.SDK_INT>=33) row("Dynamic range profiles (IDs)",c[Key.REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES]?.supportedProfiles?.joinToString())
                if(map!=null) for((type,label) in listOf(ImageFormat.JPEG to "JPEG",ImageFormat.YUV_420_888 to "YUV",ImageFormat.RAW_SENSOR to "RAW")) {
                    val sizes=(map.getOutputSizes(type).orEmpty().toList()+map.getHighResolutionOutputSizes(type).orEmpty()).distinct()
                    if(sizes.isNotEmpty()) {
                        row("$label maximum",sizes.maxBy { it.width.toLong()*it.height })
                        row("$label advertised minimum / stall (ms)",sizes.joinToString { size ->
                            runCatching { "$size " + "%.1f/%.1f".format(map.getOutputMinFrameDuration(type,size)/1e6,map.getOutputStallDuration(type,size)/1e6) }.getOrDefault("$size ?")
                        })
                    }
                }
                row("JPEG", map?.getOutputSizes(ImageFormat.JPEG)?.joinToString())
                row("RAW capability", Key.REQUEST_AVAILABLE_CAPABILITIES_RAW in flags)
                row("RAW sensor", map?.getOutputSizes(ImageFormat.RAW_SENSOR)?.joinToString() ?: "None listed")
                row("Private streams", map?.getOutputSizes(ImageFormat.PRIVATE)?.joinToString())
                row("Recorder sizes", map?.getOutputSizes(MediaRecorder::class.java)?.joinToString())
                row("AE fps (independent of size)", c[Key.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES]?.joinToString())
                row("High speed · size and fps", speed.joinToString { "${it.width}×${it.height} @ ${it.min}–${it.max}" }.ifEmpty { "None listed" })
                row("UHD fixed 120 high speed", if (speed.supportsFixed(3840,2160,120)) "Advertised" else "Unconfirmed")
            }
            Lens(id,side,selector,details,manualFocus,wb,
                if (manual) c[Key.SENSOR_INFO_SENSITIVITY_RANGE] else null,
                if (manual) c[Key.SENSOR_INFO_EXPOSURE_TIME_RANGE] else null, night == true,extension(ExtensionMode.HDR)==true,
                CaptureRequest.CONTROL_SCENE_MODE in keys && CaptureRequest.CONTROL_MODE in keys &&
                    c[Key.CONTROL_AVAILABLE_SCENE_MODES]?.contains(CaptureRequest.CONTROL_SCENE_MODE_ACTION)==true &&
                    c[Key.CONTROL_AVAILABLE_MODES]?.contains(CaptureRequest.CONTROL_MODE_USE_SCENE_MODE)==true,
                c[Key.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES]?.contains(1)==true,
                c[Key.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION]?.contains(1)==true,
                Key.REQUEST_AVAILABLE_CAPABILITIES_RAW in flags && !map?.getOutputSizes(ImageFormat.RAW_SENSOR).isNullOrEmpty() && yuv.isNotEmpty(),
                yuv.isNotEmpty(),c[Key.SENSOR_ORIENTATION] ?: 0,c[Key.CONTROL_AE_LOCK_AVAILABLE]==true,
                c[Key.CONTROL_AWB_LOCK_AVAILABLE]==true,realtime,
                c[Key.CONTROL_AF_AVAILABLE_MODES]?.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)==true,
                c[Key.CONTROL_AE_COMPENSATION_RANGE]?.let { it.lower<0 && it.upper>0 }==true,
                c[Key.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES]?.toList().orEmpty())
        } catch (e: Exception) { Lens(id,"Unavailable",null,e.message ?: "Inspection failed") }
    }
    return Inventory(lenses, runCatching {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { it.isEncoder }.flatMap { codec ->
            codec.supportedTypes.filter { it.startsWith("video/") }.map { type ->
                val profiles = runCatching { codec.getCapabilitiesForType(type).profileLevels.joinToString {
                    "${it.profile}/${it.level}" } }.getOrNull()
                "$type  ·  ${codec.name}\nProfile/level IDs   ${profiles?.ifEmpty { null } ?: "Unknown"}"
            }
        }.joinToString("\n\n")
    }.getOrElse { "Codec list unavailable" })
}
