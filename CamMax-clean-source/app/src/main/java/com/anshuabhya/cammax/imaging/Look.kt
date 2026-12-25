package com.anshuabhya.cammax.imaging

import kotlin.math.*

enum class Style { ORIGINAL, NATURAL, BEAUTY }
enum class Grade(val label:String,val saturation:Float=1f,val contrast:Float=0f,val warmth:Float=0f,
                 val lift:Float=0f,val detail:Float=0f,val split:Float=0f,val green:Float=0f) {
    NATURAL("Natural"),
    CRYSTAL("Crystal",1.01f,.10f,-.06f,.02f,.32f),
    VIVID("Vivid",1.27f,.12f,.06f),
    PORTRAIT("Portrait",.94f,-.09f,.10f,.13f,-.10f),
    CINEMA("Cinematic",.86f,.22f,.15f,-.05f,0f,.85f),
    LAND("Landscape",1.18f,.16f,-.12f,0f,.20f,0f,.22f),
    GOLD("Golden Hour",1.11f,.04f,.95f,.12f,0f,.25f),
    NIGHT("Night Clear",.98f,.04f,-.1f,.25f,-.12f),
    FILM("Soft Film",.88f,-.22f,.20f,.09f,-.18f,.24f),
    MONO("Deep Mono",0f,.38f,0f,-.03f,.18f),
    COOL("Cool Tone",.97f,.03f,-.78f),
    WARM("Warm Classic",.93f,.14f,.63f),
    NEUTRAL("Neutral Pro",.94f,-.06f,0f,-.04f,-.27f),
    STREET("Street",.84f,.30f,-.14f,-.08f,.23f,.25f)
}

data class Look(
    val style: Style = Style.NATURAL,
    val brightness: Float = 0f, val saturation: Float = 1.07f,
    val sharpness: Float = .32f, val warmth: Float = 0f,
    val noise: Float = .38f, val glow: Float = .45f, val smooth: Float = .48f, val faceLight:Float=.38f, val texture:Float=.5f, val eyes:Float=.48f, val teeth:Float=0f,
    val shine:Float=.36f,val grade:Grade=Grade.NATURAL,val amount:Float=1f
)

data class Portrait(val x: Float, val y: Float, val span: Float, val roll: Float,val mouth:Mouth?=null,val others:List<Portrait> = emptyList()) {
    fun blend(new: Portrait): Portrait {
        if (hypot(new.x-x,new.y-y)>span || abs(new.roll-roll)>1f) return new
        return Portrait(x*.55f+new.x*.45f,y*.55f+new.y*.45f,
            span*.6f+new.span*.4f,roll*.55f+new.roll*.45f,new.mouth?.let { n -> mouth?.let { m -> Mouth((m.x+n.x)/2,(m.y+n.y)/2,(m.rx+n.rx)/2,(m.ry+n.ry)/2) } ?: n },
            new.others.map { other ->
                others.minByOrNull { hypot(it.x-other.x,it.y-other.y) }?.blend(other) ?: other
            })
    }
}

fun sourceFace(x: Float,y: Float,d: Float,rotation: Int,w: Float,h: Float): Portrait {
    val angle = -rotation * Math.PI.toFloat()/180f
    return when (rotation) {
        90 -> Portrait(y,h-x,d,angle)
        180 -> Portrait(w-x,h-y,d,angle)
        270 -> Portrait(w-y,x,d,angle)
        else -> Portrait(x,y,d,0f)
    }
}

class Budget(fps: Int) {
    private val interval=1_000_000_000L/fps
    private var pressure=0
    var light=false
        private set
    var millis=0f
        private set
    fun tick(ns: Long) {
        millis=millis*.9f+ns/1e7f
        pressure=(pressure+if(ns>interval*.78) 3 else -1).coerceIn(0,30)
        if(pressure>=18) light=true
        if(pressure==0 && ns<interval*.45) light=false
    }
}
