package com.anshuabhya.cammax.imaging

import android.content.Context
import com.anshuabhya.cammax.Settings
import kotlinx.coroutines.flow.*

class Analysis(val ctx:Context,val prefs:StateFlow<Settings>,val thermal:StateFlow<Int>,
               val stats:MutableStateFlow<String>,val notices:MutableSharedFlow<String>) {
    val bins=MutableStateFlow(IntArray(256))
    val subject=MutableStateFlow<Subject?>(null)
    val histogram get()=enabled && prefs.value.get("histogram","Off")!="Off"
    val sample=MutableStateFlow<android.graphics.Bitmap?>(null)
    @Volatile var requestSample=false
    val gestures=MutableSharedFlow<String>(extraBufferCapacity=1)
    val paused=MutableStateFlow(false)
    val enabled get()=!paused.value && thermal.value<3
    val hands get()=enabled && prefs.value.flag("gestures")
}
