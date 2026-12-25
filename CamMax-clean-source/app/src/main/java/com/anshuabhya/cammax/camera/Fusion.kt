package com.anshuabhya.cammax.camera

import android.graphics.*
import androidx.exifinterface.media.ExifInterface
import com.anshuabhya.cammax.imaging.*
import kotlinx.coroutines.*
import java.io.File
import kotlin.math.*

/** One working image and one decoded neighbour. No stack of full-size bitmaps. */
internal object Fusion {
    private fun detail(p:IntArray,i:Int,w:Int):Int {
        var s=0
        for(y in -1..1) for(x in -1..1) {
            val a=i+y*w+x
            s+=abs(luma(p[a+1])-luma(p[a-1]))+abs(luma(p[a+w])-luma(p[a-w]))
        }
        return s
    }
    private fun register(base:Bitmap,b:Bitmap,coarse:Shift,field:Luma):Pair<Int,Int> {
        val w=base.width
        val h=base.height
        var x=(coarse.dx*w.toFloat()/field.w).roundToInt()
        var y=(coarse.dy*h.toFloat()/field.h).roundToInt()
        val cols=24
        val rows=18
        val samples=IntArray(cols*rows)
        for(v in 1..rows) for(u in 1..cols)
            samples[(v-1)*cols+u-1]=luma(base.getPixel(u*w/(cols+1),v*h/(rows+1)))
        var step=Integer.highestOneBit(max(1,w/field.w))
        while(step>0) {
            var best=Double.MAX_VALUE
            val ox=x
            val oy=y
            for(i in -1..1) for(j in -1..1) {
                val dx=ox+i*step
                val dy=oy+j*step
                var sum=0
                var n=0
                for(v in 1..rows) for(u in 1..cols) {
                    val a=u*w/(cols+1)+dx
                    val k=v*h/(rows+1)+dy
                    if(a in 0 until w && k in 0 until h) {
                        sum+=min(44,abs(samples[(v-1)*cols+u-1]-luma(b.getPixel(a,k))))
                        n++
                    }
                }
                val score=sum.toDouble()/max(1,n)+.002*(abs(dx)+abs(dy))
                if(score<best) { best=score;x=dx;y=dy }
            }
            step/=2
        }
        return x to y
    }

    // Estimate sub-pixel offsets from sparse, full-resolution luminance samples.
    private fun fractional(a:Bitmap,b:Bitmap,dx:Int,dy:Int):Pair<Double,Double> {
        fun cost(x:Int,y:Int):Double {
            var total=0.0
            var count=0
            for(j in 2..29) for(i in 2..39) {
                val u=i*a.width/42
                val v=j*a.height/32
                if(u+x in 0 until b.width && v+y in 0 until b.height) {
                    val delta=luma(a.getPixel(u,v))-luma(b.getPixel(u+x,v+y))
                    total+=min(1600,delta*delta)
                    count++
                }
            }
            return total/count.coerceAtLeast(1)
        }
        val c=cost(dx,dy)
        return fractionalOffset(cost(dx-1,dy),c,cost(dx+1,dy)) to
            fractionalOffset(cost(dx,dy-1),c,cost(dx,dy+1))
    }

    /** Two-times linear output. Replace interpolated samples only where a
     * registered neighbour actually provides a different sampling phase. */
    suspend fun reconstruct(frames:List<Moment>,dest:File,progress:(Int)->Unit):Int {
        val ref=frames.first()
        val probe=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        BitmapFactory.decodeFile(ref.file.path,probe)
        val w=probe.outWidth
        val h=probe.outHeight
        if(w<64 || h<64 || w.toLong()*h*25+48_000_000>Runtime.getRuntime().maxMemory()) return 1
        val a=BitmapFactory.decodeFile(ref.file.path) ?: return 1
        var used=1
        val out=try { Bitmap.createBitmap(2*w,2*h,Bitmap.Config.ARGB_8888) }
            catch(t:Throwable) { a.recycle();throw t }
        try {
            Canvas(out).drawBitmap(a,null,Rect(0,0,w*2,h*2),Paint(Paint.FILTER_BITMAP_FLAG))
            val base=IntArray(w)
            val next=IntArray(w)
            val row=IntArray(w*2)
            for(frame in frames.drop(1)) {
                currentCoroutineContext().ensureActive()
                val coarse=align(ref.field,frame.field)
                if(coarse.error>10 || frame.field.score<ref.field.score-3) continue
                val b=BitmapFactory.decodeFile(frame.file.path) ?: continue
                try {
                    if(b.width!=w || b.height!=h) continue
                    val (dx,dy)=register(a,b,coarse,ref.field)
                    val (fx,fy)=fractional(a,b,dx,dy)
                    if(max(abs(fx),abs(fy))<.20) continue
                    val weights=FloatArray(4){ phaseWeight(fx,fy,it%2,it/2) }
                    for(y in 1 until h-1) {
                        if(y%64==0) currentCoroutineContext().ensureActive()
                        a.getPixels(base,0,w,0,y,w,1)
                        for(v in 0..1) {
                            val sy=y+dy+if(fy>0) v else 0
                            if(sy !in 0 until h) continue
                            b.getPixels(next,0,w,0,sy,w,1)
                            out.getPixels(row,0,2*w,0,y*2+v,w*2,1)
                            for(x in 1 until w-1) for(u in 0..1) {
                                if(u+v==0) continue
                                val sx=x+dx+if(fx>0) u else 0
                                if(sx !in 0 until w) continue
                                val i=2*x+u
                                val trust=confidence(luma(row[i])-luma(next[sx]),48)
                                val weight=trust*weights[v*2+u]*.72f
                                if(weight>.04f) row[i]=blend(row[i],next[sx],weight)
                            }
                            out.setPixels(row,0,w*2,0,y*2+v,w*2,1)
                        }
                    }
                    used++
                    progress(used)
                } finally { b.recycle() }
            }
            if(used>1) {
                dest.outputStream().use { check(out.compress(Bitmap.CompressFormat.JPEG,99,it)) }
                ExifInterface(dest).apply {
                    setAttribute("Orientation",ExifInterface(ref.file).getAttribute("Orientation"))
                    saveAttributes()
                }
            }
            return used
        } finally { a.recycle();out.recycle() }
    }

