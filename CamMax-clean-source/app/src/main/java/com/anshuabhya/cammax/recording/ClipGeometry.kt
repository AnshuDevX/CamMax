package com.anshuabhya.cammax.recording

/** Immutable for one file. Sensor pixels go through exactly one rotation. */
class ClipGeometry(width:Int,height:Int,sensor:Int,physicalSurface:Int,front:Boolean,
                   processed:Boolean,canTranspose:Boolean,mirrorFront:Boolean) {
    val upright=rotationHint(sensor,physicalSurface,front)
    val pixels=if(processed && (upright%180==0 || canTranspose)) upright else 0
    val metadata=(upright-pixels+360)%360
    val encodedWidth=if(pixels%180==0) width else height
    val encodedHeight=if(pixels%180==0) height else width

    // Column-major GL, +Y up. A left/right flip in final portrait space becomes
    // a vertical flip before the player applies a quarter-turn metadata hint.
    val vertices=when(pixels) {
        0 -> floatArrayOf(1f,0f,0f,1f)
        90 -> floatArrayOf(0f,-1f,1f,0f)
        180 -> floatArrayOf(-1f,0f,0f,-1f)
        270 -> floatArrayOf(0f,1f,-1f,0f)
        else -> error("Expected a quarter turn")
    }.apply {
        if(processed && front && mirrorFront) {
            val axis=if(metadata%180==0) 0 else 1
            this[axis]*=-1f
            this[axis+2]*=-1f
        }
    }
    fun matches(w:Int,h:Int,rotation:Int)=w==encodedWidth && h==encodedHeight && rotation==metadata
}

// Camera2 buffer transforms are orthogonal flips/quarter-turns plus crop.
// Retain the producer's texel-safe crop, undo producer orientation and mirror,
// and keep the GL bottom-left to sensor top-left origin conversion. CameraX
// SurfaceOutput performs its own compensation and must never pass through here.
fun sensorTexture(input:FloatArray,out:FloatArray) {
    out.fill(0f)
    out[0]=kotlin.math.abs(input[0])+kotlin.math.abs(input[4])
    out[5]=-kotlin.math.abs(input[1])-kotlin.math.abs(input[5])
    out[12]=input[12]+minOf(0f,input[0])+minOf(0f,input[4])
    out[13]=input[13]+maxOf(0f,input[1])+maxOf(0f,input[5])
    out[10]=1f
    out[15]=1f
}
fun alignedCrop(w:Int,h:Int,ratio:Double,ax:Int,ay:Int,accept:(Int,Int)->Boolean):Pair<Int,Int>? {
    if(ratio<=0.0) return if(accept(w,h)) w to h else null
    val r=if(w>=h) ratio else 1.0/ratio
    var best:Pair<Int,Int>?=null
    var error=Double.MAX_VALUE
    val top=minOf(w,(h*r).toInt())/ax*ax
    for(x in top downTo (top*.94).toInt() step ax) {
        val y0=(x/r/ay).toInt()*ay
        for(y in y0..y0+ay step ay) {
            if(y>h || y<=0) continue
            val diff=kotlin.math.abs(x.toDouble()/y/r-1)
            val score=diff+.01*(1.0-x.toDouble()/top)
            if(diff<.004 && score<error && accept(x,y)) { best=x to y;error=score }
        }
    }
    return best
}

fun centreTexture(m:FloatArray,w:Int,h:Int,cw:Int,ch:Int) {
    val sx=cw.toFloat()/w
    val sy=ch.toFloat()/h
    m[12]+=m[0]*(1f-sx)*.5f
    m[13]+=m[5]*(1f-sy)*.5f
    m[0]*=sx
    m[5]*=sy
}
