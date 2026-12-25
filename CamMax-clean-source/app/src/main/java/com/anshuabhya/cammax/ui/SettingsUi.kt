package com.anshuabhya.cammax.ui

import android.os.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anshuabhya.cammax.CameraModel
import com.anshuabhya.cammax.Frame
import com.anshuabhya.cammax.capture
import com.anshuabhya.cammax.Options
import com.anshuabhya.cammax.camera.Lens
import kotlinx.coroutines.*

@Composable fun CameraTheme(theme:String,content:@Composable ()->Unit) {
    val dark=theme=="Dark" || (theme=="System" && isSystemInDarkTheme())
    val colors=if(dark) darkColorScheme(primary=Ice,surface=Color(0xff19232e),onSurface=Color.White)
        else lightColorScheme(primary=Color(0xff075da8),surface=Color(0xfff8fafc),onSurface=Color(0xff142334),
            secondaryContainer=Color(0xffd6ebff),onSecondaryContainer=Color(0xff08467a))
    MaterialTheme(colorScheme=colors,content=content)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun Sheet(title:String,close:()->Unit,body:@Composable ColumnScope.()->Unit) {
    ModalBottomSheet(onDismissRequest=close,containerColor=MaterialTheme.colorScheme.surface,
        sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)) {
        Row(Modifier.fillMaxWidth().padding(horizontal=20.dp),verticalAlignment=Alignment.CenterVertically) {
            Text(title,Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
            TextButton(onClick=close){Text("Close")}
        }
        HorizontalDivider()
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement=Arrangement.spacedBy(9.dp),content=body)
    }
}
@Composable fun Chips(names:List<String>,current:String,choose:(String)->Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
        names.forEach { n -> FilterChip(n==current,{choose(n)},{Text(n)}) }
    }
}
@Composable fun Frames(selected:Frame,wide:Boolean,select:(Frame?)->Unit) {
    Sheet("Framing",{select(null)}) {
        var group by remember { mutableStateOf(selected.group) }
        Chips(Frame.entries.map { it.group }.distinct(),group){group=it}
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)){
            for(f in Frame.entries.filter { it.group==group }) {
                val ratio=f.ratio?.toFloat() ?: 2.1f
                val ink=if(selected==f) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                Column(Modifier.width(72.dp).clickable { select(f) }.padding(vertical=8.dp),horizontalAlignment=Alignment.CenterHorizontally){
                    Box(Modifier.size(44.dp),contentAlignment=Alignment.Center) {
                        Box(Modifier.size(if(wide) 36.dp else (36/ratio).dp,if(wide) (36/ratio).dp else 36.dp)
                            .border(2.dp,ink,RoundedCornerShape(3.dp)))
                    }
                    Text(f.label,color=ink)
                }
            }
        }
        Text("Ratios turn with the phone. Full fits the screen. Native keeps the entire JPEG field.",style=MaterialTheme.typography.bodySmall)
    }
}

