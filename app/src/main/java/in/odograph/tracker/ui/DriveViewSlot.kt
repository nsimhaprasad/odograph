package `in`.odograph.tracker.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import `in`.odograph.tracker.ui.theme.Palette
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * The dial's place, shared with this drive's usage and its charge heading for the reserve.
 *
 * Asked for on 1 Nov 2026: three views behind dots that turn by themselves, which the driver can
 * swipe or tap on, and which carry on turning afterwards. A swipe or a tap gives the view it lands
 * on a full turn before the next. Only views with something to show are in the turn (see
 * [driveViews]), so until the drive has given them a line this is the dial alone, as it was.
 *
 * The turning is [LocalAmbientMotion]'s, like the battery's ions: the app turns it on, and a
 * screen rendered on its own stays on the dial.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DriveViewSlot(
    dial: RangeDial,
    usage: UsageView?,
    charge: ChargeView?,
    radiusHeroes: Float,
    stateColor: Color,
    palette: Palette,
    m: Metrics
) {
    val views = driveViews(usage, charge)
    if (views.size == 1) {
        RangeDialGauge(dial, radiusHeroes, palette, m)
        return
    }
    val hero = with(LocalDensity.current) { m.hero.toDp() }
    val radius = hero * radiusHeroes
    val stroke = radius * DIAL_STROKE_RADII
    val width = radius * 2 + stroke
    // The dial's own height and its 0 / BEST line, so the slot holds still as the views turn.
    val height = radius + stroke + with(LocalDensity.current) { m.label.toDp() } * 1.6f

    val pager = rememberPagerState { views.size }
    val scope = rememberCoroutineScope()
    val next = { (pager.currentPage + 1) % views.size }
    if (LocalAmbientMotion.current) {
        LaunchedEffect(pager.currentPage, pager.isScrollInProgress, views.size) {
            if (pager.isScrollInProgress) return@LaunchedEffect
            delay(VIEW_TURN_MS)
            pager.animateScrollToPage(next())
        }
    }

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        HorizontalPager(
            state = pager,
            modifier = Modifier
                .width(width)
                .height(height)
                .testTag(DRIVE_VIEWS_TAG)
                .clickable { scope.launch { pager.animateScrollToPage(next()) } }
        ) { page ->
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                when (views.getOrNull(page)) {
                    DriveView.USAGE -> usage?.let { UsageChart(it, palette, m) }
                    DriveView.CHARGE -> charge?.let { ChargeChart(it, stateColor, palette, m) }
                    else -> RangeDialGauge(dial, radiusHeroes, palette, m)
                }
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(m.gap / 2),
            modifier = Modifier.height(m.gap)
        ) {
            views.indices.forEach { i ->
                Box(
                    Modifier
                        .align(Alignment.CenterVertically)
                        .size(DOT_DP.dp)
                        .background(if (i == pager.currentPage) palette.numeral else palette.label, CircleShape)
                )
            }
        }
    }
}

/** How long each view shows before the next turns in, milliseconds. */
const val VIEW_TURN_MS = 10_000L

/** What a test finds the turning slot by. */
const val DRIVE_VIEWS_TAG = "driveViews"

private const val DOT_DP = 6

/**
 * How fast the battery is going: this drive, every five kilometres, as the car's own counter
 * measured it, over a dashed line of what each stretch's speed usually costs. A point above the
 * line is a heavier stretch than usual; the heading is the last fifteen kilometres together.
 */
@Composable
private fun UsageChart(v: UsageView, palette: Palette, m: Metrics) {
    val (verdict, tone) = when {
        v.vsUsualPct >= USUAL_BAND_PCT -> "+${v.vsUsualPct}% on usual" to palette.caution
        v.vsUsualPct <= -USUAL_BAND_PCT -> "−${-v.vsUsualPct}% on usual" to palette.good
        else -> "as usual" to palette.dim
    }
    ChartFrame(
        title = "USING NOW  ·  PER 5 KM",
        palette = palette,
        m = m,
        endKm = v.points.last().atKm,
        heading = {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    "%.1f".format(v.nowKwhPer100Km), color = palette.numeral, fontSize = m.stat,
                    lineHeight = m.stat * 1.05f, fontWeight = FontWeight.Bold, maxLines = 1
                )
                Text(" kWh/100 km", color = palette.dim, fontSize = m.label * 1.1f, maxLines = 1)
                Spacer(Modifier.weight(1f))
                Text(verdict, color = tone, fontSize = m.label * 1.1f, fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
        }
    ) {
        val values = v.points.flatMap { listOf(it.kwhPer100Km, it.usualKwhPer100Km) }
        val lo = floor(values.min() - 1.0)
        val hi = ceil(values.max() + 1.0)
        val span = v.points.last().atKm
        Canvas(Modifier.fillMaxSize()) {
            fun x(km: Double) = (km / span).toFloat() * size.width
            fun y(kwh: Double) = size.height - ((kwh - lo) / (hi - lo)).toFloat() * size.height
            listOf(0f, 0.5f, 1f).forEach { f ->
                drawLine(palette.track, Offset(0f, size.height * f), Offset(size.width, size.height * f), 1.dp.toPx())
            }
            // From the start of the drive, so the first stretch is a line rather than a lone dot.
            val first = v.points.first()
            val usual = Path().apply {
                moveTo(0f, y(first.usualKwhPer100Km))
                v.points.forEach { lineTo(x(it.atKm), y(it.usualKwhPer100Km)) }
            }
            drawPath(
                usual, palette.label,
                style = Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f)))
            )
            val line = Path().apply {
                moveTo(0f, y(first.kwhPer100Km))
                v.points.forEach { lineTo(x(it.atKm), y(it.kwhPer100Km)) }
            }
            val area = Path().apply {
                addPath(line)
                lineTo(size.width, size.height)
                lineTo(0f, size.height)
                close()
            }
            drawPath(area, palette.numeral.copy(alpha = 0.06f))
            drawPath(line, palette.numeral.copy(alpha = 0.85f), style = Stroke(2.5.dp.toPx()))
            v.points.forEach {
                val c = when {
                    it.kwhPer100Km > it.usualKwhPer100Km * (1 + USUAL_BAND_PCT / 100.0) -> palette.caution
                    it.kwhPer100Km < it.usualKwhPer100Km * (1 - USUAL_BAND_PCT / 100.0) -> palette.good
                    else -> palette.numeral
                }
                drawCircle(c, 3.5.dp.toPx(), Offset(x(it.atKm), y(it.kwhPer100Km)))
            }
        }
    }
}

