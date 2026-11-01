package `in`.odograph.tracker.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import `in`.odograph.tracker.record.TripRecorderService
import `in`.odograph.tracker.ui.gauge.Gauge
import `in`.odograph.tracker.ui.theme.Direction
import `in`.odograph.tracker.ui.theme.Palette
import `in`.odograph.tracker.ui.theme.Settings
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The window this draws into is not fixed. The box supports split screen with a divider the
 * driver can put anywhere, so the same 1920x1080 panel yields anything from 1291x726 dp down to
 * 1291x181 dp, or a narrow 645x726 dp column when split the other way.
 *
 * Scaling every dimension from the viewport keeps text and padding sane, but it cannot fix a
 * layout whose *structure* is wrong for the shape: a gauge beside a stats column is right at 2:1,
 * stranded either side of a void at 7:1, and worse than a vertical stack at 0.9:1. So the
 * arrangement branches on aspect ratio, and only the arrangement does — every size still comes
 * from the same metrics.
 *
 * What the arrangement does *not* decide is rank. A driving screen is read in glances of well
 * under a second, so the order of size is the order of urgency: speed, then how far the charge
 * still goes, then the trip, then everything else. The screen used to be sized the other way
 * about — trip distance was the largest number on the glass and remaining range was drawn at
 * label size, smaller than its own caption — which is a readable dashboard only when parked.
 */
@Composable
fun DriverScreen(
    live: TripRecorderService.LiveState,
    smoothedKmh: Float,
    direction: Direction,
    palette: Palette
) {
    // The Horizon face is a different instrument, not a different dial, so it owns its whole
    // screen rather than slotting into the gauge-plus-panels arrangement below.
    if (direction == Direction.HORIZON) {
        HorizonScreen(live, smoothedKmh, palette)
        return
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(palette.ground)) {
        val m = rememberMetrics(maxWidth, maxHeight)
        val aspect = maxWidth.value / maxHeight.value.coerceAtLeast(1f)
        // The strip does not get the whole panel in every arrangement, and sizing it as though it
        // did is how a row ends up one stat wider than the space it has to render in.
        val stripWidth = maxWidth.value * when {
            aspect < TALL_ASPECT -> 1f
            aspect > WIDE_ASPECT -> WIDE_STRIP_SHARE
            else -> BALANCED_COLUMN_SHARE
        }
        val secondary = secondaryStats(live).take(secondaryCapacity(m.spec, stripWidth))
        // The grid under the range, for the column and the ordinary arrangement. Values a step
        // down on a compact window, where a stat-sized number would not fit four to a row.
        val gridWidth = (maxWidth.value - 2 * m.spec.padDp) * if (aspect < TALL_ASPECT) 1f else BALANCED_COLUMN_SHARE
        val gridValueSp = if (m.compact) m.spec.readSp else m.spec.statSp
        val columns = gridColumns(m.spec, gridWidth, gridValueSp)
        val grid = gridSections(live, m.spec, columns)

        val gauge: @Composable (Modifier) -> Unit = { mod ->
            Gauge(
                speedKmh = smoothedKmh,
                hasFix = live.hasFix,
                direction = direction,
                palette = palette,
                modifier = mod,
                overLimit = live.overLimit
            )
        }

        when {
            aspect < TALL_ASPECT -> TallLayout(live, smoothedKmh, palette, m, grid, columns, gauge)
            aspect > WIDE_ASPECT -> WideLayout(live, smoothedKmh, palette, m, secondary, gauge)
            else -> BalancedLayout(
                live, smoothedKmh, palette, m, grid, columns, gauge,
                dialRadiusHeroes = if (maxHeight.value >= ROOMY_DIAL_MIN_HEIGHT_DP) DIAL_RADIUS_ROOMY
                else DIAL_RADIUS_COMPACT
            )
        }
    }
}

/** Below this the window is a column, and a gauge beside a stats block stops fitting. */
private const val TALL_ASPECT = 1.2f

/** Above this it is a band, and a two-column arrangement strands its halves either side of a void. */
private const val WIDE_ASPECT = 3.0f

