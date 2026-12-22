package com.example.studyrpg.expedition.ui

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.nativeCanvas

internal val Ink = Color(0xFFE9F5F0)
internal val MutedInk = Color(0xFFA7C7BD)
internal val Mint = Color(0xFF91E8BA)
internal val Amber = Color(0xFFFFD48B)
internal val Panel = Color(0xFF182C31)

/** All artwork is native vector drawing in the 800 x 480 logical hardware viewport. */
internal fun DrawScope.gameText(text: String, x: Float, baseline: Float, size: Float = 21f,
                                color: Color = Ink, bold: Boolean = false, maxWidth: Float = Float.MAX_VALUE) {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = android.graphics.Color.argb((color.alpha * 255).toInt(), (color.red * 255).toInt(),
            (color.green * 255).toInt(), (color.blue * 255).toInt())
        textSize = size
        typeface = if (bold) Typeface.create("sans-serif", Typeface.BOLD) else Typeface.create("sans-serif", Typeface.NORMAL)
    }
    var shown = text
    if (paint.measureText(shown) > maxWidth) {
        val count = paint.breakText(shown, true, (maxWidth - paint.measureText("…")).coerceAtLeast(0f), null)
        shown = shown.take(count) + "…"
    }
    drawContext.canvas.nativeCanvas.drawText(shown, x, baseline, paint)
}

internal fun DrawScope.gameParagraph(text: String, x: Float, y: Float, width: Float,
                                     fontSize: Float = 20f, lineHeight: Float = 30f, maxLines: Int = 4,
                                     color: Color = MutedInk) {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = fontSize }
    var remaining = text
    var row = 0
    while (remaining.isNotEmpty() && row < maxLines) {
        val newline = remaining.indexOf('\n').takeIf { it >= 0 } ?: remaining.length
        val count = paint.breakText(remaining.take(newline), true, width, null).coerceAtLeast(1).coerceAtMost(remaining.length)
        val segment = remaining.take(count).trimEnd('\n')
        val isLast = row == maxLines - 1 && remaining.length > count
        gameText(segment + if (isLast) "…" else "", x, y + row * lineHeight, fontSize, color, maxWidth = width)
        remaining = remaining.drop(count).trimStart('\n')
        row++
    }
}

internal fun DrawScope.drawRobot(x: Float, y: Float, size: Float = 32f, facing: Int = 0, celebrating: Boolean = false) {
    translate(x, y) {
        drawOval(Color.Black.copy(alpha = .18f), Offset(-size * .6f, size * .25f), Size(size * 1.2f, size * .4f))
        drawRoundRect(Color(0xFFDDECE5), Offset(-size * .43f, -size * .38f), Size(size * .86f, size * .86f), CornerRadius(size * .18f))
        drawRoundRect(Color(0xFF244A49), Offset(-size * .32f, -size * .23f), Size(size * .64f, size * .36f), CornerRadius(5f))
        drawCircle(Mint, size * .055f, Offset(-size * .13f, -size * .04f))
        drawCircle(Mint, size * .055f, Offset(size * .13f, -size * .04f))
        drawLine(Color(0xFF7B9F85), Offset(0f, -size * .38f), Offset(size * .03f, -size * .67f), 3f, StrokeCap.Round)
        drawOval(Mint, Offset(size * .02f, -size * .73f), Size(size * .3f, size * .14f))
        val direction = when (facing.mod(4)) { 0 -> Offset(0f, -1f); 1 -> Offset(1f, 0f); 2 -> Offset(0f, 1f); else -> Offset(-1f, 0f) }
        val tip = direction * size * .79f
        drawCircle(Amber, size * .065f, tip)
        if (celebrating) {
            drawLine(Amber, Offset(-size * .7f, -size * .55f), Offset(-size * .85f, -size * .78f), 3f, StrokeCap.Round)
            drawLine(Amber, Offset(size * .7f, -size * .55f), Offset(size * .85f, -size * .78f), 3f, StrokeCap.Round)
        }
    }
}

