package `in`.odograph.tracker.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import `in`.odograph.tracker.core.LiveCharge
import `in`.odograph.tracker.ui.theme.Palette
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** A length of time the way a charge is talked about: "52 min", "1 h 05 min". */
fun durationText(minutes: Int): String =
    if (minutes < 60) "$minutes min" else "%d h %02d min".format(minutes / 60, minutes % 60)

private fun clock(t: Long, zone: TimeZone): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).apply { timeZone = zone }.format(Date(t))

/** When the charge finishes, as a time of day. */
fun liveChargeEndText(v: LiveCharge.View, zone: TimeZone): String =
    v.endsAt?.let { "ends ≈ ${clock(it, zone)}" } ?: "end not known yet"

/** How long is left, flagged when it is this app's projection rather than the car's own figure. */
fun liveChargeLeftText(v: LiveCharge.View): String {
    val left = v.minutesLeft ?: return "—"
    return "${durationText(left)} left" + if (v.endFromCar) "" else " · estimate"
}

/** The kind of charge and what the charger is pushing, under the speed. */
fun liveChargeSpeedCaption(v: LiveCharge.View): String = buildString {
    append(if (v.fast) "FAST" else "SLOW")
    if (v.voltage != null && v.current != null) {
        append(" · %.0f V × %.0f A".format(v.voltage, v.current))
    }
}

/**
 * The reading's time, once it is old enough to matter.
 *
 * After the box has been off the figures on screen are the last ones it saw. They are still
 * right — they are just not now — and a panel that drew them without a time would be passing off
 * a snapshot as live. Null while the reading is fresh, so a live charge carries no caption.
 */
fun liveChargeAsOfText(v: LiveCharge.View, zone: TimeZone): String? =
    if (v.stale) "as of ${clock(v.asOf, zone)} · waiting for the car" else null

