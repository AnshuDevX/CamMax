package com.anshuabhya.cammax

import android.app.Application
import android.util.Rational
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.datastore.preferences.core.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.anshuabhya.cammax.camera.*
import com.anshuabhya.cammax.storage.*
import com.anshuabhya.cammax.recording.*
import com.anshuabhya.cammax.audio.*
import android.os.Build
import com.anshuabhya.cammax.audio.VoiceSettings
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.guava.await

enum class Frame(val label: String, val ratio: Rational?,val group:String="Popular") {
    FULL("Full",null), STANDARD("4:3",Rational(4,3)), WIDE("16:9",Rational(16,9)), SQUARE("1:1",Rational(1,1)),
    NATIVE("Native",null,"Photography"), PRINT("3:2",Rational(3,2),"Photography"),
    POST("5:4",Rational(5,4),"Social"), PHONE("9:19.5",Rational(39,18),"Social"),
    DOUBLE("18:9",Rational(2,1),"Advanced"), TALL("20:9",Rational(20,9),"Advanced"),
    SCOPE("21:9",Rational(21,9),"Cinema"), FLAT("1.85:1",Rational(185,100),"Cinema"),
    FILM("1.91:1",Rational(191,100),"Cinema"), ULTRA("2.39:1",Rational(239,100),"Cinema")
}
data class Options(val frame: Frame = Frame.FULL, val timer: Int = 0, val mirror: Boolean = false, val lens: String = "")
data class Ready(val inventory: Inventory, val provider: ProcessCameraProvider, val extensions: ExtensionsManager?)

