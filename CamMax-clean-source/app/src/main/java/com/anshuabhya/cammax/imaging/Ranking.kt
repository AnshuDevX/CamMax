package com.anshuabhya.cammax.imaging

import kotlin.math.*

/** A small luminance field. Use spatially coherent edges instead of raw high frequency energy. */
class Luma(val data:IntArray,val w:Int,val h:Int) {
    init { require(w>=5 && h>=5 && data.size==w*h) }
    val mean=data.average()
    val shadows=data.count { it<23 }.toDouble()/data.size
    val highlights=data.count { it>237 }.toDouble()/data.size
    val score:Double
    init {
        var edge=0.0
        var noise=0.0
        for(y in 2 until h-2) for(x in 2 until w-2) {
            val i=y*w+x
            val dx=abs(data[i-2]-data[i+2])
            val dy=abs(data[i-2*w]-data[i+2*w])
            val weight=if(x in w/4..3*w/4 && y in h/4..3*h/4) 2 else 1
            val strength=max(dx,dy)
            val local=abs(4*data[i]-data[i-1]-data[i+1]-data[i-w]-data[i+w])*.25
            val sharp=max(abs(data[i-1]-data[i+1]),abs(data[i-w]-data[i+w]))
            edge+=weight*min(120,min(strength,sharp))*min(1.0,sharp/32.0)
            noise+=max(0.0,local-strength*.18)
        }
        score=(edge-1.4*noise)/data.size-abs(mean-117)*.034-18*(shadows+highlights)
    }
    fun difference(other:Luma):Double {
        if(w!=other.w || h!=other.h) return 255.0
        var sum=0L
        for(i in data.indices) sum+=abs(data[i]-other.data[i])
        return sum.toDouble()/data.size
    }
}

fun <T> bestMoments(items:List<T>,count:Int,field:(T)->Luma):List<T> {
    val sorted=items.sortedByDescending { field(it).score }
    if(count>=items.size) return items
    val chosen=ArrayList<T>()
    for(item in sorted) {
        if(chosen.none { field(it).difference(field(item))<3.0 }) chosen+=item
        if(chosen.size==count) break
    }
    return chosen
}

class Cadence(private val ceiling:Int=0) {
    private var first=0L
    private var last=0L
    var count=0
        private set
    fun admit(time:Long):Boolean {
        if(time<=last || (last!=0L && ceiling>0 && time-last<970_000_000L/ceiling)) return false
        if(count++==0) first=time
        last=time
        return true
    }
    val fps get()=if(count<2) 0.0 else (count-1)*1e9/(last-first)
}

fun cropDimensions(width:Int,height:Int,ratio:Double):Pair<Int,Int> {
    require(width>=2 && height>=2 && ratio.isFinite() && ratio>=1)
    val aspect=if(width>=height) ratio else 1/ratio
    return (min(width,(height*aspect).roundToInt()) and -2).coerceAtLeast(2) to
        (min(height,(width/aspect).roundToInt()) and -2).coerceAtLeast(2)
}
data class Shift(val dx:Int,val dy:Int,val error:Double)

fun align(ref:Luma,frame:Luma,range:Int=5):Shift {
    require(ref.w==frame.w && ref.h==frame.h)
    val w=ref.w
    val margin=range+1
    require(min(w,ref.h)>2*margin)
    var best=Shift(0,0,Double.MAX_VALUE)
    val gain=((ref.mean+8)/(frame.mean+8)).coerceIn(.34,3.0)
    for(dy in -range..range) for(dx in -range..range) {
        var sum=0.0
        var n=0
        for(y in margin until ref.h-margin step 2) for(x in margin until w-margin step 2) {
            val i=y*w+x
            val diff=abs(ref.data[i]-frame.data[i+dy*w+dx]*gain)
            sum+=min(diff,50.0)
            n++
        }
        val cost=sum/n+.04*(abs(dx)+abs(dy))
        if(cost<best.error) best=Shift(dx,dy,cost)
    }
    return best
}

internal fun luma(c:Int)=(((c shr 16 and 255)*77+(c shr 8 and 255)*150+(c and 255)*29) shr 8)

