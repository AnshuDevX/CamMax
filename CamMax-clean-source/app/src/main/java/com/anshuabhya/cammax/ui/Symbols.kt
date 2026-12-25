package com.anshuabhya.cammax.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val Ice = Color(0xFFA3E2FF)
val Glass = Color(0xA611171D)

enum class Mark { FLASH, OFF, TORCH, NIGHT, SETTINGS, FLIP, GALLERY, TIMER, TUNE, LENS, BACK, WAVE }

@Composable
fun Tool(description: String, mark: Mark? = null, label: String? = null, active: Boolean = false,
         action: () -> Unit) {
    val ink = if (active) Ice else Color.White
    IconButton(onClick = action, modifier = Modifier.sizeIn(minWidth=48.dp,minHeight=48.dp)
        .background(Glass,CircleShape).semantics { contentDescription = description; selected = active }) {
        if (label != null) Text(label,color=ink,fontSize=13.sp,maxLines=1)
        else Canvas(Modifier.size(24.dp)) {
            val stroke = Stroke(1.8f, cap=StrokeCap.Round)
            scale(size.width/24f,pivot=Offset.Zero) {
                fun line(x:Int,y:Int,a:Int,b:Int) = drawLine(ink,Offset(x.toFloat(),y.toFloat()),
                    Offset(a.toFloat(),b.toFloat()),1.8f,StrokeCap.Round)
                fun circle(r:Float,x:Int=12,y:Int=12) = drawCircle(ink,r,Offset(x.toFloat(),y.toFloat()),style=stroke)
                when(mark) {
                    Mark.WAVE -> {
                        line(3,10,3,14);line(7,6,7,18);line(12,3,12,21)
                        line(17,7,17,17);line(21,10,21,14)
                        if(!active) line(3,3,21,21)
                    }
                    Mark.FLASH,Mark.OFF -> {
                        line(14,2,5,14); line(5,14,11,14); line(11,14,10,22)
                        line(10,22,19,10); line(19,10,13,10); line(13,10,14,2)
                        if (mark == Mark.OFF) line(3,3,21,21)
                    }
                    Mark.TORCH -> { line(5,4,19,4); line(6,8,18,8); line(6,8,9,13); line(18,8,15,13)
                        line(9,13,9,21); line(15,13,15,21); line(9,21,15,21); line(12,14,12,16) }
                    Mark.SETTINGS -> { circle(7f); circle(2.5f)
                        repeat(8) { rotate(it*45f,Offset(12f,12f)) { line(12,2,12,5) } } }
                    Mark.NIGHT -> {
                        drawArc(ink,0f,270f,false,Offset(3f,3f),Size(18f,18f),style=stroke)
                        drawArc(ink,90f,90f,false,Offset(12f,-6f),Size(18f,18f),style=stroke)
                    }
                    Mark.FLIP -> {
                        repeat(2) { rotate(it*180f,Offset(12f,12f)) {
                            drawArc(ink,202f,130f,false,Offset(3f,4f),Size(18f,16f),style=stroke)
                            line(20,3,20,9); line(20,9,15,9)
                        } }
                    }
                    Mark.GALLERY -> { drawRect(ink,Offset(3f,4f),Size(18f,16f),style=stroke)
                        circle(1.5f,8,9); line(4,18,10,13); line(10,13,13,16); line(13,16,17,11); line(17,11,21,15) }
                    Mark.TIMER -> { circle(8f,12,14); line(10,2,14,2); line(12,14,15,10); line(18,7,20,5) }
                    Mark.TUNE -> { repeat(3) {
                        val y = it*7+5
                        val x = if (it==1) 15 else 9
                        line(3,y,x-3,y); circle(2.5f,x,y); line(x+3,y,21,y)
                    } }
                    Mark.LENS -> { circle(9f); circle(5f); circle(1f) }
                    Mark.BACK -> { line(5,12,19,12); line(5,12,11,6); line(5,12,11,18) }
                    null -> Unit
                }
            }
        }
    }
}