/**
 * How a tall window is divided between the instrument and the readings.
 *
 * The dial gets a little more because it is the thing read at a glance, but not all the slack:
 * these are shares of the same column, so on the car's portrait screen the readings get half the
 * glass rather than whatever the gauge left over.
 */
private const val GAUGE_SHARE = 1.1f
private const val READINGS_SHARE = 1f

/** The stats column's share of the balanced arrangement, from the weights the Row is given. */
private const val BALANCED_COLUMN_SHARE = 1.15f / 2.15f

/** Roughly what the band has left once the gauge and the primary readings have taken their share. */
private const val WIDE_STRIP_SHARE = 0.55f

/** Narrow column: stack the instrument above the numbers rather than squeezing them side by side. */
@Composable
private fun TallLayout(
    live: TripRecorderService.LiveState,
    speedKmh: Float,
    palette: Palette,
    m: Metrics,
    grid: List<GridSection>,
    columns: Int,
    gauge: @Composable (Modifier) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(m.pad),
        verticalArrangement = Arrangement.SpaceEvenly,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Both halves are weighted, so neither can starve the other. Giving only the gauge a
        // weight handed it every pixel the readings did not take, which on the car's own portrait
        // screen left an enormous void — the dial is limited by width, so a box twice as tall as
        // it is wide is mostly empty — with the numbers crushed into the bottom fifth. Sharing the
        // height lets the readings spread into the room a tall screen actually has, and a weight
        // still yields when the window is short, which a fixed height does not.
        gauge(Modifier.fillMaxWidth().weight(GAUGE_SHARE))
        Column(
            modifier = Modifier.fillMaxWidth().weight(READINGS_SHARE),
            verticalArrangement = Arrangement.SpaceEvenly
        ) {
            RangePanel(
                live, speedKmh, palette, m, Modifier.fillMaxWidth(), DIAL_RADIUS_COMPACT, showPlan = !m.compact
            )
            ReadingsGrid(grid, columns, palette, m, Modifier.fillMaxWidth())
        }
    }
}

/** A thin band across the top or bottom of the screen: spread the numbers along the width. */
@Composable
private fun WideLayout(
    live: TripRecorderService.LiveState,
    speedKmh: Float,
    palette: Palette,
    m: Metrics,
    secondary: List<DriverStat>,
    gauge: @Composable (Modifier) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxSize().padding(m.pad),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(m.gap)
    ) {
        gauge(Modifier.fillMaxHeight().weight(0.9f))
        RangePanel(live, speedKmh, palette, m, Modifier.weight(1.8f).padding(end = m.gap), DIAL_RADIUS_COMPACT)
        Stat(formatKm(live.distanceM), "KM   DISTANCE", palette, m, size = m.stat,
            modifier = Modifier.weight(1f))
        Stat(formatHhMm(live.elapsedS), "H:MM   TIME", palette, m, size = m.stat,
            modifier = Modifier.weight(1f))
        live.odoKm?.let {
            Stat(
                odoValue(it), odoCaption(live.odoDriftKm), palette, m, size = m.stat,
                modifier = Modifier.weight(1.2f), contentColor = driftColor(live.odoDriftKm, palette)
            )
        }
        secondary.forEach {
            ReadStat(it, palette, m, Modifier.weight(1f))
        }
    }
}

/** The ordinary case: instrument on the left, the readings that matter stacked on the right. */
@Composable
private fun BalancedLayout(
    live: TripRecorderService.LiveState,
    speedKmh: Float,
    palette: Palette,
    m: Metrics,
    grid: List<GridSection>,
    columns: Int,
    gauge: @Composable (Modifier) -> Unit,
    dialRadiusHeroes: Float
) {
    Row(
        modifier = Modifier.fillMaxSize().padding(m.pad),
        verticalAlignment = Alignment.CenterVertically
    ) {
        gauge(Modifier.weight(1f).fillMaxHeight())
        Column(
            modifier = Modifier.weight(1.15f).fillMaxHeight(),
            verticalArrangement = Arrangement.Center
        ) {
            RangePanel(
                live, speedKmh, palette, m, Modifier.fillMaxWidth(), dialRadiusHeroes, showPlan = !m.compact
            )
            ReadingsGrid(grid, columns, palette, m, Modifier.fillMaxWidth().padding(top = m.gap))
        }
    }
}

