package com.metrolist.android.ipod

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.hypot

private const val DEG_PER_TICK = 15f
private const val CENTER_FRACTION = 0.29f
private const val WHEEL_FRACTION = 0.78f

private val Plastic = Color(0xFFF8F8F8)
private val Label = Color(0xFFA3A3A3)

/**
 * The 1G wheel: a mechanical scroll wheel ringed by four separate buttons, with Select in the middle.
 * Dragging anywhere outside the centre turns the wheel; a tap on the outer ring presses the button there.
 */
@Composable
fun ClickWheel(
    controller: IpodController,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var rotation by remember { mutableFloatStateOf(0f) }

    Canvas(
        modifier
            .aspectRatio(1f)
            .pointerInput(controller) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val c = Offset(size.width / 2f, size.height / 2f)
                    val r = size.width / 2f
                    val start = down.position - c
                    val startDist = hypot(start.x, start.y)
                    if (startDist > r) return@awaitEachGesture
                    val inCenter = startDist < r * CENTER_FRACTION
                    val button = if (inCenter) WheelButton.SELECT else sectorButton(start)

                    var lastAngle = angleOf(start)
                    var accumulated = 0f
                    var travelled = 0f
                    var scrolling = false
                    var scanned = false
                    var scanJob: Job? = null
                    if (button == WheelButton.MENU) {
                        // Holding Menu toggles the backlight on the 1G.
                        scanJob =
                            scope.launch {
                                delay(600)
                                scanned = true
                                controller.toggleBacklight()
                            }
                    } else if (button == WheelButton.PREV || button == WheelButton.NEXT) {
                        scanJob =
                            scope.launch {
                                delay(550)
                                while (true) {
                                    scanned = true
                                    controller.onScan(forward = button == WheelButton.NEXT)
                                    delay(220)
                                }
                            }
                    }
                    var pressed = true
                    while (pressed) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            pressed = false
                            break
                        }
                        val p = change.position - c
                        val dist = hypot(p.x, p.y)
                        travelled += change.positionChange().getDistance()
                        if (inCenter && !scrolling) continue
                        if (dist < r * 0.15f) continue
                        val angle = angleOf(p)
                        var delta = angle - lastAngle
                        if (delta > 180f) delta -= 360f
                        if (delta < -180f) delta += 360f
                        lastAngle = angle
                        if (!scrolling && travelled > r * 0.12f) {
                            scrolling = true
                            scanJob?.cancel()
                        }
                        if (scrolling) {
                            accumulated += delta
                            rotation += delta
                            while (accumulated >= DEG_PER_TICK) {
                                accumulated -= DEG_PER_TICK
                                controller.onWheel(1)
                            }
                            while (accumulated <= -DEG_PER_TICK) {
                                accumulated += DEG_PER_TICK
                                controller.onWheel(-1)
                            }
                        }
                        change.consume()
                    }
                    scanJob?.cancel()
                    if (!scrolling && !scanned) {
                        controller.onButton(button)
                    }
                }
            },
    ) {
        drawWheel(rotation)
    }
}

/** Screen angle in degrees, clockwise from 12 o'clock. */
private fun angleOf(p: Offset): Float {
    val a = (atan2(p.x, -p.y) * 180f / PI).toFloat()
    return if (a < 0) a + 360f else a
}

private fun sectorButton(p: Offset): WheelButton {
    val a = angleOf(p)
    return when {
        a >= 315f || a < 45f -> WheelButton.MENU
        a < 135f -> WheelButton.NEXT
        a < 225f -> WheelButton.PLAY
        else -> WheelButton.PREV
    }
}