internal fun DrawScope.drawRover(x: Float, y: Float, scale: Float, motor: Boolean, tracks: Boolean,
                                 antenna: Boolean, lamp: Boolean, rack: Boolean, facing: Int = 1, bodyTint: Color? = null) {
    translate(x, y) {
        // The translated origin is the rover anchor. DrawScope.center still refers to the
        // complete display; rotating around it sent north/west/south vehicles off screen.
        rotate((facing - 1) * 90f, pivot = Offset.Zero) {
            val s = scale
            drawOval(Color.Black.copy(alpha = .2f), Offset(-55f * s, 14f * s), Size(110f * s, 25f * s))
            if (tracks) {
                drawRoundRect(Color(0xFF21353C), Offset(-51f * s, 4f * s), Size(102f * s, 25f * s), CornerRadius(12f * s))
                for (i in 0..8) drawLine(Color(0xFF8DA6A0), Offset((-44 + i * 11) * s, 9 * s), Offset((-44 + i * 11) * s, 23 * s), 3 * s)
            } else {
                listOf(-33f, 33f).forEach { wheel ->
                    drawCircle(Color(0xFF23373D), 15 * s, Offset(wheel * s, 17 * s))
                    drawCircle(Color(0xFF809B94), 7 * s, Offset(wheel * s, 17 * s))
                }
            }
            drawRoundRect(bodyTint ?: if (motor) Color(0xFFE4CC89) else Color(0xFF88948B), Offset(-53 * s, -22 * s), Size(106 * s, 40 * s), CornerRadius(12 * s))
            drawLine(Color.White.copy(alpha=.24f),Offset(-38*s,-16*s),Offset(34*s,-16*s),2*s)
            drawRoundRect(Color(0xFFB9D4CB), Offset(-17 * s, -48 * s), Size(52 * s, 39 * s), CornerRadius(12 * s))
            drawRoundRect(Color(0xFF345B60), Offset(-10 * s, -41 * s), Size(37 * s, 23 * s), CornerRadius(6 * s))
            drawLine(Color.White.copy(alpha = .42f), Offset(-4 * s, -37 * s), Offset(10 * s, -24 * s), 3 * s)
            drawCircle(if (motor) Mint else Color(0xFFB45E52), 6 * s, Offset(-33 * s, -8 * s))
            drawRoundRect(if (lamp) Amber else Color(0xFFDBD3B6), Offset(45 * s, -12 * s), Size(13 * s, 14 * s), CornerRadius(4 * s))
            if (lamp) {
                val beam = Path().apply { moveTo(58 * s, -9 * s); lineTo(83 * s, -20 * s); lineTo(83 * s, 17 * s); lineTo(58 * s, 0f); close() }
                drawPath(beam, Amber.copy(alpha = .16f))
            }
            if (rack) {
                drawRoundRect(Color(0xFFA9A68A), Offset(-50 * s, -40 * s), Size(32 * s, 18 * s), CornerRadius(3 * s))
                drawLine(Color(0xFF5D746B), Offset(-45 * s, -40 * s), Offset(-45 * s, -22 * s), 3 * s)
                drawLine(Color(0xFF5D746B), Offset(-23 * s, -40 * s), Offset(-23 * s, -22 * s), 3 * s)
            }
            if (antenna) {
                drawLine(MutedInk, Offset(21 * s, -45 * s), Offset(21 * s, -70 * s), 3 * s)
                drawCircle(Mint, 5 * s, Offset(21 * s, -72 * s))
                drawArc(Mint.copy(alpha = .65f), -75f, 150f, false, Offset(10 * s, -82 * s), Size(22 * s, 22 * s), style = Stroke(2 * s))
            }
            if(motor){
                drawLine(Color(0xFF6D858B),Offset(-50*s,7*s),Offset(-63*s,7*s),4*s)
                drawArc(Amber,40f,285f,false,Offset(-70*s,2*s),Size(12*s,12*s),style=Stroke(3*s))
            }
            if (!motor) {
                drawLine(Color(0xFF6D746D), Offset(-4 * s, 10 * s), Offset(5 * s, -3 * s), 4 * s)
                drawLine(Color(0xFF6D746D), Offset(5 * s, -3 * s), Offset(15 * s, 9 * s), 4 * s)
            }
        }
    }
}

internal fun DrawScope.drawTower(x: Float, y: Float, scale: Float, restored: Boolean, pulse: Float = 0f) {
    translate(x, y) {
        val s = scale
        drawOval(Color.Black.copy(alpha = .2f), Offset(-31 * s, 8 * s), Size(62 * s, 19 * s))
        drawLine(Color(0xFF9DB4AC), Offset(-23 * s, 9 * s), Offset(0f, -99 * s), 9 * s)
        drawLine(Color(0xFF9DB4AC), Offset(23 * s, 9 * s), Offset(0f, -99 * s), 9 * s)
        for (i in 0..2) {
            val yy = (-17 - 24 * i) * s
            val half = (19 - 5 * i) * s
            drawLine(Color(0xFF607D76), Offset(-half, yy), Offset(half, yy), 5 * s)
            drawCircle(if (restored) Mint else Color(0xFF4F605B), 4 * s, Offset(0f, yy))
        }
        drawRoundRect(Color(0xFFC7D4B8), Offset(-24 * s, -101 * s), Size(48 * s, 16 * s), CornerRadius(5 * s))
        drawCircle(if (restored) Amber else Color(0xFF745F52), 8 * s, Offset(0f, -111 * s))
        if (restored) repeat(3) { i ->
            val radius = (18f + i * 14f + pulse * 9f) * s
            drawCircle(Mint.copy(alpha = (.42f - i * .1f) * (1 - pulse * .45f)), radius, Offset(0f, -111 * s), style = Stroke(2 * s))
        }
    }
}