internal fun blend(a:Int,b:Int,weight:Float):Int {
    val f=(weight*256).roundToInt().coerceIn(0,256)
    val rb=((a and 0xff00ff)*(256-f)+(b and 0xff00ff)*f+0x800080) ushr 8 and 0xff00ff
    val g=((a and 0xff00)*(256-f)+(b and 0xff00)*f+0x8000) ushr 8 and 0xff00
    return -0x1000000 or rb or g
}

internal fun confidence(delta:Int,limit:Int)=((limit-abs(delta)).toFloat()/max(1,limit/2)).coerceIn(0f,1f)

// Consecutive strips from a rightward pan. Coordinates can be transposed for downward pans.
fun overlap(a:Luma,b:Luma):Shift? {
    if(a.w!=b.w || a.h!=b.h) return null
    val w=a.w
    val h=a.h
    var best=Shift(0,0,Double.MAX_VALUE)
    var second=Double.MAX_VALUE
    for(dx in w/5..w*7/10) for(dy in -h/9..h/9) {
        var sum=0L
        var bias=0L
        var n=0
        for(y in h/8 until h-h/8 step 2) for(x in dx until w step 2) {
            val diff=a.data[y*w+x]-b.data[(y-dy)*w+x-dx]
            sum+=diff*diff
            bias+=diff
            n++
        }
        val mean=bias.toDouble()/n
        val cost=sqrt(max(0.0,sum.toDouble()/n-mean*mean))+abs(mean)*.15
        if(cost<best.error) { second=best.error;best=Shift(dx,dy,cost) }
        else second=min(second,cost)
    }
    return best.takeIf { it.error<22 && second>it.error+.12 }
}

fun histogram(pixels:IntArray):IntArray {
    val bins=IntArray(256)
    for(p in pixels) {
        bins[luma(p) shr 2]++
        bins[64+(p shr 18 and 63)]++
        bins[128+(p shr 10 and 63)]++
        bins[192+(p shr 2 and 63)]++
    }
    return bins
}

// Vertex of a quadratic through three adjacent registration costs.
fun fractionalOffset(left:Double,center:Double,right:Double):Double {
    val curvature=left-2*center+right
    if(curvature<.05 || center>min(left,right)) return 0.0
    return ((left-right)*.5/curvature).coerceIn(-.5,.5)
}
fun phaseWeight(dx:Double,dy:Double,subX:Int,subY:Int):Float {
    val u=abs(abs(dx)-.5*subX)
    val v=abs(abs(dy)-.5*subY)
    return (max(0.0,1-2*u)*max(0.0,1-2*v)).toFloat()
}

fun capacity(bytes:Long,width:Int,height:Int):Int {
    require(width>0 && height>0)
    return (bytes/(width.toLong()*height*3/2)).coerceIn(0,150).toInt()
}

data class Subject(val x:Float,val y:Float,val lost:Boolean=false)

class PatchTracker {
    private val patch=IntArray(121)
    private var last:Subject?=null
    fun update(data:IntArray,w:Int,h:Int,target:Subject):Subject {
        if(w<20 || h<20 || target.lost) return target.copy(lost=true)
        val a=(target.x*w).roundToInt().coerceIn(5,w-6)
        val b=(target.y*h).roundToInt().coerceIn(5,h-6)
        val previous=last
        if(previous==null || previous.lost || abs(previous.x-target.x)+abs(previous.y-target.y)>.001f) {
            var lo=255
            var hi=0
            for(i in patch.indices) {
                val value=luma(data[(b+i/11-5)*w+a+i%11-5])
                patch[i]=value
                hi=max(hi,value)
                lo=min(lo,value)
            }
            if(hi-lo<26) return target.copy(lost=true)
            last=target
            return target
        }
        var best=Double.MAX_VALUE
        var bx=a
        var by=b
        for(y in max(5,b-15)..min(h-6,b+15)) for(x in max(5,a-15)..min(w-6,a+15)) {
            var sum=0
            for(i in patch.indices) {
                sum+=abs(luma(data[(y+i/11-5)*w+x+i%11-5])-patch[i])
                if(sum>best) break
            }
            val cost=sum+.6*((a-x)*(a-x)+(b-y)*(b-y))
            if(cost<best) { best=cost;bx=x;by=y }
        }
        return Subject(bx.toFloat()/w,by.toFloat()/h,best>121*28).also { last=it }
    }
}