private fun DrawScope.drawWheel(rotation: Float) {
    val r = size.minDimension / 2f
    val c = center
    val wheelR = r * WHEEL_FRACTION
    val centerR = r * CENTER_FRACTION

    // Outer button ring: soft white plastic with a darker lower-right edge.
    drawCircle(Color(0x1F000000), radius = r + 3f, center = c.copy(y = c.y + 4f))
    drawCircle(
        Brush.radialGradient(
            listOf(Color(0xFFFDFDFD), Plastic, Color(0xFFE2E2E2)),
            center = Offset(c.x - r * 0.3f, c.y - r * 0.4f),
            radius = r * 1.7f,
        ),
        radius = r,
        center = c,
    )
    drawCircle(Color(0x61878787), radius = r, center = c, style = Stroke(2f))

    // Diagonal dividers between the four buttons.
    for (deg in floatArrayOf(45f, 135f, 225f, 315f)) {
        rotate(deg, c) {
            drawLine(Color(0xFF888888), Offset(c.x, c.y - r), Offset(c.x, c.y - wheelR), strokeWidth = 2f)
        }
    }

    val labelR = (r + wheelR) / 2f
    val glyph = r * 0.05f
    drawMenuLabel(Offset(c.x, c.y - labelR), r * 0.11f)
    drawSkip(Offset(c.x + labelR, c.y), glyph, forward = true)
    drawSkip(Offset(c.x - labelR, c.y), glyph, forward = false)
    drawPlayPause(Offset(c.x, c.y + labelR), glyph)

    // Scroll wheel with its grey rim; faint moulding marks turn with it.
    drawCircle(
        Brush.radialGradient(
            listOf(Color(0xFFEAEAEA), Color(0xFFF6F6F6)),
            center = Offset(c.x + wheelR * 1.3f, c.y - wheelR * 2f),
            radius = wheelR * 3.2f,
        ),
        radius = wheelR,
        center = c,
    )
    rotate(rotation, c) {
        for (i in 0 until 36) {
            rotate(i * 10f, c) {
                drawLine(
                    Color(0x08000000),
                    Offset(c.x, c.y - wheelR * 0.97f),
                    Offset(c.x, c.y - wheelR * 0.55f),
                    strokeWidth = 1.5f,
                )
            }
        }
    }
    drawCircle(Color(0xFF7E7E7E), radius = wheelR, center = c, style = Stroke(2.5f))

    // Select button.
    drawCircle(Color(0x33000000), radius = centerR + 2f, center = c.copy(y = c.y + 1.5f))
    drawCircle(
        Brush.radialGradient(
            listOf(Color(0xFFFFFFFF), Color(0xFFF2F2F2), Color(0xFFDCDCDC)),
            center = Offset(c.x - centerR * 0.25f, c.y - centerR * 0.45f),
            radius = centerR * 1.5f,
        ),
        radius = centerR,
        center = c,
    )
    drawCircle(Color(0x55909090), radius = centerR, center = c, style = Stroke(1.5f))
}

private fun DrawScope.drawMenuLabel(at: Offset, textSize: Float) {
    val paint =
        android.graphics.Paint().apply {
            isAntiAlias = true
            color = android.graphics.Color.rgb(0x89, 0x89, 0x89)
            this.textSize = textSize
            textAlign = android.graphics.Paint.Align.CENTER
            typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD)
        }
    drawContext.canvas.nativeCanvas.drawText("menu", at.x, at.y + textSize * 0.36f, paint)
}

private fun DrawScope.triangle(left: Float, top: Float, w: Float, h: Float, pointRight: Boolean) {
    val p = Path()
    if (pointRight) {
        p.moveTo(left, top)
        p.lineTo(left + w, top + h / 2)
        p.lineTo(left, top + h)
    } else {
        p.moveTo(left + w, top)
        p.lineTo(left, top + h / 2)
        p.lineTo(left + w, top + h)
    }
    p.close()
    drawPath(p, Label)
}

private fun DrawScope.drawSkip(at: Offset, s: Float, forward: Boolean) {
    val h = s * 1.6f
    val w = s * 1.1f
    val bar = s * 0.28f
    val total = w * 2 + bar
    val left = at.x - total / 2
    val top = at.y - h / 2
    if (forward) {
        triangle(left, top, w, h, true)
        triangle(left + w, top, w, h, true)
        drawRect(Label, Offset(left + 2 * w, top), Size(bar, h))
    } else {
        drawRect(Label, Offset(left, top), Size(bar, h))
        triangle(left + bar, top, w, h, false)
        triangle(left + bar + w, top, w, h, false)
    }
}

private fun DrawScope.drawPlayPause(at: Offset, s: Float) {
    val h = s * 1.6f
    val w = s * 1.2f
    val bar = s * 0.32f
    val gap = s * 0.35f
    val total = w + gap + bar * 2 + bar * 0.8f
    val left = at.x - total / 2
    val top = at.y - h / 2
    triangle(left, top, w, h, true)
    val bx = left + w + gap
    drawRect(Label, Offset(bx, top), Size(bar, h))
    drawRect(Label, Offset(bx + bar * 1.8f, top), Size(bar, h))
}
