package com.anshuabhya.cammax.imaging

import android.content.Context
import android.graphics.*
import org.tensorflow.lite.Interpreter
import java.io.Closeable
import java.nio.*
import kotlin.math.*

/** Single-worker, reusable RGB inference input. All packaged models use NHWC float input in [0,1]. */
private class Net(ctx:Context,file:String,val n:Int):Closeable {
    private val bytes=ctx.assets.open("$file.tflite").use { it.readBytes() }
    private val model=ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).apply {put(bytes);rewind()}
    private val engine=Interpreter(model,Interpreter.Options().setNumThreads(1))
    private val tile=Bitmap.createBitmap(n,n,Bitmap.Config.ARGB_8888)
    private val paint=Paint(Paint.FILTER_BITMAP_FLAG)
    private val canvas=Canvas(tile)
    private val pixels=IntArray(n*n)
    private val input=ByteBuffer.allocateDirect(n*n*12).order(ByteOrder.nativeOrder())
    private val args=arrayOf<Any>(input)
    private val outputs=(0 until engine.outputTensorCount).associateWith {
        ByteBuffer.allocateDirect(engine.getOutputTensor(it).numBytes()).order(ByteOrder.nativeOrder())
    }
    fun eval(image:Bitmap,x:Float,y:Float,size:Float,angle:Float=0f) {
        require(size>0 && size.isFinite())
        canvas.drawColor(Color.BLACK)
        canvas.save()
        canvas.translate(n*.5f,n*.5f)
        canvas.scale(n/size,n/size)
        canvas.rotate(-angle*180f/PI.toFloat())
        canvas.drawBitmap(image,-x,-y,paint)
        canvas.restore()
        tile.getPixels(pixels,0,n,0,0,n,n)
        input.clear()
        for(c in pixels) {
            input.putFloat((c shr 16 and 255)/255f)
            input.putFloat((c shr 8 and 255)/255f)
            input.putFloat((c and 255)/255f)
        }
        input.rewind()
        outputs.values.forEach {it.clear()}
        engine.runForMultipleInputsOutputs(args,outputs)
    }
    fun value(index:Int,i:Int=0)=outputs.getValue(index).getFloat(i*4)
    override fun close() {engine.close();tile.recycle()}
}

data class Mouth(val x:Float,val y:Float,val rx:Float,val ry:Float)
internal class Mesh(ctx:Context):Closeable {
    private val net=Net(ctx,"face_landmarks_detector",256)
    // Inner-lip landmarks, in units of the eye distance. Reject closed or ambiguous mouths.
    fun mouth(b:Bitmap,x:Float,y:Float,d:Float):Mouth? {
        if(d<24f) return null
        net.eval(b,x,y+.32f*d,d*3.35f)
        if(net.value(1)<2.2f) return null
        fun u(i:Int)=(net.value(0,3*i)/256f-.5f)*3.35f
        fun v(i:Int)=(net.value(0,3*i+1)/256f-.5f)*3.35f+.32f
        val width=u(308)-u(78)
        val opening=v(14)-v(13)
        val cx=(u(78)+u(308))*.5f
        val cy=v(13)+opening*.36f
        if(width !in .26f..1.12f || opening !in .05f.. .44f || abs(cx)>.33f || cy !in .42f..1.26f ||
            abs(v(308)-v(78))>.10f) return null
        var bright=0
        for(i in -3..3) {
            val px=(x+(cx+i*width*.074f)*d).toInt()
            val py=(y+cy*d).toInt()
            if(px !in 0 until b.width || py !in 0 until b.height) return null
            val c=b.getPixel(px,py)
            val r=android.graphics.Color.red(c)
            val g=android.graphics.Color.green(c)
            val blue=android.graphics.Color.blue(c)
            if(g>128 && abs(r-g)<18 && abs(g-blue)<42) bright++
        }
        if(bright<4) return null
        return Mouth(cx,cy,width*.34f,opening*.23f)
    }
    override fun close()=net.close()
}

internal class Hands(private val ctx:Context):Closeable {
    private val detect=Net(ctx,"hand_detector",192)
    private var mesh:Net?=null
    fun recognize(image:Bitmap,confidence:Float):String {
        val side=max(image.width,image.height).toFloat()
        detect.eval(image,image.width*.5f,image.height*.5f,side)
        var best=-1
        var score=ln(confidence/(1f-confidence))
        for(i in 0 until 2016) {
            val s=detect.value(1,i)
            if(s>score) {score=s;best=i}
        }
        if(best<0) return ""
        val grid=if(best<1152) 24 else 12
        val cell=if(grid==24) best/2 else (best-1152)/6
        val ax=(cell%grid+.5f)/grid
        val ay=(cell/grid+.5f)/grid
        fun v(i:Int)=detect.value(0,best*18+i)*side/192f
        val angle=atan2(v(8)-v(4),v(5)-v(9))
        val size=max(v(2),v(3))
        if(size<12 || size>side || !angle.isFinite()) return ""
        val x=(ax-.5f)*side+image.width*.5f+v(0)+.5f*size*sin(angle)
        val y=(ay-.5f)*side+image.height*.5f+v(1)-.5f*size*cos(angle)
        val m=mesh ?: Net(ctx,"hand_landmarks_detector",224).also { mesh=it }
        m.eval(image,x,y,2.6f*size,angle)
        if(m.value(1)<confidence) return ""
        fun px(i:Int)=m.value(0,i*3)
        fun py(i:Int)=m.value(0,i*3+1)
        fun dist(i:Int,j:Int)=hypot(px(i)-px(j),py(i)-py(j))
        val palm=dist(0,9)
        if(palm<16) return ""
        fun up(i:Int)=dist(0,i)>dist(0,i-2)+palm*.28f
        if(up(8)&&up(12)) {
            if(up(16)&&up(20)&&dist(4,9)>palm*.72f) return "Palm"
            if(!up(16)&&!up(20)&&dist(8,12)>palm*.43f) return "Victory"
        }
        if(!up(8)&&!up(12)&&!up(16)&&!up(20)&&dist(4,9)>palm*.78f) {
            val dy=(px(4)-px(2))*sin(angle)+(py(4)-py(2))*cos(angle)
            if(dy<-.46f*palm) return "Up"
            if(dy>.46f*palm) return "Down"
        }
        return ""
    }
    override fun close(){detect.close();mesh?.close()}
}

class Hold {
    private var active=""
    private var since=0L
    private var blockedUntil=0L
    private var armed=true
    private var last=0L
    fun check(pose:String,now:Long,hold:Long):String? {
        if(active!=pose || now-last>850) { active=pose;since=now }
        last=now
        if(pose.isEmpty() && now-since>=400) armed=true
        if(pose.isEmpty() || !armed || now<blockedUntil || now-since<hold) return null
        armed=false
        blockedUntil=now+3000
        return pose
    }
}