/**
 * The readings under the range, on one grid: every number starts on one of [columns] lines, so
 * the rows read down as well as across. Each group has its name over a hairline, as approved on
 * 1 Nov 2026 (layout A); the smallest windows drop the names and keep the numbers.
 *
 * Fixed columns rather than a wrap. The wrap this replaced gave every reading its own natural
 * width, so no two rows began in the same place; a row short of readings now leaves its columns
 * empty instead of spreading out.
 */
@Composable
private fun ReadingsGrid(
    sections: List<GridSection>,
    columns: Int,
    palette: Palette,
    m: Metrics,
    modifier: Modifier = Modifier
) {
    if (sections.isEmpty()) return
    val valueSize = if (m.compact) m.read else m.stat
    val titled = !m.veryCompact
    Column(modifier.riseIn(70), verticalArrangement = Arrangement.spacedBy(m.gap / 2)) {
        sections.forEach { section ->
            if (titled) {
                Box(Modifier.fillMaxWidth().padding(top = m.gap / 3).height(1.dp).background(palette.track))
                Text(
                    text = section.title,
                    color = palette.dim,
                    fontSize = m.label,
                    letterSpacing = 2.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1
                )
            }
            section.stats.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(m.gap)) {
                    row.forEach { GridCell(it, valueSize, palette, m, Modifier.weight(1f)) }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

/** One reading on the grid: the number with its unit beside it, the caption under it. */
@Composable
private fun GridCell(stat: DriverStat, valueSize: TextUnit, palette: Palette, m: Metrics, modifier: Modifier) {
    val unitSize = (valueSize.value * GRID_UNIT_SHARE).coerceAtLeast(m.label.value).sp
    Column(modifier) {
        Text(
            text = buildAnnotatedString {
                append(stat.value)
                stat.unit?.let {
                    withStyle(SpanStyle(fontSize = unitSize, color = palette.dim, fontWeight = FontWeight.Medium)) {
                        append(" $it")
                    }
                }
            },
            color = if (stat.warn) palette.warn else palette.numeral,
            fontSize = valueSize,
            lineHeight = valueSize * 1.1f,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Clip
        )
        Text(
            text = stat.label,
            color = palette.label,
            fontSize = m.label,
            letterSpacing = 1.1.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** A unit beside its number, as a share of the number's size: present, never competing. */
private const val GRID_UNIT_SHARE = 0.45f

/**
 * One reference stat, at a size a driver can actually read.
 *
 * The value carries the page's numeral colour at the dedicated read step; the caption sits under
 * it, dimmer and smaller. The screen used to render both at label size in the same dim grey, so
 * "2.87 kWh" and the word "THIS RIDE" were typographically indistinguishable and neither was
 * legible at arm's length.
 */
@Composable
private fun ReadStat(
    stat: DriverStat,
    palette: Palette,
    m: Metrics,
    modifier: Modifier = Modifier
) {
    Column(modifier) {
        Text(
            text = stat.value,
            color = palette.numeral,
            fontSize = m.read,
            lineHeight = m.read * 1.1f,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Clip
        )
        Text(
            text = stat.label,
            color = palette.label,
            fontSize = m.label,
            letterSpacing = 1.1.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * Remaining range and state of charge — the one reading an EV driver actually plans around.
 *
 * Given the rank it deserves: the range is set at the same size as the speed's siblings and
 * coloured by how much charge is left, so the decision "do I stop now" is answerable from colour
 * alone before the number is even read. The battery fill and percentage ride beside it as the
 * supporting detail, and the car's own estimate appears in the caption only when it disagrees.
 *
 * Tapping anywhere in the panel asks the poller for a fresh telematics frame.
 */
@Composable
private fun RangePanel(
    live: TripRecorderService.LiveState,
    speedKmh: Float,
    palette: Palette,
    m: Metrics,
    modifier: Modifier = Modifier,
    dialRadiusHeroes: Float = DIAL_RADIUS_COMPACT,
    /** Whether there is room beside the battery for town, 80 and 100 on this charge. */
    showPlan: Boolean = false
) {
    val soc = live.batterySocPercent
    val ctx = LocalContext.current
    val capacity = remember { Settings(ctx).batteryCapacityKwh }
    val driving = live.tripId >= 0
    // Read against the needle's own smoothed speed, so the range moves with the speedometer.
    val dial = rangeDial(soc, speedKmh.toDouble(), driving, live.speedCurve, capacity, live.todayRangeFactor)
    val plan = if (showPlan) {
        planRows(soc, speedKmh.toDouble(), driving, live.speedCurve, capacity, live.todayRangeFactor)
    } else emptyList()
    val readout = rangeReadout(live.batteryRangeKm, live.mgBatteryRangeKm, live.rangeAtSpeedKmh)
    if (soc == null && readout == null) return
    // The ions cross the battery as fast as it is being used, from the speedometer, or filled.
    val pace = ionPace(
        batteryFlowKw(
            speedKmh.toDouble(), driving, live.speedCurve, live.batteryCharging == true,
            live.chargingPowerKw, live.todayRangeFactor
        )
    )

    val level = soc?.let { socLevel(it) } ?: SocLevel.HEALTHY
    val stateColor by animateColorAsState(
        targetValue = socColor(level, palette),
        animationSpec = tween(CHARGE_ANIMATION_MS),
        label = "socColor"
    )

    if (dial != null && soc != null) {
        Column(
            modifier = modifier
                .riseIn(0)
                .defaultMinSize(minHeight = MIN_TOUCH_TARGET_DP.dp)
                .clickable { TripRecorderService.requestTelematicsRefresh() }
                .semantics { contentDescription = dialDescription(dial, soc, live.batteryCharging) }
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(m.gap * 1.5f)
            ) {
                // Where there is room, the dial shares its place with this drive's usage and its
                // charge heading for the reserve, turning between them; elsewhere, the dial alone.
                if (showPlan) {
                    DriveViewSlot(
                        dial = dial,
                        usage = usageView(live.driveStretches, live.speedCurve),
                        charge = chargeView(live.driveTrace, soc, dial.km),
                        radiusHeroes = dialRadiusHeroes,
                        stateColor = stateColor,
                        palette = palette,
                        m = m
                    )
                } else {
                    RangeDialGauge(dial, dialRadiusHeroes, palette, m)
                }
                // Under the battery, beside the dial: town, 80 and 100 on this charge where there
                // is room, which says everything the tip would and more. Where there is not, the
                // tip, on a line only out of the green — a split-screen column has no height to
                // give a sentence that is not needed.
                Column(verticalArrangement = Arrangement.spacedBy(m.gap / 2)) {
                    ChargeMeter(soc, live.batteryCharging, stateColor, palette, m, pace)
                    if (plan.isNotEmpty()) PlanTable(plan, todayNote(live.todayRangeFactor), palette, m)
                    else dial.tip?.let {
                        Text(
                            text = it,
                            color = zoneColor(dial.zone, palette),
                            fontSize = m.body,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
        return
    }

    Row(
        modifier = modifier
            .riseIn(0)
            .defaultMinSize(minHeight = MIN_TOUCH_TARGET_DP.dp)
            .clickable { TripRecorderService.requestTelematicsRefresh() }
            .semantics { contentDescription = rangeDescription(soc, readout, live.batteryCharging) },
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(m.gap)
    ) {
        if (readout != null) {
            // Deliberately unweighted. Giving the range the row's spare width pinned the charge
            // meter to the far edge, so on the full 1291dp window the two halves of one reading —
            // how far it goes, and how much is left — sat five hundred pixels apart and stopped
            // reading as a pair.
            Stat(
                value = "${readout.km.roundToInt()}",
                label = rangeCaption(readout),
                palette = palette,
                m = m,
                size = m.hero,
                contentColor = stateColor
            )
        }
        if (soc != null) {
            ChargeMeter(soc, live.batteryCharging, stateColor, palette, m, pace)
        }
    }
}

/**
 * The range on a half-dial: the rim runs from nothing to the best this charge could do, coloured
 * by how much of that best each part of it is, and the needle sits at the speed being driven.
 *
 * The needle is a pointer across the rim rather than a spoke from the centre, so it never crosses
 * the number it is pointing about. It glides to each new reading as the charge meter's fill does,
 * which keeps an overtake from flicking it and still follows a change of speed within a second.
 */
@Composable
internal fun RangeDialGauge(dial: RangeDial, radiusHeroes: Float, palette: Palette, m: Metrics) {
    val hero = with(LocalDensity.current) { m.hero.toDp() }
    val radius = hero * radiusHeroes
    val stroke = radius * DIAL_STROKE_RADII
    val width = radius * 2 + stroke
    // Sized from the radius, so the number always clears the rim whatever size the layout asks for.
    val number = m.hero * (radiusHeroes * DIAL_NUMBER_RADII)
    val needle by animateFloatAsState(
        targetValue = dial.share.toFloat().coerceIn(0f, 1f),
        animationSpec = tween(CHARGE_ANIMATION_MS),
        label = "rangeNeedle"
    )
    val km by animateFloatAsState(
        targetValue = dial.km.toFloat(),
        animationSpec = tween(CHARGE_ANIMATION_MS),
        label = "rangeKm"
    )
    val colour = zoneColor(dial.zone, palette)

    Column(Modifier.width(width)) {
        Box(Modifier.width(width).height(radius + stroke / 2), contentAlignment = Alignment.BottomCenter) {
            Canvas(Modifier.matchParentSize()) {
                val s = stroke.toPx()
                val r = radius.toPx()
                val topLeft = Offset(s / 2, s / 2)
                val arc = Size(r * 2, r * 2)
                for (i in 0 until DIAL_SEGMENTS) {
                    val share = (i + 0.5f) / DIAL_SEGMENTS
                    // The lower half of the dial is faint: a range down there is the charge, not
                    // the driving, and painting it as loudly would make an ordinary low battery
                    // look like a warning about speed.
                    val tint = zoneColor(dialZone(share.toDouble()), palette)
                        .copy(alpha = if (share >= 0.5f) 0.9f else 0.22f)
                    drawArc(
                        color = tint,
                        startAngle = 180f + 180f * i / DIAL_SEGMENTS,
                        sweepAngle = 180f / DIAL_SEGMENTS + 0.4f,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arc,
                        style = Stroke(width = s)
                    )
                }
                val centre = Offset(s / 2 + r, s / 2 + r)
                val a = Math.toRadians(180.0 + 180.0 * needle)
                fun at(d: Float) = Offset(centre.x + d * cos(a).toFloat(), centre.y + d * sin(a).toFloat())
                drawLine(
                    color = palette.numeral,
                    start = at(r - s * 1.2f),
                    end = at(r + s * 0.6f),
                    strokeWidth = s * 0.42f,
                    cap = StrokeCap.Round
                )
            }
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(bottom = stroke / 4)
            ) {
                Text(
                    text = "${km.roundToInt()}",
                    color = colour,
                    fontSize = number,
                    lineHeight = number * 1.05f,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Clip
                )
                Text(
                    text = dial.label,
                    color = palette.label,
                    fontSize = m.label,
                    letterSpacing = 1.1.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        // Clear of the rim: at the best the needle lies flat along the dial's base.
        Row(Modifier.width(width).padding(top = stroke / 2)) {
            Text("0", color = palette.label, fontSize = m.label, maxLines = 1)
            Spacer(Modifier.weight(1f))
            Text(
                "BEST ${dial.bestKm.roundToInt()}",
                color = palette.label,
                fontSize = m.label,
                letterSpacing = 1.1.sp,
                maxLines = 1
            )
        }
    }
}

/**
 * The dial's radius, in multiples of the hero type size.
 *
 * Type is scaled from the shorter side and capped, so on a tall window — the box's own 726dp — the
 * readings leave height unused, and the dial takes it. Everywhere else (a split screen, a 360dp
 * strip) there is none to take: the dial is held to about the height of the plain number it
 * replaced, which is what keeps the full set of readings on the glass.
 */
private const val DIAL_RADIUS_ROOMY = 1.7f
private const val DIAL_RADIUS_COMPACT = 1.1f

/** A window at least this tall, dp, has the height for the roomy dial. */
private const val ROOMY_DIAL_MIN_HEIGHT_DP = 600f

/** The rim's thickness, as a share of the radius. */
internal const val DIAL_STROKE_RADII = 0.13f

/** The number inside the dial, as a share of the radius, so it clears the rim and the needle. */
private const val DIAL_NUMBER_RADII = 0.5f

/** Pieces the rim is painted in; enough that the colour bands read as smooth. */
private const val DIAL_SEGMENTS = 50

/** Zone to colour, from the palette's state tokens like [socColor]. */
internal fun zoneColor(zone: DialZone, palette: Palette): Color = when (zone) {
    DialZone.GOOD -> palette.good
    DialZone.CAUTION -> palette.caution
    DialZone.POOR -> palette.warn
}

/** What a screen reader announces for the dial. */
private fun dialDescription(dial: RangeDial, socPercent: Double, charging: Boolean?): String = buildString {
    append("Range ${dial.km.roundToInt()} kilometres, ")
    append(dial.label.removePrefix("KM ").lowercase()).append(". ")
    append("Best ${dial.bestKm.roundToInt()}. ")
    dial.tip?.let { append(it).append(". ") }
    append("Battery ${socPercent.roundToInt()} percent")
    if (charging == true) append(", charging")
    append(". Tap to refresh from the car.")
}

/**
 * The charge: its percentage, what it is doing, and the battery itself.
 *
 * The percentage leads, in the charge's colour, because it is the number read; the battery under
 * it is the same fact as a picture, in ten cells (see [CellBattery]).
 */
@Composable
private fun ChargeMeter(
    socPercent: Double,
    charging: Boolean?,
    stateColor: Color,
    palette: Palette,
    m: Metrics,
    pace: Float = ION_PACE_MIN
) {
    Column(verticalArrangement = Arrangement.spacedBy(m.gap / 3)) {
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(m.gap / 2)) {
            Text(
                text = "${socPercent.roundToInt()}%",
                color = stateColor,
                fontSize = m.stat,
                lineHeight = m.stat * 1.05f,
                fontWeight = FontWeight.Bold,
                maxLines = 1
            )
            Text(
                text = if (charging == true) "CHARGING" else "BATTERY",
                color = palette.label,
                fontSize = m.label,
                letterSpacing = 1.4.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                modifier = Modifier.padding(bottom = m.gap / 4)
            )
        }
        CellBattery(socPercent, charging == true, stateColor, palette, batteryWidth(m), pace = pace)
    }
}

/** The battery's width: three hero numerals, so it scales with the screen as the numbers do. */
@Composable
private fun batteryWidth(m: Metrics): Dp = with(LocalDensity.current) { m.hero.toDp() } * BATTERY_WIDTH_HEROES

private const val BATTERY_WIDTH_HEROES = 3f

/**
 * Town, 80 and 100 on this charge, under the battery and as wide as it, so the figures line up
 * with its end. The row for the speed being driven is lit; the others are there for the choice.
 * Today's conditions, when they move the range, are named in the heading, so a figure lower than
 * yesterday's explains itself.
 */
@Composable
private fun PlanTable(rows: List<PlanRow>, note: String?, palette: Palette, m: Metrics) {
    val width = batteryWidth(m)
    Column {
        // The heading may run past the battery's end: today's note is the part worth reading.
        Text(
            text = if (note != null) "ON THIS CHARGE  ·  $note" else "ON THIS CHARGE",
            color = palette.label,
            fontSize = m.label,
            letterSpacing = 1.4.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            modifier = Modifier.padding(top = m.gap / 3, bottom = m.gap / 4)
        )
        rows.forEach { row ->
            val tone = if (row.current) palette.numeral else palette.dim
            Row(Modifier.width(width), verticalAlignment = Alignment.Bottom) {
                Text(row.label, color = tone, fontSize = m.body, maxLines = 1)
                Spacer(Modifier.weight(1f))
                Text(
                    text = "${row.km.roundToInt()} km",
                    color = tone,
                    fontSize = m.body * PLAN_VALUE_BODIES,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }
        }
    }
}

/** A figure in the table against its words: the number is what is read. */
private const val PLAN_VALUE_BODIES = 1.25f

/** How long the fill and the state colour take to settle after a poll. */
private const val CHARGE_ANIMATION_MS = 900

/**
 * A one-shot entrance: a reading block fades up into place the first time the screen composes.
 *
 * The box is powered by the car and only wakes when a drive begins, so this plays once — as the
 * dashboard comes to life — and never mid-drive, where motion would only pull the eye off the
 * road. Staggering by [delayMs] lets the blocks arrive in rank order (range, then the trip, then
 * the reference strip) rather than all at once. It is a draw-time transform, so nothing about the
 * layout moves; and it settles to a fully drawn state, so a still of the screen is unaffected.
 */
@Composable
private fun Modifier.riseIn(delayMs: Int): Modifier {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }
    val progress by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = tween(ENTRANCE_MS, delayMillis = delayMs, easing = FastOutSlowInEasing),
        label = "riseIn"
    )
    return graphicsLayer {
        alpha = progress
        translationY = (1f - progress) * ENTRANCE_RISE_DP.dp.toPx()
    }
}

/** How long a block's entrance runs once it starts, and how far below its place it begins. */
private const val ENTRANCE_MS = 460
private const val ENTRANCE_RISE_DP = 14

/** Android's minimum comfortable touch target, and a moving car deserves no less. */
private const val MIN_TOUCH_TARGET_DP = 48


/**
 * Charge state to colour, from the palette's state tokens rather than its accents.
 *
 * The tokens darken on a light ground and mean the same thing on every instrument face. The
 * literals this replaced — a mid-green and a mid-red written into the screen — washed out badly
 * against the day palette and sat too close to the ION accent at night.
 */
internal fun socColor(level: SocLevel, palette: Palette): Color = when (level) {
    SocLevel.HEALTHY -> palette.good
    SocLevel.LOW -> palette.caution
    SocLevel.CRITICAL -> palette.warn
}

/**
 * On track: the ordinary numeral. Drifting past what the recorder itself considers worth raising:
 * the warn colour.
 *
 * The threshold is the service's own [TripRecorderService.ODO_DRIFT_FLAG_KM], so the screen and
 * the notification agree about what counts as a problem — colouring at the much lower threshold
 * the caption uses would paint the odometer amber for a drift the app has already decided is
 * noise. Kept clear of the accents for the same reason as [socColor]: tinting a healthy odometer
 * with the instrument accent painted it alarm red on the AUDI face while it was perfectly on track.
 */
private fun driftColor(driftKm: Double?, palette: Palette): Color =
    if (driftKm != null && abs(driftKm) >= TripRecorderService.ODO_DRIFT_FLAG_KM) palette.warn
    else palette.numeral

/** What a screen reader announces for the charge panel, which is otherwise a wall of glyphs. */
private fun rangeDescription(
    socPercent: Double?,
    readout: RangeReadout?,
    charging: Boolean?
): String = buildString {
    readout?.let { append("Range ${it.km.roundToInt()} kilometres. ") }
    socPercent?.let { append("Battery ${it.roundToInt()} percent") }
    if (charging == true) append(", charging")
    append(". Tap to refresh from the car.")
}
