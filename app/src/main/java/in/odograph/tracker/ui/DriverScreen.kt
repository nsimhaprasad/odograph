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
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
        val perRow = secondaryPerRow(m.spec, stripWidth)
        val secondary = secondaryStats(live).take(secondaryCapacity(m.spec, stripWidth))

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
            aspect < TALL_ASPECT -> TallLayout(live, smoothedKmh, palette, m, secondary, perRow, gauge)
            aspect > WIDE_ASPECT -> WideLayout(live, smoothedKmh, palette, m, secondary, gauge)
            else -> BalancedLayout(
                live, smoothedKmh, palette, m, secondary, perRow, gauge,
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
    secondary: List<DriverStat>,
    perRow: Int,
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
            RangePanel(live, speedKmh, palette, m, Modifier.fillMaxWidth(), DIAL_RADIUS_COMPACT)
            TripStats(live, palette, m, Modifier.fillMaxWidth())
            SecondaryStrip(secondary, perRow, palette, m, Modifier.fillMaxWidth())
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
    secondary: List<DriverStat>,
    perRow: Int,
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
            RangePanel(live, speedKmh, palette, m, Modifier.fillMaxWidth(), dialRadiusHeroes)
            TripStats(live, palette, m, Modifier.fillMaxWidth().padding(top = m.gap))
            SecondaryStrip(secondary, perRow, palette, m, Modifier.fillMaxWidth().padding(top = m.gap))
        }
    }
}

/**
 * Distance, time and the odometer: the trip's own account of itself.
 *
 * One rank below the charge, because none of it changes what the driver does in the next minute.
 */
@Composable
private fun TripStats(
    live: TripRecorderService.LiveState,
    palette: Palette,
    m: Metrics,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.riseIn(70),
        horizontalArrangement = Arrangement.spacedBy(m.gap),
        verticalAlignment = Alignment.Bottom
    ) {
        Stat(formatKm(live.distanceM), "KM   DISTANCE", palette, m, size = m.stat,
            modifier = Modifier.weight(1f))
        Stat(formatHhMm(live.elapsedS), "H:MM   TIME", palette, m, size = m.stat,
            modifier = Modifier.weight(1f))
        live.odoKm?.let {
            Stat(
                odoValue(it), odoCaption(live.odoDriftKm), palette, m, size = m.stat,
                modifier = Modifier.weight(1.4f),
                contentColor = driftColor(live.odoDriftKm, palette)
            )
        }
    }
}

/**
 * The reference stats, laid out so they wrap instead of running off the edge.
 *
 * [FlowRow] is the load-bearing choice. The previous screen put every optional stat into a plain
 * [Row], which silently clipped whatever did not fit — on a 640dp panel the last two entries were
 * cut mid-word and the two after that never drew at all, so the screen quietly lied about how
 * much it was showing. A wrap cannot do that: the worst case is a second line.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SecondaryStrip(
    stats: List<DriverStat>,
    perRow: Int,
    palette: Palette,
    m: Metrics,
    modifier: Modifier = Modifier
) {
    if (stats.isEmpty()) return
    FlowRow(
        modifier = modifier.riseIn(140),
        horizontalArrangement = Arrangement.spacedBy(m.gap),
        verticalArrangement = Arrangement.spacedBy(m.gap / 2),
        maxItemsInEachRow = perRow
    ) {
        stats.forEach { ReadStat(it, palette, m) }
    }
}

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
    dialRadiusHeroes: Float = DIAL_RADIUS_COMPACT
) {
    val soc = live.batterySocPercent
    val ctx = LocalContext.current
    val capacity = remember { Settings(ctx).batteryCapacityKwh }
    // Read against the needle's own smoothed speed, so the range moves with the speedometer.
    val dial = rangeDial(soc, speedKmh.toDouble(), live.tripId >= 0, live.speedCurve, capacity)
    val readout = rangeReadout(live.batteryRangeKm, live.mgBatteryRangeKm, live.rangeAtSpeedKmh)
    if (soc == null && readout == null) return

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
                horizontalArrangement = Arrangement.spacedBy(m.gap)
            ) {
                RangeDialGauge(dial, dialRadiusHeroes, palette, m)
                // The tip rides under the battery, beside the dial, rather than on a line of its
                // own: the dial is already taller than the number it replaced, and a split-screen
                // column has no height to give a sentence that only appears out of the green.
                Column(verticalArrangement = Arrangement.spacedBy(m.gap / 2)) {
                    ChargeMeter(soc, live.batteryCharging, stateColor, palette, m)
                    dial.tip?.let {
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
            ChargeMeter(soc, live.batteryCharging, stateColor, palette, m)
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
private fun RangeDialGauge(dial: RangeDial, radiusHeroes: Float, palette: Palette, m: Metrics) {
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
        Row(Modifier.width(width)) {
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
private const val DIAL_STROKE_RADII = 0.13f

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

/** The battery fill, its percentage, and the bolt that marks a charger being plugged in. */
@Composable
private fun ChargeMeter(
    socPercent: Double,
    charging: Boolean?,
    stateColor: Color,
    palette: Palette,
    m: Metrics
) {
    val target = (socPercent / 100.0).coerceIn(0.0, 1.0).toFloat()
    val fill by animateFloatAsState(
        targetValue = target,
        animationSpec = tween(CHARGE_ANIMATION_MS),
        label = "batteryFill"
    )
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(m.gap / 3)
        ) {
            // A capsule on a soft track, filled to the charge level — no hard border and no
            // terminal nub. The fill is itself a capsule, so a partial charge reads as a pill
            // sliding along the rail rather than a bar clipped flat against a frame.
            Box(
                Modifier
                    .width(m.gap * BATTERY_WIDTH_GAPS)
                    .height(m.pad * BATTERY_HEIGHT_PADS)
                    .clip(RoundedCornerShape(percent = 50))
                    .background(palette.track)
            ) {
                Box(
                    Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(fill)
                        .clip(RoundedCornerShape(percent = 50))
                        .background(stateColor)
                )
            }
            Text(
                text = if (charging == true) "⚡${socPercent.roundToInt()}%" else "${socPercent.roundToInt()}%",
                color = stateColor,
                fontSize = m.stat,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
        }
        Text(
            text = if (charging == true) "CHARGING" else "BATTERY",
            color = palette.label,
            fontSize = m.label,
            letterSpacing = 1.1.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
    }
}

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

private const val BATTERY_WIDTH_GAPS = 4f
private const val BATTERY_HEIGHT_PADS = 1.7f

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