internal fun DrawScope.drawBase(motor: Boolean, tracks: Boolean, antenna: Boolean, lamp: Boolean,
                               rack: Boolean, plaque: Boolean, restored: Boolean, pulse: Float) {
    drawRoundRect(Color(0xFF263F43), Offset(24f, 70f), Size(432f, 324f), CornerRadius(18f))
    for (i in 0..16) {
        val xx = 36f + (i * 67 % 405)
        val yy = 83f + (i * 31 % 100)
        drawCircle(Color(0xFFB9DDD0).copy(alpha = .35f), if (i % 3 == 0) 2.1f else 1.2f, Offset(xx, yy))
    }
    val hills = Path().apply { moveTo(24f, 244f); cubicTo(80f, 130f, 144f, 190f, 200f, 210f); cubicTo(288f, 123f, 368f, 168f, 456f, 201f); lineTo(456f, 394f); lineTo(24f, 394f); close() }
    drawPath(hills, Color(0xFF355E56))
    drawOval(Color(0xFF6C8270), Offset(50f, 235f), Size(364f, 118f))
    drawRoundRect(Color(0xFFADBDAB), Offset(67f, 192f), Size(108f, 78f), CornerRadius(19f))
    drawRoundRect(Color(0xFF3A6665), Offset(84f, 211f), Size(46f, 25f), CornerRadius(7f))
    drawRoundRect(Color(0xFF486B5D), Offset(139f, 219f), Size(22f, 51f), CornerRadius(6f))
    drawLine(Mint, Offset(86f, 199f), Offset(152f, 199f), 3f, StrokeCap.Round)
    drawRover(259f, 284f, 1.05f, motor, tracks, antenna, lamp, rack)
    drawRobot(352f, 302f, 43f, celebrating = restored)
    if (restored) drawTower(387f, 229f, .57f, true, pulse)
    if (plaque || restored) {
        drawRoundRect(Color(0xFF846E4F), Offset(78f, 298f), Size(71f, 34f), CornerRadius(5f))
        gameText(if (restored) "01 ★" else "启程", 89f, 322f, 20f, Amber, true)
    }
    gameText("星芽基地", 44f, 102f, 23f, Ink, true)
    gameText(if (restored) "信号已连接，旅程被记住" else if (motor) "芽芽和探索车，等你出发" else "远方的信号，等待第一次回应", 44f, 374f, 18f, Ink, maxWidth = 390f)
}