@Composable fun SettingsPanel(model:CameraModel,lens:Lens,options:Options,night:Boolean,hdr:Boolean,
                             setNight:(Boolean)->Unit,setHdr:(Boolean)->Unit,open:(String)->Unit){
    val p by model.prefs.collectAsStateWithLifecycle()
    var free by remember {mutableStateOf("")}
    LaunchedEffect(Unit) {free=withContext(Dispatchers.IO) {
        runCatching { "%.1f GB free".format(StatFs(Environment.getExternalStorageDirectory().path).availableBytes/1e9) }.getOrDefault("")
    }}
    Sheet("Settings",{open("")}) {
        @Composable fun section(name:String){
            HorizontalDivider()
            Text(name,color=MaterialTheme.colorScheme.primary,style=MaterialTheme.typography.labelLarge)
        }
        @Composable fun route(name:String,id:String=name) {
            Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clickable { open(id) },verticalAlignment=Alignment.CenterVertically) {
                Text(name,Modifier.weight(1f));Text("›",color=MaterialTheme.colorScheme.primary)
            }
        }
        route("Video")
        route("Audio")
        route("Image & Beauty","Image")
        section("General")
        Chips(listOf("Light","Dark","System"),p.theme){model.set("theme",it)}
        Text("Viewfinder guides")
        Chips(listOf("Off","Thirds","Golden","Diagonals","Centre","Safe area"),p.get("guides",if(p.flag("grid")) "Thirds" else "Off")) {model.set("guides",it)}
        Text("Exposure and focus · preview only")
        Chips(listOf("Off","Zebra","Peaking","False colour"),p.get("assist","Off")) {model.set("assist",it)}
        Text("Histogram")
        Chips(listOf("Off","Luma","RGB"),p.get("histogram","Off")) {model.set("histogram",it)}
        Toggle("Spirit level",p.flag("level")){model.set("level",it)}
        Toggle("Haptic feedback",p.flag("haptic",true)){model.set("haptic",it)}
        Toggle("Keep camera awake",p.flag("awake",true)){model.set("awake",it)}
        Text("Volume buttons")
        Chips(listOf("System","Photo","Video"),p.get("volume","System")){model.set("volume",it)}
        Text("Timer")
        Chips(listOf("0","3","5","10"),options.timer.toString()){model.update(options.copy(timer=it.toInt()))}
        section("Photo")
        route("Framing · "+options.frame.label,"Framing")
        Toggle("Mirror saved selfies",options.mirror){model.update(options.copy(mirror=it))}
        if(lens.hdr) Toggle("HDR",hdr){ if(it) model.set("capture","Photo");setHdr(it) }
        if(lens.night) Toggle("Night",night){ if(it) model.set("capture","Photo");setNight(it) }
        Text("JPEG quality")
        Chips(listOf("90","96","100"),p.get("jpeg","96")){model.set("jpeg",it)}
        Toggle("Mirror front video",p.flag("mirrorClip")){model.set("mirrorClip",it)}
        section("Photo technique")
        val techniques=buildList {
            add("Photo")
            if(!night && !hdr) {
                if(lens.raw) add("RAW")
                add("Denoise");add("Super Resolution")
                add("Night Fusion")
                if(lens.continuous || lens.action || lens.iso!=null) add("Wildlife")
                if(lens.iso!=null && lens.time!=null && lens.time.upper>=50_000_000L) {
                    add("Astro"); add("Star Trails");add("Light Painting");add("Waterfall")
                }
                add("Interval");add("Panorama")
                if(lens.manualFocus>0) add("Macro")
                if(lens.bracket) add("Smart HDR")
                if(lens.yuv) add("Never Miss")
            }
        }
        Chips(techniques,p.capture) {model.set("capture",it)}
        when(p.capture) {
            "RAW" -> {
                Text("Full sensor DNG · no digital crop, flash, selfie mirror or image effects. Preview pauses for the Camera2 handoff.")
                Toggle("Also save camera JPEG",p.flag("rawPair")){model.set("rawPair",it)}
            }
            "Panorama" -> {
                Text("Four pictures · move half a frame between shots. Reduced size, best for distant scenes.")
                Chips(listOf("Right","Down"),p.get("pan","Right")) {model.set("pan",it)}
            }
            "Super Resolution" -> {
                Text("Experimental · 2× output only with usable subpixel shifts and memory. Otherwise saves the best original size.")
                Chips(listOf("Auto","Fast","Detail"),p.get("detail","Auto")) {model.set("detail",it)}
            }
            "Interval" -> {
                Text("Interval · seconds")
                Chips(listOf("1","2","5","10","30","60","300","3600"),p.get("interval","5")) {model.set("interval",it)}
                Text("Photos · stay in the foreground")
                Chips(listOf("5","10","30","60","120","500"),p.get("repeats","10")) {model.set("repeats",it)}
            }
            "Night Fusion" -> Toggle("Skip stacking in bright scenes",p.flag("nightAuto")){model.set("nightAuto",it)}
            "Wildlife" -> {
                Text("Tap the subject for focus. A five-shot series keeps the best frame. Shorter exposures depend on the light and lens.")
                if(!p.flag("afLock")) Toggle("Follow tapped detail",p.flag("follow")){model.set("follow",it)}
            }
            "Astro","Light Painting","Waterfall","Star Trails" -> {
                Text("Tripod · requested exposure in ms, capped by lens. Manual exposure overrides this.")
                Chips(listOf("50","125","250","500","1000","2000","4000").filter { it.toLong()*1000000L<=(lens.time?.upper ?: 0L) },p.get("exposureMs","500")) {model.set("exposureMs",it)}
                Text("Frames")
                Chips(listOf("3","5","8","12","16","24","32"),p.get("stackCount","8")) {model.set("stackCount",it)}
            }
            "Macro" -> {
                Text("Near and far · % of ${"%.2f".format(lens.manualFocus)} diopters")
                Chips(listOf("60","80","100"),p.get("near","100")) {model.set("near",it)}
                Chips(listOf("0","15","30","50"),p.get("far","30")) {model.set("far",it)}
                Text("Focus steps · keep the subject still")
                Chips(listOf("3","5","8","12","16","24","32"),p.get("steps","5")) {model.set("steps",it)}
            }
            "Denoise" -> Chips(listOf("Auto","Low","Medium","High"),p.get("stackLevel","Auto")){model.set("stackLevel",it)}
            "Smart HDR" -> Chips(listOf("Auto","On"),p.get("smartHDR","On")) {model.set("smartHDR",it)}
            "Never Miss" -> {
                Text("Pre-capture seconds · reduced YUV size, limited by memory")
                Chips(listOf("0.25","0.5","1","2"),p.get("pre","0.5")) {model.set("pre",it)}
            }
        }
        if(!night && !hdr) {
            if(lens.aeLock) Toggle("Lock auto exposure",p.flag("aeLock")) {model.set("aeLock",it)}
            if(lens.awbLock) Toggle("Lock auto white balance",p.flag("wbLock")) {model.set("wbLock",it)}
            if(lens.manualFocus>0) Toggle("Keep tap focus locked",p.flag("afLock")) {model.set("afLock",it)}
        }
        section("Hold shutter for burst")
        if(lens.yuv && !night && !hdr) Toggle("Fast burst · reduced YUV size",p.flag("fastBurst")){model.set("fastBurst",it)}
        if(p.flag("fastBurst")) {
            val size by model.fastResolution.collectAsStateWithLifecycle()
            val peak=p.number("peak.${lens.id}.$size",0)
            val rates=listOf("Auto","Maximum")+listOf(5,10,12,15,20,30).filter { it<=peak }.map { it.toString() }
            Text("Rate limit · fps")
            Chips(rates,p.get("burstRate","Auto")) { model.set("burstRate",it) }
            if(peak==0) Text("Hold once to measure available rates.",style=MaterialTheme.typography.bodySmall)
        }
        Text("Save")
        Chips(listOf("Best Shot","Best 3","Best 5","Fusion","Save all"),p.get("keep","Best Shot")) {model.set("keep",it)}
        Text("Burst length in seconds")
        Chips(listOf("Hold","1","3","5"),p.get("length","Hold")) {model.set("length",it)}
        Text("Rate is measured from unique camera timestamps. Heat, memory and free space can stop capture.",style=MaterialTheme.typography.bodySmall)
        section("Performance")
        Chips(listOf("Balanced","Quality","Battery saver"),p.profile){model.set("profile",it)}
        Text("Zoom speed")
        Chips(listOf("Slow","Normal","Fast"),when(p.number("speed",100)){65->"Slow";150->"Fast";else->"Normal"}){
            model.set("speed",when(it){"Slow"->65;"Fast"->150;else->100})
        }
        section("Gestures")
        Toggle("Hand shutter",p.flag("gestures")){model.set("gestures",it)}
        if(p.flag("gestures")) {
            Text("Uses processed modes. Release your hand between actions. Hold thumbs down for at least 1.6 seconds.")
            for((key,label) in listOf("Palm" to "Palm · timer","Victory" to "Victory · photo","Up" to "Thumb up · video","Down" to "Thumb down · stop"))
                Toggle(label,p.flag("pose$key",true)) { model.set("pose$key",it) }
            Text("Detection confidence (%)")
            Chips(listOf("70","80","90"),p.get("confidence","80")){ model.set("confidence",it) }
            Text("Hold (ms)")
            Chips(listOf("500","750","1200"),p.get("hold","750")){ model.set("hold",it) }
            Text("Palm timer (seconds)")
            Chips(listOf("3","5","10"),p.get("countdown","3")){ model.set("countdown",it) }
        }
        section("Storage")
        Text("DCIM/Camera · $free")
        Text("Photos and videos share the CAMX sequence.",style=MaterialTheme.typography.bodySmall)
        section("Advanced")
        route("Manual controls","Adjust")
        route("Device capabilities")
        Toggle("Performance diagnostics",p.debug){model.set("diagnostics",it)}
        if(p.debug) {
            val report by model.debugInfo.collectAsStateWithLifecycle()
            Text(report.ifEmpty { "Waiting for processed preview" })
        }
    }
}