/**
 * The charge in progress: where it started, where it is, when it ends and what it is costing.
 *
 * A journey rather than a gauge. The one question at a charger is "how long, and how much", so
 * the bar runs from the plug-in to the projected finish with now marked on it, and the four
 * figures that answer the question sit directly under it in one row. Everything else is
 * reference and is set small. The chart and the reference line give way first on a cramped
 * viewport, because the figures above them are the ones the screen exists for.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LiveChargePanel(
    v: LiveCharge.View,
    zone: TimeZone,
    palette: Palette,
    m: Metrics,
    onPrice: () -> Unit,
    onHistory: () -> Unit
) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = m.pad, vertical = m.gap / 2),
        verticalArrangement = Arrangement.spacedBy(m.gap / 2)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "CHARGING NOW",
                color = palette.label,
                fontSize = m.label,
                letterSpacing = 2.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1
            )
            liveChargeAsOfText(v, zone)?.let {
                Text(
                    text = "  ·  $it",
                    color = palette.caution,
                    fontSize = m.label,
                    maxLines = 1,
                    modifier = Modifier.weight(1f, fill = false)
                )
            }
            Spacer(Modifier.weight(1f))
            Chip("HISTORY", false, palette, m, onClick = onHistory)
        }

        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Text(
                text = "%.0f%%".format(v.soc),
                color = palette.good,
                fontSize = if (m.veryCompact) m.stat else m.hero,
                fontWeight = FontWeight.Bold,
                maxLines = 1
            )
            Column(Modifier.padding(start = m.gap * 1.5f, bottom = m.gap / 4)) {
                Text(
                    text = v.powerKw?.let { "%.1f kW".format(it) } ?: "— kW",
                    color = palette.accent,
                    fontSize = m.stat,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
                Text(
                    text = liveChargeSpeedCaption(v),
                    color = palette.label,
                    fontSize = m.label,
                    letterSpacing = 1.2.sp,
                    maxLines = 1
                )
            }
            Spacer(Modifier.weight(1f))
            Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(bottom = m.gap / 4)) {
                Text(
                    text = liveChargeEndText(v, zone),
                    color = palette.numeral,
                    fontSize = m.read,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
                Text(
                    text = liveChargeLeftText(v),
                    color = palette.label,
                    fontSize = m.label,
                    maxLines = 1
                )
            }
        }

        JourneyBar(v, zone, palette, m)

        val elapsedMin = ((v.asOf - v.startedAt) / 60_000L).toInt().coerceAtLeast(0)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(m.gap / 2)) {
            Tile(palette, m, Modifier.weight(1f)) {
                Stat(v.minutesLeft?.let { durationText(it) } ?: "—", "TIME LEFT", palette, m, size = m.stat)
            }
            Tile(palette, m, Modifier.weight(1f)) {
                Stat("%.1f kWh".format(v.addedKwh), "ADDED · ${durationText(elapsedMin)}", palette, m, size = m.stat)
            }
            Tile(palette, m, Modifier.weight(1f).clickable(onClick = onPrice)) {
                Stat("₹%,.0f".format(v.costSoFarInr), "COST SO FAR", palette, m, size = m.stat)
            }
            Tile(palette, m, Modifier.weight(1f).clickable(onClick = onPrice)) {
                Stat(
                    v.costAtFullInr?.let { "≈ ₹%,.0f".format(it) } ?: "—",
                    "AT 100%% · ₹%.1f/kWh".format(v.ratePerKwhInr) + if (v.rateEntered) "" else " DEFAULT",
                    palette, m, size = m.stat
                )
            }
        }

        if (!m.veryCompact) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(m.gap * 1.5f)) {
                SmallStat("${clock(v.startedAt, zone)} · ${v.startSoc?.let { "%.0f%%".format(it) } ?: "—"}", "STARTED", palette, m)
                v.peakKw?.let { SmallStat("%.1f kW".format(it), "PEAK", palette, m) }
                v.averageKw?.let { SmallStat("%.0f kW".format(it), "AVERAGE", palette, m) }
                v.carRangeKm?.let { SmallStat("%.0f km".format(it), "CAR RANGE", palette, m) }
                v.rangeKmPerHour?.let { SmallStat("+%.0f km/h".format(it), "RANGE GAIN", palette, m) }
                if (!v.rateEntered) SmallStat("tap ₹", "SET THE PRICE", palette, m, onClick = onPrice)
            }
            Box(Modifier.fillMaxWidth().weight(1f)) {
                ChargeChart(v, palette, Modifier.fillMaxSize())
                Row(
                    Modifier.padding(horizontal = m.gap / 2, vertical = m.gap / 3),
                    horizontalArrangement = Arrangement.spacedBy(m.gap)
                ) {
                    Text("— CHARGE %", color = palette.good, fontSize = m.label, letterSpacing = 1.2.sp, maxLines = 1)
                    Text("— SPEED kW", color = palette.accent, fontSize = m.label, letterSpacing = 1.2.sp, maxLines = 1)
                    if (v.gaps.isNotEmpty()) {
                        Text("▮ NO DATA", color = palette.label, fontSize = m.label, letterSpacing = 1.2.sp, maxLines = 1)
                    }
                }
            }
        }
    }
}

/** From the plug-in to full, with the stretch this charge has added lit and the rest still to come. */
@Composable
private fun JourneyBar(v: LiveCharge.View, zone: TimeZone, palette: Palette, m: Metrics) {
    val start = (v.startSoc ?: v.soc).coerceIn(0.0, 100.0).toFloat()
    val now = v.soc.coerceIn(start.toDouble(), 100.0).toFloat()
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().height(m.gap * 1.2f)
                .clip(RoundedCornerShape(50))
                .background(palette.track)
        ) {
            if (start > 0f) Box(Modifier.weight(start).fillMaxHeight().background(palette.trackSoft))
            if (now > start) Box(Modifier.weight(now - start).fillMaxHeight().background(palette.good))
            if (now < 100f) Spacer(Modifier.weight(100f - now))
        }
        Row(Modifier.fillMaxWidth().padding(top = m.gap / 4)) {
            Text(
                text = "${clock(v.startedAt, zone)} · %.0f%%".format(start),
                color = palette.label, fontSize = m.label, maxLines = 1
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = "now %.0f%%".format(v.soc),
                color = palette.good, fontSize = m.label, maxLines = 1
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = "100%" + (v.endsAt?.let { " · ≈ ${clock(it, zone)}" } ?: ""),
                color = palette.label, fontSize = m.label, maxLines = 1
            )
        }
    }
}