    suspend fun combine(frames:List<Moment>,kind:String,dest:File,progress:(Int)->Unit):Int {
        if(kind=="Super Resolution") return reconstruct(frames,dest,progress)
        val ref=frames.first()
        val opts=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        BitmapFactory.decodeFile(ref.file.path,opts)
        val w=opts.outWidth
        val h=opts.outHeight
        if(w<64 || h<64 || w.toLong()*h*9+36_000_000L>Runtime.getRuntime().maxMemory()) return 1
        opts.inJustDecodeBounds=false
        opts.inMutable=true
        val base=requireNotNull(BitmapFactory.decodeFile(ref.file.path,opts))
        val a=IntArray(w*68)
        val b=IntArray(w*68)
        val row=IntArray(w*64)
        val deliberate=kind in listOf("Star Trails","Light Painting","Waterfall")
        var used=1
        try {
            for(next in frames.drop(1)) {
                currentCoroutineContext().ensureActive()
                progress(used+1)
                if(ref.field.w!=next.field.w || ref.field.h!=next.field.h) continue
                val shift=align(ref.field,next.field)
                val hdr=kind=="Smart HDR"
                if(!deliberate && shift.error>if(hdr) 26 else 15) continue
                val source=BitmapFactory.decodeFile(next.file.path) ?: continue
                try {
                    if(source.width!=w || source.height!=h) continue
                    val (dx,dy)=if(deliberate) 0 to 0 else register(base,source,shift,ref.field)
                    val left=max(2,2-dx)
                    val right=min(w-2,w-2-dx)
                    val bottom=min(h-2,h-2-dy)
                    val gain=((ref.field.mean+8)/(next.field.mean+8)).coerceIn(.34,3.0)
                    for(top in max(2,2-dy) until bottom step 64) {
                        currentCoroutineContext().ensureActive()
                        val n=min(64,bottom-top)
                        base.getPixels(a,0,w,0,top-2,w,n+4)
                        source.getPixels(b,0,w,0,top+dy-2,w,n+4)
                        for(y in 0 until n) for(x in left until right) {
                            val i=(y+2)*w+x
                            val j=i+dx
                            val p=a[i]
                            val q=b[j]
                            val lp=luma(p)
                            val lq=luma(q)
                            val t=when(kind) {
                                "Star Trails","Light Painting" -> if(lq>lp+6) 1f else 0f
                                "Waterfall" -> 1f/(used+1)
                                "Macro" -> {
                                    val u=detail(a,i,w)
                                    val v=detail(b,j,w)
                                    ((v-u-8)/(.35f*u+28f)).coerceIn(0f,1f)*confidence(lp-lq,64)
                                }
                                "Smart HDR" -> {
                                    val headroom=(abs(lp-124)-abs(lq-124)).coerceAtLeast(0)
                                    val trust=if(lp>242 || lp<12) .85f else confidence(lp-(lq*gain).toInt(),55)
                                    min(.55f,headroom/130f)*trust
                                }
                                else -> {
                                    val chroma=max(abs((p shr 16 and 255)-(q shr 16 and 255)),abs((p and 255)-(q and 255)))
                                    confidence(lp-lq,if(lp<70) 38 else 24)*confidence(chroma,55)/(used+1)
                                }
                            }
                            row[y*w+x]=blend(p,q,t)
                        }
                        base.setPixels(row,left,w,left,top,right-left,n)
                    }
                    used++
                } finally { source.recycle() }
            }
            if(used>1) {
                dest.outputStream().buffered().use { check(base.compress(Bitmap.CompressFormat.JPEG,99,it)) }
                val src=ExifInterface(ref.file)
                ExifInterface(dest).apply {
                    for(tag in listOf("Orientation","DateTime","DateTimeOriginal","Make","Model","FocalLength"))
                        src.getAttribute(tag)?.let { setAttribute(tag,it) }
                    saveAttributes()
                }
            }
            return used
        } finally { base.recycle() }
    }
}
