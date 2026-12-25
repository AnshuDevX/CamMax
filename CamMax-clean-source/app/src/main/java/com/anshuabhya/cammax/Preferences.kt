package com.anshuabhya.cammax

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import com.anshuabhya.cammax.audio.*
import com.anshuabhya.cammax.recording.*
import kotlin.math.*

data class Settings(val values:Map<String,String> = emptyMap()) {
    fun get(key:String,default:String="")=values[key] ?: default
    fun flag(key:String,default:Boolean=false)=get(key).toBooleanStrictOrNull() ?: default
    fun number(key:String,default:Int)=get(key).toIntOrNull() ?: default
    val audio get()=flag("audio",true)
    val slow get()=get("mode").isNotBlank() && flag("slow")
    val lapse get()=if(slow) 1 else number("lapse",1).coerceIn(1,30)
    val debug get()=flag("diagnostics")
    val stabilization get()=get("stabilization","Auto")
    val theme get()=get("theme","Light")
    val profile get()=get("profile","Balanced")
    val mic get()=get("microphone")
}
fun VideoMode.key()="${size}|${fps}|${mime}|${constrained}|${encoder}"
fun Context.thermal():Int=if(Build.VERSION.SDK_INT>=29)
    getSystemService(PowerManager::class.java).currentThermalStatus else 0

fun AudioDeviceInfo.routeKey()="${type}|${productName}|${if(Build.VERSION.SDK_INT>=28) address else ""}"
fun Context.inputChoice(p:Settings,voice:VoiceSettings):MicChoice {
    val devices=getSystemService(AudioManager::class.java).inputs()
    val selected=if(p.mic.isEmpty()) devices.firstOrNull {
        it.type==AudioDeviceInfo.TYPE_USB_HEADSET || it.type==AudioDeviceInfo.TYPE_USB_DEVICE ||
        it.type==AudioDeviceInfo.TYPE_USB_ACCESSORY || it.type==AudioDeviceInfo.TYPE_WIRED_HEADSET
    } else devices.find { it.routeKey()==p.mic }
    val id=selected?.id ?: if(p.mic.isEmpty()) null else -1
    return MicChoice(id,p.flag("fallback",true),voice)
}
fun durationForZoom(from:Float,to:Float,speed:Int):Int =
    ((250+180*abs(ln(to/from)))*100/speed.coerceIn(50,200)).roundToInt().coerceIn(180,1000)
fun zoomAt(from:Float,to:Float,progress:Float):Float {
    val t=progress.coerceIn(0f,1f)
    return from*(to/from).pow(t*t*(3-2*t))
}
fun autoRank(height:Int,fps:Int,hevc:Boolean,hot:Boolean):Int =
    abs(fps-30)*10000+abs(height-(if(hot) 720 else 1080))*2+(if(hevc) 1 else 0)

val Settings.capture get()=get("capture","Photo")
val Settings.preSeconds get()=(get("pre","0.5").toDoubleOrNull() ?: .5).coerceIn(.25,2.0)
val Settings.needsFrames get()=flag("fastBurst") || capture=="Never Miss"

internal fun retiredSetting(key:String,value:String?):Boolean =
    key in setOf("scanAuto","shadows","paper","document","scanner") ||
        (key=="capture" && value?.lowercase() in setOf("scan","scanner","document","document scanner"))
