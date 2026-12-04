package `in`.odograph.tracker.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import `in`.odograph.tracker.ui.theme.Palette
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.sin
import kotlin.random.Random

/**
 * The charge as a battery: ten cells filled to the level, with ions drifting through the charge.
 *
 * The driver asked for it on 1 Nov 2026, against the capsule it replaces, which read as an on/off
 * switch rather than a battery: a body with a terminal, cells like the car's own display, and the
 * movement of the Horizon face's battery. The ions move as fast as the battery is being used
 * ([ionPace]): barely parked, a drift in town, brisk on the highway, and the other way, into the
 * cells, while a charger fills them. While charging, the cell being filled pulses and a bolt sits
 * across the body. The fill and its colour are the charge; the ions and the pulse are
 * decoration, and still when [LocalAmbientMotion] is off.
 */
@Composable
fun CellBattery(
    socPercent: Double,
    charging: Boolean,
    color: Color,
    palette: Palette,
    width: Dp,
    modifier: Modifier = Modifier,
    /** How fast the ions cross, crossings per second; negative flows into the battery. See [ionPace]. */
    pace: Float = ION_PACE_MIN
) {
    val fill by animateFloatAsState(
        targetValue = (socPercent / 100.0).coerceIn(0.0, 1.0).toFloat(),
        animationSpec = tween(FILL_MS),
        label = "cellFill"
    )
    val ions = remember {
        val r = Random(11)
        List(ION_COUNT) { CellIon(y = r.nextFloat(), phase0 = r.nextFloat(), speed = 0.6f + r.nextFloat() * 0.7f, radius = 0.07f + r.nextFloat() * 0.06f) }
    }
    val moving = LocalAmbientMotion.current
    // How far the ions have travelled, in battery-widths: accumulated frame by frame at the pace of
    // the moment, so a change of pace changes the speed without making any ion jump.
    var travel by remember { mutableDoubleStateOf(STILL_PHASE.toDouble()) }
    val paceNow by rememberUpdatedState(pace)
    if (moving) {
        LaunchedEffect(Unit) {
            var last = withFrameNanos { it }
            while (true) {
                withFrameNanos { now ->
                    travel += paceNow * (now - last) / 1e9
                    last = now
                }
            }
        }
    }
    val pulse = if (moving && charging) {
        val t = rememberInfiniteTransition(label = "cellPulse")
        t.animateFloat(
            initialValue = 0.15f, targetValue = 0.85f,
            animationSpec = infiniteRepeatable(tween(PULSE_MS), RepeatMode.Reverse),
            label = "cellPulseAlpha"
        ).value
    } else STILL_PULSE
    val bolt = if (palette.glow > 0f) Color.White else palette.numeral

    Canvas(modifier.width(width).height(width * BATTERY_ASPECT)) {
        val nub = size.width * NUB_SHARE
        val bodyW = size.width - nub - 1.dp.toPx()
        val h = size.height
        val corner = CornerRadius(h * 0.2f)
        drawRoundRect(palette.trackSoft, size = Size(bodyW, h), cornerRadius = corner)
        drawRoundRect(palette.label, size = Size(bodyW, h), cornerRadius = corner, style = Stroke(1.5.dp.toPx()))
        drawRoundRect(
            palette.label, topLeft = Offset(bodyW + 1.dp.toPx(), h * 0.3f), size = Size(nub, h * 0.4f),
            cornerRadius = CornerRadius(nub * 0.4f)
        )

        val pad = h * 0.13f
        val gap = bodyW * 0.016f
        val cellW = (bodyW - 2 * pad - (CELLS - 1) * gap) / CELLS
        val cellH = h - 2 * pad
        val cellCorner = CornerRadius(cellH * 0.12f)
        val level = fill * CELLS
        for (i in 0 until CELLS) {
            val x = pad + i * (cellW + gap)
            drawRoundRect(palette.track, topLeft = Offset(x, pad), size = Size(cellW, cellH), cornerRadius = cellCorner)
            val lit = (level - i).coerceIn(0f, 1f)
            if (lit > 0f) {
                drawRoundRect(color, topLeft = Offset(x, pad), size = Size(cellW * lit, cellH), cornerRadius = cellCorner)
            }
            // The cell being filled, while a charger is filling it.
            if (charging && i == floor(level).toInt()) {
                drawRoundRect(
                    color.copy(alpha = pulse), topLeft = Offset(x, pad), size = Size(cellW, cellH),
                    cornerRadius = cellCorner
                )
            }
        }

        // Ions drifting along through the charge, faded in and out so none pops.
        val litW = (bodyW - 2 * pad) * fill
        clipRect(left = pad, top = pad, right = pad + litW, bottom = pad + cellH) {
            ions.forEach { ion ->
                val along = ((ion.phase0 + travel * ion.speed) % 1.0 + 1.0).toFloat() % 1f
                val alpha = sin(along * PI).toFloat().coerceIn(0f, 1f) * ION_ALPHA
                if (alpha > 0.01f) {
                    val r = cellH * ion.radius
                    drawCircle(
                        Color.White.copy(alpha = alpha), r,
                        Offset(pad + along * litW, pad + r + ion.y * (cellH - 2 * r))
                    )
                }
            }
        }

        if (charging) {
            val cx = bodyW / 2
            val path = Path().apply {
                moveTo(cx + h * 0.08f, h * 0.12f)
                lineTo(cx - h * 0.22f, h * 0.56f)
                lineTo(cx - h * 0.01f, h * 0.56f)
                lineTo(cx - h * 0.1f, h * 0.88f)
                lineTo(cx + h * 0.22f, h * 0.42f)
                lineTo(cx + h * 0.01f, h * 0.42f)
                close()
            }
            drawPath(path, bolt.copy(alpha = 0.92f))
        }
    }
}

/** One ion: its height in the cells, its offset in the loop, how fast it travels, its size. */
private class CellIon(val y: Float, val phase0: Float, val speed: Float, val radius: Float)

/** Height to width: a battery lying on its side. */
const val BATTERY_ASPECT = 0.25f

private const val CELLS = 10
private const val NUB_SHARE = 0.035f
private const val ION_COUNT = 9
private const val ION_ALPHA = 0.5f
private const val PULSE_MS = 800
private const val FILL_MS = 900

/** Where a still frame catches the loop: mid-drift, so a screenshot shows what the motion is. */
private const val STILL_PHASE = 0.37f
private const val STILL_PULSE = 0.5f
