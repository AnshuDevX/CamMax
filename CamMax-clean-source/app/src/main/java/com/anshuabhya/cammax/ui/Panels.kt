package com.anshuabhya.cammax.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.anshuabhya.cammax.Options
import com.anshuabhya.cammax.CameraModel
import com.anshuabhya.cammax.imaging.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anshuabhya.cammax.camera.*
import kotlin.math.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Panel(title: String, inventory: Inventory, lens: Lens, options: Options, live: Live,
          night: Boolean, session: PhotoSession, change: (Options)->Unit, navigate: (String)->Unit) {
    ModalBottomSheet(onDismissRequest={ navigate("") },containerColor=MaterialTheme.colorScheme.surface,
        sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)) {
        Row(Modifier.fillMaxWidth().padding(horizontal=16.dp),verticalAlignment=Alignment.CenterVertically) {
            Text(title,style=MaterialTheme.typography.titleMedium,modifier=Modifier.weight(1f))
            TextButton(onClick={navigate("")}) { Text("Done") }
        }
        key(title) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement=Arrangement.spacedBy(12.dp)) {
                when (title) {
                    "Lenses" -> inventory.selectable.forEach { item ->
                        TextButton(onClick={change(options.copy(lens=item.id)); navigate("")}) {
                            Text(item.label + if (item.id == lens.id) "   ·   Active" else "")
                        }
                    }
                    "Device capabilities" -> {
                        Text("Photo session   ·   ${lens.label}",color=MaterialTheme.colorScheme.primary)
                        Text(if (live.open) "Camera open · JPEG stream ${live.size} before crop" else "No open session")
                        Text("Open Video to check a camera and encoder together, measure FPS and inspect the latest result.")
                        Text("Advertised by Android",color=MaterialTheme.colorScheme.primary)
                        Text("Sizes and AE ranges are independent. Only the listed high-speed pairs belong together. ? means unavailable.")
                        inventory.lenses.forEach {
                            HorizontalDivider()
                            Text(it.label,color=MaterialTheme.colorScheme.primary)
                            Text(it.details,style=MaterialTheme.typography.bodyMedium)
                        }
                        Text("Video encoders",color=MaterialTheme.colorScheme.primary)
                        Text(inventory.codecs,style=MaterialTheme.typography.bodyMedium)
                    }
                    "Adjust" -> Adjust(lens,live,night,session)
                }
            }
        }
    }
}

@Composable
private fun Adjust(lens: Lens, live: Live, night: Boolean, session: PhotoSession) {
    val m = live.manual
    if (live.max > live.min) {
        Text("Zoom   %.2f×".format(live.zoom))
        Slider(live.zoom,session::zoom,Modifier.semantics { contentDescription="Zoom" },valueRange=live.min..live.max)
    }
    if (live.high > live.low && m.iso == null) {
        Text("Exposure   %+.2f EV".format(live.ev*live.step))
        Slider(live.ev.toFloat(),{session.ev(it.roundToInt())},Modifier.semantics { contentDescription="Exposure compensation" },
            valueRange=live.low.toFloat()..live.high.toFloat(),steps=live.high-live.low-1)
    } else Text(if (m.iso!=null) "Exposure compensation requires auto ISO" else "Exposure compensation unavailable")
    if (night) {
        Text("Turn off Night or HDR to use manual controls.")
        return
    }
    HorizontalDivider()
    Text("Camera2 requests",color=MaterialTheme.colorScheme.primary)
    if(lens.action && (m==Manual() || m.action) && !live.torch &&
        live.flashMode==androidx.camera.core.ImageCapture.FLASH_MODE_OFF) {
        FilterChip(selected=m.action,onClick={session.manual(Manual(action=!m.action))},
            label={Text("Action · reduce motion blur")})
        if(m.action) {
            Text("Camera chooses exposure for motion. Turn off Action for manual controls.")
            return
        }
    }
    val iso = lens.iso
    val time = lens.time
    if (iso == null || time == null || iso.upper <= iso.lower || time.upper <= time.lower) {
        Text("Manual ISO and shutter unavailable")
    } else if (live.torch || live.flashMode != androidx.camera.core.ImageCapture.FLASH_MODE_OFF) {
        Text("Turn off flash and torch before setting manual exposure.")
    } else {
        TextButton(onClick={
            session.manual(if (m.iso==null) m.copy(iso=iso.clamp(200),nanos=time.clamp(10_000_000L))
                else m.copy(iso=null,nanos=null))
        }) { Text(if (m.iso==null) "Set manual ISO and shutter" else "Use auto exposure") }
        if (m.iso != null && m.nanos != null) {
            LogControl("ISO",iso.lower.toLong(),iso.upper.toLong(),m.iso.toLong(),m.iso.toString()) {
                session.manual(m.copy(iso=it.toInt()))
            }
            LogControl("Shutter",time.lower,time.upper,m.nanos,"%.3f ms".format(m.nanos/1e6)) {
                session.manual(m.copy(nanos=it))
            }
        }
    }
    if (lens.manualFocus>0) {
        Text("Focus   " + (m.focus?.let { "%.2f D".format(it) } ?: "Auto"))
        Slider(m.focus ?: 0f,{session.manual(m.copy(focus=it))},Modifier.semantics { contentDescription="Focus distance" },
            valueRange=0f..lens.manualFocus)
        if (m.focus!=null) TextButton(onClick={session.manual(m.copy(focus=null))}) { Text("Autofocus") }
    } else Text("Manual focus unavailable")
    if (lens.white.size>1) {
        Text("White balance")
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            lens.white.forEach { (id,name) ->
                FilterChip(selected=(m.wb ?: 1)==id,onClick={session.manual(m.copy(wb=if(id==1) null else id))},
                    label={Text(name)})
            }
        }
    } else Text("White balance presets unavailable")
    if (m!=Manual()) TextButton(onClick={session.manual(Manual())}) { Text("Reset to auto") }
}