/** Within this many percent of usual, a stretch is usual: the counter is not that precise. */
private const val USUAL_BAND_PCT = 3

/**
 * The charge across this drive, then dotted on at the dial's range to the reserve: where the
 * battery reaches ten percent, and how far that is from here.
 */
@Composable
private fun ChargeChart(v: ChargeView, stateColor: Color, palette: Palette, m: Metrics) {
    val axisKm = ceil(v.reserveAtKm / AXIS_STEP_KM) * AXIS_STEP_KM
    ChartFrame(
        title = "CHARGE ON THIS DRIVE",
        palette = palette,
        m = m,
        endKm = axisKm,
        heading = {
            Column {
                Text(
                    "${RESERVE_PERCENT.roundToInt()}% at ${v.reserveAtKm.roundToInt()} km",
                    color = palette.numeral, fontSize = m.stat * 0.8f, lineHeight = m.stat * 0.85f,
                    fontWeight = FontWeight.Bold, maxLines = 1
                )
                Text(
                    "${v.kmToReserve.roundToInt()} km from here, at this speed",
                    color = palette.dim, fontSize = m.label * 1.1f, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
        }
    ) {
        Canvas(Modifier.fillMaxSize()) {
            fun x(km: Double) = (km / axisKm).toFloat() * size.width
            fun y(soc: Double) = size.height - (soc / 100.0).toFloat() * size.height
            listOf(0.0, 50.0, 100.0).forEach { p ->
                drawLine(palette.track, Offset(0f, y(p)), Offset(size.width, y(p)), 1.dp.toPx())
            }
            drawLine(
                palette.warn.copy(alpha = 0.8f), Offset(0f, y(RESERVE_PERCENT)), Offset(size.width, y(RESERVE_PERCENT)),
                1.2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f))
            )
            val trace = Path().apply {
                moveTo(x(v.points.first().km), y(v.points.first().socPercent))
                v.points.drop(1).forEach { lineTo(x(it.km), y(it.socPercent)) }
            }
            drawPath(trace, stateColor, style = Stroke(3.dp.toPx()))
            val now = Offset(x(v.nowKm), y(v.socNow))
            drawLine(
                stateColor, now, Offset(x(v.reserveAtKm), y(RESERVE_PERCENT)), 2.5.dp.toPx(),
                cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(2f, 14f))
            )
            drawCircle(palette.warn, 4.dp.toPx(), Offset(x(v.reserveAtKm), y(RESERVE_PERCENT)))
            drawCircle(palette.numeral, 5.dp.toPx(), now)
        }
    }
}

/** The kilometre axis ends on a round number past the reserve. */
private const val AXIS_STEP_KM = 50.0

/** A view's frame: its name, its heading, the chart, and the kilometres along the bottom. */
@Composable
private fun ChartFrame(
    title: String,
    palette: Palette,
    m: Metrics,
    endKm: Double,
    heading: @Composable () -> Unit,
    chart: @Composable () -> Unit
) {
    Column(Modifier.fillMaxSize()) {
        Text(title, color = palette.label, fontSize = m.label, letterSpacing = 1.4.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        heading()
        Box(Modifier.fillMaxWidth().weight(1f).padding(vertical = m.gap / 3)) { chart() }
        Row(Modifier.fillMaxWidth()) {
            Text("0 km", color = palette.label, fontSize = m.label, maxLines = 1)
            Spacer(Modifier.weight(1f))
            Text("${endKm.roundToInt()} km", color = palette.label, fontSize = m.label, maxLines = 1)
        }
    }
}
