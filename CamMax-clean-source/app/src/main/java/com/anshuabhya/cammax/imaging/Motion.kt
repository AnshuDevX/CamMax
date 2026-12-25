package com.anshuabhya.cammax.imaging

import android.content.Context
import android.hardware.*
import android.os.Handler
import kotlin.math.*

/** High-pass integrated roll, evaluated only up to the current exposure timestamp. */
class RollFilter {
    private var time=0L
    var roll=0f
        private set
    fun sample(ns:Long,rate:Float) {
        if(ns<=time || !rate.isFinite()) return
        val dt=(ns-time)*1e-9f
        time=ns
        if(dt>.1f) { roll=0f;return }
        val pan=(abs(rate)-.32f).coerceIn(0f,1f)
        roll=(roll*exp(-dt*(5f+pan*10f))+rate*dt*(1f-pan)).coerceIn(-.042f,.042f)
    }
    fun correction(frame:Long)=if(frame-time in 0..75_000_000L) roll else 0f
}

// Limited to camera devices timestamped with elapsedRealtimeNanos.
// Sensor callbacks and texture acquisition share the EGL handler.
internal class Motion(ctx:Context,handler:Handler,private val front:Boolean) : SensorEventListener {
    private val manager=ctx.getSystemService(SensorManager::class.java)
    private val times=LongArray(128)
    private val rates=FloatArray(128)
    private var read=0
    private var write=0
    private val filter=RollFilter()
    private var crop=1f
    init {
        val gyro=requireNotNull(manager.getDefaultSensor(Sensor.TYPE_GYROSCOPE))
        check(manager.registerListener(this,gyro,SensorManager.SENSOR_DELAY_GAME,handler)) { "Gyroscope unavailable" }
    }
    override fun onAccuracyChanged(sensor:Sensor?,accuracy:Int) {}
    override fun onSensorChanged(event:SensorEvent) {
        times[write]=event.timestamp
        rates[write]=event.values[2]
        write=(write+1)%128
        if(write==read) read=(read+1)%128
    }
    fun apply(m:FloatArray,stamp:Long,w:Int,h:Int) {
        while(read!=write && times[read]<=stamp) {
            filter.sample(times[read],rates[read])
            read=(read+1)%128
        }
        val a=filter.correction(stamp)*(if(front) -1f else 1f)
        val s=sin(a)
        val c=cos(a)
        val aspect=w.toFloat()/h
        val needed=1f/(c+abs(s)*max(aspect,1f/aspect))
        crop=min(needed,crop+.0012f)
        val x=m[0]*crop
        val y=m[5]*crop
        m[12]+=.5f*m[0]
        m[13]+=.5f*m[5]
        m[0]=x*c
        m[1]=y*s*aspect
        m[4]=-x*s/aspect
        m[5]=y*c
        m[12]-=.5f*(m[0]+m[4])
        m[13]-=.5f*(m[1]+m[5])
    }
    fun close()=manager.unregisterListener(this)
}