@Composable
private fun LogControl(name: String, low: Long, high: Long, value: Long, label: String, apply: (Long)->Unit) {
    Text("$name   $label")
    val start = ln(low.coerceAtLeast(1).toDouble())
    val span = ln(high.toDouble())-start
    Slider(((ln(value.toDouble())-start)/span).toFloat().coerceIn(0f,1f),
        { apply(exp(start+span*it).roundToLong().coerceIn(low,high)) },
        Modifier.semantics { contentDescription=name })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImagePanel(model:CameraModel,live:Live,session:PhotoSession,close:()->Unit) {
    val look by model.look.collectAsStateWithLifecycle()
    val frame by model.analysis.sample.collectAsStateWithLifecycle()
    var samples by remember { mutableStateOf<Map<Grade,android.graphics.Bitmap>>(emptyMap()) }
    DisposableEffect(look.style) {
        model.analysis.requestSample=look.style!=Style.ORIGINAL
        onDispose { model.analysis.requestSample=false; model.analysis.sample.value=null }
    }
    LaunchedEffect(frame) {
        frame?.let { runCatching { swatches(it) }.onSuccess { result -> samples=result } }
    }
    var tool by remember { mutableStateOf("Brightness") }
    ModalBottomSheet(onDismissRequest=close,containerColor=MaterialTheme.colorScheme.surface,
        sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=16.dp),
            verticalArrangement=Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text("Image",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
                TextButton(onClick={model.look.value=Look();model.set("grade","NATURAL");model.set("amount",100);session.zoom(1f);tool="Brightness"}) { Text("Reset") }
                TextButton(onClick=close) { Text("Done") }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                Style.entries.forEach { style ->
                    FilterChip(selected=look.style==style,onClick={
                        model.look.value=look.copy(style=style)
                        tool=if(style==Style.BEAUTY) "Glow" else "Brightness"
                    },label={Text(style.name.lowercase().replaceFirstChar { it.uppercase() })})
                }
            }
            if(look.style==Style.ORIGINAL) Text("Direct camera output · no GPU processing")
            else {
                Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    Grade.entries.forEach { g ->
                        val chosen=g==look.grade
                        Column(Modifier.width(94.dp).clickable {
                            model.look.value=look.copy(grade=g)
                            model.set("grade",g.name)
                        }.padding(4.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                            samples[g]?.let { b ->
                                Image(b.asImageBitmap(),null,Modifier.size(80.dp,58.dp),
                                    contentScale=androidx.compose.ui.layout.ContentScale.Crop)
                            }
                            Text(g.label,color=if(chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                style=MaterialTheme.typography.labelMedium)
                            if(chosen) HorizontalDivider(Modifier.width(32.dp),2.dp,MaterialTheme.colorScheme.primary)
                        }
                    }
                }
                Text("Strength · ${(look.amount*100).roundToInt()}%")
                Slider(look.amount,{model.look.value=look.copy(amount=it)},onValueChangeFinished={
                    model.set("amount",(model.look.value.amount*100).roundToInt())
                })
                if(look.style==Style.BEAUTY) Text("Up to three faces · teeth on the largest confident face",
                    style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.primary)
                val names=buildList {
                    if(look.style==Style.BEAUTY) { add("Glow");add("Shine");add("Face light");add("Smoothness");add("Texture");add("Eyes");add("Teeth") }
                    add("Brightness");add("Saturation");add("Sharpness");add("Warmth");add("Noise reduction")
                    if(live.max>live.min) add("Zoom")
                }
                Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    names.forEach { name ->
                        FilterChip(tool==name,{tool=name},{Text(name)})
                    }
                }
                val selected=if(tool in names) tool else "Brightness"
                val value=when(selected) {
                    "Face light" -> look.faceLight
                    "Texture" -> look.texture
                    "Eyes" -> look.eyes
                    "Teeth" -> look.teeth
                    "Shine" -> look.shine
                    "Glow" -> look.glow
                    "Smoothness" -> look.smooth
                    "Saturation" -> look.saturation
                    "Sharpness" -> look.sharpness
                    "Warmth" -> look.warmth
                    "Noise reduction" -> look.noise
                    "Zoom" -> live.zoom
                    else -> look.brightness
                }
                val range=when(selected) {
                    "Brightness" -> -.65f.. .65f
                    "Warmth" -> -1f..1f
                    "Saturation" -> 0f..1.6f
                    "Zoom" -> live.min..live.max
                    else -> 0f..1f
                }
                Text(selected+"   "+if(selected=="Zoom") "%.2fx".format(value) else "${(value*100).roundToInt()}%",color=MaterialTheme.colorScheme.primary)
                Slider(value,{ v ->
                    if(selected=="Zoom") session.zoom(v)
                    else model.look.value=when(selected) {
                        "Face light" -> look.copy(faceLight=v)
                        "Texture" -> look.copy(texture=v)
                        "Eyes" -> look.copy(eyes=v)
                        "Teeth" -> look.copy(teeth=v)
                        "Shine" -> look.copy(shine=v)
                        "Glow" -> look.copy(glow=v)
                        "Smoothness" -> look.copy(smooth=v)
                        "Saturation" -> look.copy(saturation=v)
                        "Sharpness" -> look.copy(sharpness=v)
                        "Warmth" -> look.copy(warmth=v)
                        "Noise reduction" -> look.copy(noise=v)
                        else -> look.copy(brightness=v)
                    }
                },Modifier.semantics { contentDescription=selected },valueRange=range)
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}