internal fun DrawScope.drawMap(grid: List<String>, route: Int, px: Int, py: Int, facing: Int,
                               claimed: Set<String>, motor: Boolean, tracks: Boolean, antenna: Boolean,
                               lamp: Boolean, rack: Boolean, restored: Boolean, pulse: Float) {
    val floor = listOf(Color(0xFF6F8072), Color(0xFFA49475), Color(0xFF4C7663), Color(0xFF596B79))[route.coerceIn(0, 3)]
    val wall = listOf(Color(0xFF3D5553), Color(0xFF667765), Color(0xFF254A40), Color(0xFF303F58))[route.coerceIn(0, 3)]
    // Two soft banks of mist belong only to the silent tower map. Painting beneath scenery keeps
    // the grid gaps, obstacles, mud, site labels and player readable; repair removes the whole veil.
    val towerMist = if (route == 3 && !restored) Brush.linearGradient(
        0f to Color.Transparent,
        .18f to Color(0xFFDAE9E7).copy(alpha = .08f),
        .34f to Color(0xFFDAE9E7).copy(alpha = .26f),
        .50f to Color(0xFFDAE9E7).copy(alpha = .08f),
        .66f to Color(0xFFDAE9E7).copy(alpha = .20f),
        .82f to Color(0xFFDAE9E7).copy(alpha = .06f),
        1f to Color.Transparent,
        start = Offset(32f, 92f), end = Offset(442f, 376f),
    ) else null
    grid.forEachIndexed { row, line -> line.forEachIndexed { col, tile ->
        val x = 24f + col * 48f
        val y = 64f + row * 48f
        drawRect(if (tile == '#') wall else floor, Offset(x, y), Size(47f, 47f))
        towerMist?.let { drawRect(it, Offset(x, y), Size(47f, 47f)) }
        if (tile == '#') {
            if (route == 2) {
                drawCircle(Color(0xFF315D48), 15f, Offset(x + 25, y + 24))
                drawCircle(Color(0xFF46745A), 10f, Offset(x + 21, y + 17))
                drawLine(Color(0xFFACBA83), Offset(x + 25, y + 35), Offset(x + 25, y + 43), 3f)
            } else {
                drawRoundRect(wall.copy(red = (wall.red + .06f).coerceAtMost(1f)), Offset(x + 6, y + 9), Size(36f, 31f), CornerRadius(7f))
                drawLine(Color.White.copy(alpha = .08f), Offset(x + 9, y + 14), Offset(x + 32, y + 14), 2f)
            }
        } else {
            drawCircle(Color.White.copy(alpha = .08f), 1.5f, Offset(x + 11, y + 35))
            when (tile) {
                'M' -> {
                    drawOval(Color(0xFF675344), Offset(x + 2, y + 5), Size(44f, 39f))
                    repeat(3) { n -> drawLine(Color(0xFF9B805A), Offset(x + 9, y + 14 + n * 9), Offset(x + 37, y + 17 + n * 9), 2f) }
                }
                'S' -> {
                    drawRoundRect(Color(0xFF3F7065), Offset(x + 5, y + 5), Size(38f, 38f), CornerRadius(8f))
                    gameText("⌂", x + 10, y + 33, 29f, Mint, true)
                }
                'A', 'B', 'C', 'D' -> {
                    val taken = tile.toString() in claimed
                    if (tile == 'D') {
                        drawRect(Color(0xFF202833).copy(alpha = if (lamp) .5f else .94f), Offset(x, y), Size(47f, 47f))
                        if (lamp) drawCircle(Amber.copy(alpha = .17f), 24f, Offset(x + 24, y + 24))
                    }
                    val tint = if (taken) Color(0xFF687F74) else Amber
                    drawRoundRect(tint, Offset(x + 10, y + if (taken) 20 else 12), Size(29f, if (taken) 16f else 27f), CornerRadius(4f))
                    drawLine(Color(0xFF536B5F), Offset(x + 12, y + 23), Offset(x + 37, y + 23), 3f)
                    if (taken) drawLine(tint, Offset(x + 10, y + 12), Offset(x + 37, y + 7), 4f, StrokeCap.Round)
                    else if (tile == 'D' && !lamp) gameText("?", x + 18, y + 34, 23f, Ink, true)
                    else gameText(tile.toString(), x + 17, y + 34, 18f, Color(0xFF273D3F), true)
                }
                'G' -> {
                    drawRoundRect(if (restored) Color(0xFF376F61) else Color(0xFF927A50), Offset(x + 4, y + 4), Size(40f, 40f), CornerRadius(7f))
                    if (route == 3) drawTower(x + 25, y + 38, .28f, restored, pulse)
                    else {
                        drawRoundRect(Color(0xFFC8D7C4), Offset(x + 13, y + 12), Size(24f, 26f), CornerRadius(5f))
                        drawCircle(if (restored) Mint else Amber, 5f, Offset(x + 25, y + 24))
                        if (restored) gameText("✓", x + 13, y + 35, 25f, Color(0xFF164B3A), true)
                    }
                    gameText("G", x + 4, y + 14, 13f, Ink, true)
                }
            }
        }
    } }
    val playerX = 48f + px * 48f
    val playerY = 88f + py * 48f
    if (motor) {
        drawRover(playerX, playerY + 6, .34f, true, tracks, antenna, lamp, rack, facing)
        val d = when (facing.mod(4)) { 0 -> Offset(0f, -1f); 1 -> Offset(1f, 0f); 2 -> Offset(0f, 1f); else -> Offset(-1f, 0f) }
        val side = Offset(-d.y, d.x)
        val arrow = Path().apply {
            moveTo(playerX + d.x * 24, playerY + d.y * 24)
            lineTo(playerX + d.x * 13 + side.x * 5, playerY + d.y * 13 + side.y * 5)
            lineTo(playerX + d.x * 13 - side.x * 5, playerY + d.y * 13 - side.y * 5)
            close()
        }
        drawPath(arrow, Amber)
    } else drawRobot(playerX, playerY + 3, 30f, facing)
    drawRoundRect(Color.White.copy(alpha = .15f), Offset(23f, 63f), Size(434f, 338f), CornerRadius(3f), style = Stroke(2f))
}