class CameraModel(private val app: Application) : AndroidViewModel(app) {
    val album = Album(app)
    private val frame = stringPreferencesKey("frame")
    private val timer = intPreferencesKey("timer")
    private val mirror = booleanPreferencesKey("mirror")
    private val lens = stringPreferencesKey("lens")
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val look = MutableStateFlow(com.anshuabhya.cammax.imaging.Look())
    val prefs=MutableStateFlow(Settings())
    val loaded=MutableStateFlow(false)
    val preparing=MutableStateFlow(false)
    val fastResolution=MutableStateFlow("")
    val debugInfo=MutableStateFlow("")
    val hot=MutableStateFlow(0)
    private val modes=mutableMapOf<String,Deferred<List<VideoMode>>>()
    fun catalog(id:String)=modes.getOrPut(id) {
        viewModelScope.async(Dispatchers.IO) { candidates(app,id) }
    }
    fun set(key:String,value:Any) {
        prefs.update { Settings(it.values+(key to value.toString())) }
        viewModelScope.launch {
            runCatching { app.preferences.edit { it[stringPreferencesKey("ui.$key")]=value.toString() } }
                .onFailure { messages.tryEmit("Preference could not be saved") }
        }
    }
    private fun validationKey(id:String,p:Settings)=
        "verified5.$id.${Build.FINGERPRINT.hashCode()}.${p.stabilization}.${look.value.style}.${p.profile}.${p.audio}"
    var lastQuarter:Int?=null
    val analysis=com.anshuabhya.cammax.imaging.Analysis(app,prefs,hot,debugInfo,messages)
    val recorder=Recorder(app,album,analysis,{ messages.tryEmit(it) },{look.value},{ c ->
        viewModelScope.launch {
            val p=prefs.value
            if(p.get("mode").isBlank() && hot.value<2) set(validationKey(c.id,p),c.mode.key())
        }
    })
    val extracting=MutableStateFlow(false)
    fun extractFrame(fraction:Float) {
        val uri=album.lastVideo.value ?: return
        if(!extracting.compareAndSet(false,true)) return
        viewModelScope.launch {
            try { messages.tryEmit("Saved · "+album.extract(uri,fraction,prefs.value.number("jpeg",96))) }
            catch(_:Exception) { messages.tryEmit("Cannot decode the last clip") }
            catch(_:OutOfMemoryError) { messages.tryEmit("Insufficient memory to decode this frame") }
            finally { extracting.value=false }
        }
    }
    private var preparation:Job?=null
    fun cancelStart() { preparation?.cancel(); recorder.finish() }
    fun record(id:String,degrees:Int,allowSound:Boolean) {
        if(preparing.value || recorder.status.value.stage!=Stage.PHOTO || recorder.status.value.testing) return
        preparing.value=true
        preparation=viewModelScope.launch {
            try {
                val p=prefs.value
                val modes=catalog(id).await()
                val selected=p.get("mode")
                val mirror=p.flag("mirrorClip") && ready.value?.inventory?.selectable?.any { it.id==id && it.front }==true
                val frame=Frame.entries.find { it.label==p.get("videoCrop") } ?: Frame.NATIVE
                val screen=app.resources.displayMetrics
                val ratio=if(frame==Frame.FULL) maxOf(screen.widthPixels,screen.heightPixels).toDouble()/minOf(screen.widthPixels,screen.heightPixels)
                    else frame.ratio?.toDouble() ?: 0.0
                val filter=mirror || ratio>0 || p.lapse>1 || p.stabilization=="Enhanced" || look.value.style!=com.anshuabhya.cammax.imaging.Style.ORIGINAL
                val warm=app.thermal()>=2 || p.profile=="Battery saver"
                val validated=p.get(validationKey(id,p))
                val picks=if(selected.isNotBlank()) modes.filter { it.key()==selected }
                    else modes.filter { !it.constrained && it.fps<=60 && it.size.height<=1080 }
                        .sortedBy { if(!warm && it.key()==validated) -1 else autoRank(it.size.height,it.fps,it.codec=="HEVC",warm) }
                        .distinctBy { Triple(it.size,it.fps,it.mime) }.take(4)
                check(picks.isNotEmpty()) { "Video unavailable for this lens. Choose Automatic in Settings." }
                check(!filter || !picks.first().constrained) { "High speed requires Original, Native framing, hardware stabilization and no mirror or time-lapse." }
                val sound=allowSound && !p.slow && p.lapse==1
                val mic=if(sound) withContext(Dispatchers.IO) { app.inputChoice(p,voicePrefs.value) } else MicChoice()
                val choices=withContext(Dispatchers.Default) { picks.mapNotNull { mode ->
                    val rate=if(selected.isBlank()) mode.bitrate(.12f) else p.number("bitrate",mode.bitrate(.12f))
                    val crop=if(ratio==0.0) mode.size else {
                        val v=android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos
                            .find { it.name==mode.encoder }?.getCapabilitiesForType(mode.mime)?.videoCapabilities ?: return@mapNotNull null
                        val (w,h)=alignedCrop(mode.size.width,mode.size.height,ratio,v.widthAlignment,v.heightAlignment) { x,y ->
                            v.areSizeAndRateSupported(x,y,mode.fps.toDouble())
                        } ?: return@mapNotNull null
                        android.util.Size(w,h)
                    }
                    Selection(id,mode,rate,p.slow,filter,sound,p.stabilization,mirror,crop,p.lapse,p.number("playback",30),p.get("flicker","Camera"))
                } }
                check(choices.isNotEmpty()) { "Encoder cannot crop this mode. Select Native in Video settings." }
                ensureActive()
                recorder.prepare(choices,mic,degrees)
            } catch(_:CancellationException) { }
            catch(e:Exception) { modes.remove(id); messages.tryEmit(e.message ?: "Cannot start video") }
            finally { preparing.value=false }
        }
    }
    private val noiseOn = booleanPreferencesKey("voiceNoise")
    private val strength = floatPreferencesKey("voiceMix")
    private val boost = floatPreferencesKey("voiceGain")
    private val wind = intPreferencesKey("voiceWind")
    private val hum = intPreferencesKey("voiceHum")
    val voicePrefs = app.preferences.data.map {
        VoiceSettings(it[noiseOn] ?: true,it[strength] ?: .8f,it[boost] ?: 0f,it[wind] ?: 0,it[hum] ?: 0)
    }.catch { emit(VoiceSettings()) }.stateIn(viewModelScope,SharingStarted.Eagerly,VoiceSettings())
    fun saveVoice(v: VoiceSettings) {
        viewModelScope.launch {
            runCatching {
                app.preferences.edit {
                    it[noiseOn]=v.enabled
                    it[strength]=v.mix
                    it[boost]=v.gain
                    it[wind]=v.wind
                    it[hum]=v.hum
                }
            }.onFailure { messages.tryEmit("Voice settings could not be saved") }
        }
    }
    val mediaReport = MutableStateFlow("")
    init {
        viewModelScope.launch {
            runCatching { app.preferences.edit { data ->
                for((key,value) in data.asMap().toMap()) if(key.name.startsWith("ui.") &&
                    retiredSetting(key.name.removePrefix("ui."),value.toString())) data.remove(stringPreferencesKey(key.name))
            } }
            val saved=app.preferences.data.catch { emit(emptyPreferences()) }.first()
            prefs.value=Settings(saved.asMap().entries.filter { it.key.name.startsWith("ui.") && !retiredSetting(it.key.name.removePrefix("ui."),it.value.toString()) }.associate { it.key.name.removePrefix("ui.") to it.value.toString() })
            val grade=com.anshuabhya.cammax.imaging.Grade.entries.find { it.name==prefs.value.get("grade") }
            if(grade!=null) look.value=look.value.copy(grade=grade,amount=prefs.value.number("amount",100).coerceIn(0,100)/100f)
            loaded.value=true
        }
        viewModelScope.launch {
            runCatching { album.recoverVideo() }.onSuccess { if (it!=null) mediaReport.value="Recovery · $it" }
                .onFailure { mediaReport.value="Previous MP4 pending recovery" }
        }
    }
    override fun onCleared() { cancelStart() }
    val options = app.preferences.data.map { p ->
        Options(Frame.entries.firstOrNull { it.name == p[frame] } ?: Frame.FULL,
            p[timer] ?: 0, p[mirror] ?: false, p[lens] ?: "")
    }.catch { messages.emit("Settings unavailable"); emit(Options()) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    private val _ready = MutableStateFlow<Ready?>(null)
    val ready = _ready.asStateFlow()
    val failure = MutableStateFlow<String?>(null)
    private var scan: Job? = null

    fun update(value: Options) {
        viewModelScope.launch {
            try {
                app.preferences.edit {
                    it[frame] = value.frame.name
                    it[timer] = value.timer
                    it[mirror] = value.mirror
                    it[lens] = value.lens
                }
            } catch (e: Exception) { messages.tryEmit("Could not save settings") }
        }
    }

    fun discover() {
        if (scan?.isActive == true) return
        modes.clear()
        failure.value = null
        _ready.value = null
        scan = viewModelScope.launch {
            try {
                val provider = ProcessCameraProvider.getInstance(app).await()
                val extensions = runCatching { ExtensionsManager.getInstanceAsync(app,provider).await() }.getOrNull()
                val found = withContext(Dispatchers.IO) { inspect(app,provider,extensions) }
                check(found.selectable.isNotEmpty()) { "No selectable camera. Check camera privacy settings." }
                _ready.value = Ready(found,provider,extensions)
            } catch (e: Exception) { failure.value = e.message ?: "Camera unavailable" }
        }
    }
}