@Composable
private fun Tile(palette: Palette, m: Metrics, modifier: Modifier, content: @Composable () -> Unit) {
    Box(
        modifier
            .clip(RoundedCornerShape(6.dp))
            .background(palette.trackSoft)
            .padding(horizontal = m.gap / 2, vertical = m.gap / 3)
    ) { content() }
}

/**
 * Charging speed and charge level across the session.
 *
 * Time runs from the plug-in to the projected finish, so the unfinished part of the chart is the
 * part still to come. Stretches with no readings are shaded rather than joined across: the box
 * was off, and a line drawn through them would be a guess drawn to look like a measurement. The
 * level is dashed from now to full at the projected end, which is exactly what it is — a guess.
 */
@Composable
private fun ChargeChart(v: LiveCharge.View, palette: Palette, modifier: Modifier) {
    Canvas(modifier.clip(RoundedCornerShape(6.dp)).background(palette.trackSoft)) {
        val t0 = v.startedAt
        val t1 = maxOf(v.endsAt ?: v.asOf, v.asOf + 60_000L)
        val span = (t1 - t0).toFloat()
        fun x(t: Long) = (t - t0) / span * size.width
        val pad = 4.dp.toPx()
        fun ySoc(soc: Double) = pad + (size.height - 2 * pad) * (1f - (soc / 100.0).toFloat())
        val maxKw = ((v.points.mapNotNull { it.powerKw }.maxOrNull() ?: 0.0).coerceAtLeast(10.0) * 1.15)
        fun yKw(kw: Double) = pad + (size.height - 2 * pad) * (1f - (kw / maxKw).toFloat())

        v.gaps.forEach { g ->
            drawRect(
                color = palette.track,
                topLeft = Offset(x(g.from), 0f),
                size = Size(x(g.to) - x(g.from), size.height)
            )
        }

        // The level, from the plug-in through every reading.
        val socPath = Path()
        socPath.moveTo(x(t0), ySoc(v.startSoc ?: v.points.firstOrNull()?.socPercent ?: v.soc))
        v.points.forEach { socPath.lineTo(x(it.t), ySoc(it.socPercent)) }
        drawPath(socPath, color = palette.good, style = Stroke(width = 2.dp.toPx()))
        v.endsAt?.takeIf { it > v.asOf && v.soc < 100.0 }?.let { end ->
            drawLine(
                color = palette.good.copy(alpha = 0.5f),
                start = Offset(x(v.asOf), ySoc(v.soc)),
                end = Offset(x(end), ySoc(100.0)),
                strokeWidth = 2.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))
            )
        }

        // Speed, broken wherever nothing was read: unknown is not flat.
        var previous: LiveCharge.Point? = null
        v.points.forEach { p ->
            val kw = p.powerKw
            val last = previous
            if (kw != null && last?.powerKw != null && p.t - last.t <= LiveCharge.GAP_MS) {
                drawLine(
                    color = palette.accent,
                    start = Offset(x(last.t), yKw(last.powerKw)),
                    end = Offset(x(p.t), yKw(kw)),
                    strokeWidth = 2.5.dp.toPx()
                )
            }
            if (kw != null) drawCircle(palette.accent, radius = 2.5.dp.toPx(), center = Offset(x(p.t), yKw(kw)))
            previous = p
        }

        drawLine(
            color = palette.numeral.copy(alpha = 0.5f),
            start = Offset(x(v.asOf), 0f),
            end = Offset(x(v.asOf), size.height),
            strokeWidth = 1.dp.toPx()
        )
    }
}