internal fun DrawScope.drawCircuit(rotations: List<Int>, editable: List<Int>, selected: Int, powered: Set<Int>,
                                   templateB: Boolean, solved: Boolean, hint: Int? = null, pulse: Float = 0f,
                                   fullyLit: Boolean = true) {
    val cell = 104f
    val left = 78f
    val top = 127f
    drawRoundRect(Color(0xFF203B3D), Offset(36f, 75f), Size(420f, 316f), CornerRadius(18f))
    gameText(if (solved) "电路已接通" else "把电流接到输出端", 60f, 109f, 22f, if (solved) Mint else Ink, true)
    rotations.take(6).forEachIndexed { index, direction ->
        val x = left + index % 3 * cell
        val y = top + index / 3 * cell
        val center = Offset(x + cell / 2, y + cell / 2)
        val isSelected = index == selected
        val mutable = index in editable
        drawRoundRect(if (isSelected) Color(0xFF486D64) else Color(0xFF142C30), Offset(x + 4, y + 4), Size(cell - 8, cell - 8), CornerRadius(12f))
        if (isSelected || hint == index) drawRoundRect(if (hint == index) Amber else Mint, Offset(x + 4, y + 4), Size(cell - 8, cell - 8), CornerRadius(12f), style = Stroke(if (hint == index) 4f else 3f))
        val dirs = listOf(Offset(0f, -1f), Offset(1f, 0f), Offset(0f, 1f), Offset(-1f, 0f))
        val lineColor = if (index in powered) Mint else Color(0xFF637D79)
        val d1 = dirs[direction.mod(4)]
        val d2 = dirs[(direction + 1).mod(4)]
        drawLine(Color.Black.copy(alpha = .18f), center + d1 * 47f + Offset(2f, 2f), center + Offset(2f, 2f), 13f, StrokeCap.Round)
        drawLine(lineColor, center + d1 * 47f, center, 10f, StrokeCap.Round)
        drawLine(lineColor, center, center + d2 * 47f, 10f, StrokeCap.Round)
        drawCircle(if (index in powered) Ink else Color(0xFFB6C8BC), 8f, center)
        if (!mutable) {
            listOf(Offset(x + 16, y + 16), Offset(x + 88, y + 88)).forEach { screw ->
                drawCircle(Color(0xFF7B9088), 4f, screw)
                drawLine(Color(0xFF243C38), screw + Offset(-2f, 0f), screw + Offset(2f, 0f), 1.5f)
            }
        }
        gameText((index + 1).toString(), x + 14f, y + 88f, 15f, MutedInk, true)
    }
    val inY = top + if (templateB) cell * 1.5f else cell * .5f
    val outY = top + if (templateB) cell * .5f else cell * 1.5f
    drawLine(Amber, Offset(48f, inY), Offset(left + 4f, inY), 8f, StrokeCap.Round)
    drawCircle(Amber, 8f, Offset(49f, inY))
    drawLine(if (solved && fullyLit) Mint else Color(0xFF66857D), Offset(left + cell * 3 - 4, outY), Offset(426f, outY), 8f, StrokeCap.Round)
    drawCircle(if (solved && fullyLit) Mint else Color(0xFF66857D), 10f, Offset(425f, outY))
    if (solved && fullyLit) drawCircle(Mint.copy(alpha = .3f * (1 - pulse)), 13 + pulse * 9, Offset(425f, outY), style = Stroke(3f))
    gameText("亮线 = 已通电    螺钉 = 固定零件", 60f, 369f, 18f, MutedInk)
}

internal fun DrawScope.drawEnding(pulse: Float) {
    drawRoundRect(Color(0xFF213A43), Offset(24f, 70f), Size(432f, 324f), CornerRadius(18f))
    repeat(24) { i ->
        val xx = 42f + (i * 61 % 390)
        val yy = 84f + (i * 43 % 245)
        drawCircle(if (i % 3 == 0) Amber else Mint, if (i % 4 == 0) 2.2f else 1.2f, Offset(xx, yy))
    }
    drawOval(Color(0xFF4C7262), Offset(59f, 274f), Size(352f, 75f))
    drawTower(258f, 300f, 1.55f, true, pulse)
    drawRobot(117f, 306f, 52f, celebrating = true)
    gameText("失联的信号，终于有了回应", 44f, 375f, 22f, Ink, true)
}
