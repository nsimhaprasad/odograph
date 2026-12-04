package `in`.odograph.tracker.ui

import `in`.odograph.tracker.record.TripRecorderService
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * What the driving screen decides, kept free of Compose.
 *
 * The screen's real content is a series of judgements — which range figure to trust, whether the
 * car's second opinion is worth the space, how a charge level reads, which of a dozen optional
 * numbers earn a slot on a 240dp-tall band. Making those judgements inside composables put them
 * out of reach of a JVM test: the only way to assert them was to render pixels and look. As plain
 * functions over [TripRecorderService.LiveState] they are ordinary arithmetic, and the composables
 * are left doing nothing but layout.
 */

/**
 * A reference reading: real information, but not what a glance at speed is for. [unit] rides
 * beside the number in smaller type ("6.4 km"); [warn] marks a reading that needs a second look.
 */
data class DriverStat(
    val value: String,
    val label: String,
    val unit: String? = null,
    val warn: Boolean = false
)

/**
 * How the charge reads at a glance. Colour is chosen from this, so it carries no Compose type.
 *
 * Deliberately says nothing about whether a charger is plugged in. The screen used to colour a
 * charging battery with the instrument's accent, which on the AUDI face is needle red — so a car
 * charging normally lit up in the same colour the screen uses for danger. Level and charging are
 * independent facts: this one drives colour, and the bolt and caption carry the other.
 */
enum class SocLevel { HEALTHY, LOW, CRITICAL }

/**
 * Remaining range, whose estimate it came from, and the car's figure when worth cross-checking.
 * [atSpeedKmh] is the highway speed the range is quoted at, null when it is the town figure.
 */
data class RangeReadout(
    val km: Double,
    val fromCar: Boolean,
    val crossCheckKm: Double?,
    val atSpeedKmh: Double? = null
)

/** At or below this the fill turns amber — close enough that the next charge needs planning. */
const val SOC_LOW_PERCENT = 30.0

/** At or below this it turns red: range anxiety is now a real constraint on where the car goes. */
const val SOC_CRITICAL_PERCENT = 12.0

/**
 * Below this the two range estimates are quoting the same number and printing both reads as a
 * fault rather than a cross-check. The previous screen compared them with `!=` on raw doubles, so
 * 208.0 and 208.4 counted as a disagreement and rendered "208 km · car 208".
 */
const val RANGE_AGREEMENT_KM = 1.0

fun socLevel(socPercent: Double): SocLevel = when {
    socPercent <= SOC_CRITICAL_PERCENT -> SocLevel.CRITICAL
    socPercent <= SOC_LOW_PERCENT -> SocLevel.LOW
    else -> SocLevel.HEALTHY
}

/**
 * Which range to put on the glass. The box's own measured efficiency wins once enough instrumented
 * drives exist to trust it; the car's quote stands in until then. When both are known the car's
 * figure rides along as a small cross-check — but only when the two genuinely disagree.
 */
fun rangeReadout(smartKm: Double?, carKm: Double?, atSpeedKmh: Double? = null): RangeReadout? {
    val main = smartKm ?: carKm ?: return null
    val disagrees = smartKm != null && carKm != null && abs(smartKm - carKm) >= RANGE_AGREEMENT_KM
    return RangeReadout(
        km = main,
        fromCar = smartKm == null,
        crossCheckKm = if (disagrees) carKm else null,
        atSpeedKmh = atSpeedKmh?.takeIf { smartKm != null }
    )
}

/**
 * Whether the range is drawn on the dial rather than as the plain number: once a speed curve has
 * been learned and the car has given a charge level. See [rangeDial].
 */
fun dialShowing(live: TripRecorderService.LiveState): Boolean =
    live.speedCurve != null && live.batterySocPercent != null

/**
 * The reference stats, most useful to a driver first.
 *
 * Order is the whole point: a viewport that can only carry four of these should carry the four
 * that matter in motion, not the four that happen to be non-null first. The speed limit leads
 * because it is the only entry that bears on how the car is being driven right now.
 *
 * Nothing "lifetime" is here. The app only knows the drives it has recorded with a measured
 * energy, since tracking began, so a lifetime total on a car with years on the clock read as an
 * error rather than a fact.
 */
fun secondaryStats(live: TripRecorderService.LiveState): List<DriverStat> = buildList {
    if (live.speedLimitKmh > 0) add(DriverStat("${live.speedLimitKmh}", "KM/H LIMIT"))
    add(DriverStat("${mpsToKmh(live.maxSpeedMps).roundToInt()}", "KM/H MAX"))
    add(DriverStat(formatHhMm(live.movingS), "MOVING"))
    // Measured first; the reckoned figure only when nothing measured this drive. A tilde and a
    // changed label rather than a hidden flag, because a number on this screen is read in a
    // glance and the glance has to carry the caveat with it.
    when {
        live.tripEnergyKwh != null ->
            add(DriverStat("%.1f".format(live.tripEnergyKwh), "KWH USED"))
        live.estimatedTripEnergyKwh != null ->
            add(DriverStat("~%.1f".format(live.estimatedTripEnergyKwh), "KWH EST"))
    }
    when {
        live.tripCostInr != null ->
            add(DriverStat("₹%.0f".format(live.tripCostInr), "RIDE COST"))
        live.estimatedTripCostInr != null ->
            add(DriverStat("~₹%.0f".format(live.estimatedTripCostInr), "COST EST"))
    }
    live.batteryMileageKmPerKwh?.let { add(DriverStat("%.1f".format(it), "KM/KWH")) }
    // State of health, high in the order so the cap never drops it — a driver checks it rarely
    // but wants it there when they look. Precise to a decimal; changes over months not minutes.
    live.batterySohPercent?.let { add(DriverStat("%.1f%%".format(it), "BATTERY SOH")) }
    // No second range at this drive's own rate: the dial is the one range number, and two that
    // disagree on purpose read as one of them being wrong.
    // What a full pack carries in town and on the highway, each learned from its own driving, so
    // a week of commuting cannot oversell the weekend. The single figure only until those exist.
    if (live.townRangeAtFullKm != null) {
        add(DriverStat("%.0f".format(live.townRangeAtFullKm), "TOWN AT FULL"))
        live.highwayRangeAtFullKm?.let { add(DriverStat("%.0f".format(it), "HWY AT FULL")) }
    } else {
        live.batteryRangeAtFullKm?.let { add(DriverStat("%.0f".format(it), "KM AT FULL")) }
    }
    // The car's own estimate leaves the dial's caption and rides here, as the cross-check it is:
    // after the figures to plan on, so a strip short of room drops it first.
    if (dialShowing(live)) live.mgBatteryRangeKm?.let { add(DriverStat("%.0f".format(it), "CAR RANGE")) }
    if (live.elevGainM > 0 || live.elevLossM > 0) {
        add(DriverStat("↑%.0f ↓%.0f".format(live.elevGainM, live.elevLossM), "CLIMB M"))
    }
}

/** Roughly what one reference stat advances horizontally, in multiples of its own type size. */
private const val SECONDARY_STAT_WIDTH_FACTOR = 5.5f

/**
 * How many reference stats a viewport can carry without crowding the readings that matter.
 *
 * Width decides how many sit side by side, height decides how many rows they may wrap onto, and
 * compactness caps the lot. A cap rather than a scrollbar or an ellipsis: the driving screen is
 * glanced at, never browsed, so a number that cannot be rendered legibly is better dropped than
 * shrunk. The strip this feeds also wraps, so the cap governs clutter while the wrap is what
 * guarantees nothing is ever clipped — the previous screen had neither and lost the tail of its
 * last row off the right edge.
 */
fun secondaryCapacity(spec: MetricSpec, widthDp: Float): Int {
    val rows = if (spec.veryCompact) 1 else 2
    val ceiling = if (spec.compact) 6 else 9
    return (secondaryPerRow(spec, widthDp) * rows).coerceAtMost(ceiling)
}

/**
 * How many reference stats sit on one line of the strip.
 *
 * Handed to the wrap as a fixed row width so the rows come out even. Left to itself the wrap fills
 * each line greedily, which turns six stats into five and a lone straggler — tidy enough, but it
 * reads as something having gone wrong rather than as a deliberate second row.
 */
fun secondaryPerRow(spec: MetricSpec, widthDp: Float): Int {
    val perStatDp = spec.readSp * SECONDARY_STAT_WIDTH_FACTOR + spec.gapDp
    return (widthDp / perStatDp).toInt().coerceAtLeast(1)
}

/** Drift smaller than this is measurement noise, not a disagreement worth marking. */
const val ODO_DRIFT_SHOW_KM = 1.0

/** The odometer reading itself, kept clean so the number stays the widest thing it has to be. */
fun odoValue(odoKm: Double): String = "%.0f".format(odoKm)

/**
 * The odometer caption, carrying the drift mark when the car disagrees meaningfully.
 *
 * The mark used to be appended to the number, which made the odometer the widest reading on the
 * screen and got its tail clipped in the two-column arrangement — the drift, the one part worth
 * noticing, was the part that disappeared. In the caption it always has room.
 */
fun odoCaption(driftKm: Double?): String = buildString {
    append("KM   ODO")
    driftKm?.takeIf { abs(it) >= ODO_DRIFT_SHOW_KM }?.let {
        append("  ·  ").append("%+.1f".format(it))
    }
}

/** The range line: the trusted figure, and the car's own when it is worth a second look. */
fun rangeCaption(readout: RangeReadout): String = buildString {
    // To the nearest ten: the cost of each speed is learned in ten-km/h bands, and a caption
    // ticking 103, 104, 102 would read as precision the figure does not have.
    val speed = readout.atSpeedKmh?.let { (it / 10.0).roundToInt() * 10 }
    append(
        when {
            readout.fromCar -> "KM RANGE · CAR"
            speed != null -> "KM AT $speed KM/H"
            else -> "KM RANGE"
        }
    )
    readout.crossCheckKm?.let { append("  ·  CAR ").append(it.roundToInt()) }
}

// ------------------------------------------------------------------ the grid on the dial faces

/**
 * The readings under the range, as the driver approved them on 1 Nov 2026: one grid, every number
 * starting on one of the same column lines, in two groups — this drive, and the car.
 *
 * The screen it replaced set the trip's own row in weighted thirds and the reference figures in a
 * wrap of their natural widths, so no two rows began in the same place and the panel read as
 * scattered rather than as a set of instruments. The driver's word for it was "all over".
 */
data class GridSection(val title: String, val stats: List<DriverStat>)

/** This drive, most wanted first: a window short of room keeps the front of the list. */
fun driveGrid(live: TripRecorderService.LiveState): List<DriverStat> = buildList {
    add(DriverStat(formatKm(live.distanceM), "DISTANCE", "km"))
    add(DriverStat(formatHhMm(live.elapsedS), "TIME"))
    // Measured first; the reckoned figure only when nothing measured this drive, and marked.
    when {
        live.tripEnergyKwh != null -> add(DriverStat("%.1f".format(live.tripEnergyKwh), "USED", "kWh"))
        live.estimatedTripEnergyKwh != null ->
            add(DriverStat("~%.1f".format(live.estimatedTripEnergyKwh), "USED (EST)", "kWh"))
    }
    when {
        live.tripCostInr != null -> add(DriverStat("₹%.0f".format(live.tripCostInr), "COST"))
        live.estimatedTripCostInr != null ->
            add(DriverStat("~₹%.0f".format(live.estimatedTripCostInr), "COST (EST)"))
    }
    live.batteryMileageKmPerKwh?.let { add(DriverStat("%.1f".format(it), "EFFICIENCY", "km/kWh")) }
    add(DriverStat(formatHhMm(live.movingS), "MOVING"))
    add(DriverStat("${mpsToKmh(live.maxSpeedMps).roundToInt()}", "TOP SPEED", "km/h"))
    if (live.speedLimitKmh > 0) add(DriverStat("${live.speedLimitKmh}", "LIMIT", "km/h"))
    // Gain as the number, loss in the caption: two numbers side by side would not fit a column.
    if (live.elevGainM > 0 || live.elevLossM > 0) {
        add(DriverStat("↑%.0f".format(live.elevGainM), "CLIMB  ·  ↓%.0f".format(live.elevLossM), "m"))
    }
}

/**
 * The car's own figures. The car's range sits here as the cross-check it is once the dial is the
 * range; without a speed curve the range at full stays, because nothing beside the battery
 * replaces it.
 */
fun carGrid(live: TripRecorderService.LiveState): List<DriverStat> = buildList {
    live.odoKm?.let {
        val drift = live.odoDriftKm?.takeIf { d -> abs(d) >= ODO_DRIFT_SHOW_KM }
        add(
            DriverStat(
                value = "%,.0f".format(java.util.Locale.US, it),
                label = if (drift != null) "ODOMETER  ·  %+.1f".format(drift) else "ODOMETER",
                unit = "km",
                warn = drift != null && abs(drift) >= TripRecorderService.ODO_DRIFT_FLAG_KM
            )
        )
    }
    if (dialShowing(live)) live.mgBatteryRangeKm?.let { add(DriverStat("%.0f".format(it), "CAR SAYS", "km")) }
    live.exteriorTempC?.let { add(DriverStat("$it°", "OUTSIDE")) }
    live.batterySohPercent?.let { add(DriverStat("%.1f".format(it), "BATTERY HEALTH", "%")) }
    if (live.speedCurve == null) {
        live.batteryRangeAtFullKm?.let { add(DriverStat("%.0f".format(it), "AT FULL", "km")) }
    }
}

/**
 * The widest a grid cell gets, "21,212 km" or "6.4 km/kWh", in multiples of the value's type
 * size. Measured, not guessed: four columns of this fit the box window's right-hand side.
 */
private const val GRID_CELL_WIDTH_FACTOR = 4.0f

/**
 * How many columns the grid has in [widthDp], with values set at [valueSp]: four where they fit,
 * fewer in a narrow split, never one, because a single column of numbers reads as a list.
 */
fun gridColumns(spec: MetricSpec, widthDp: Float, valueSp: Float): Int =
    (widthDp / (valueSp * GRID_CELL_WIDTH_FACTOR + spec.gapDp)).toInt().coerceIn(2, 4)

/**
 * The grid for this window: two rows of the drive and one of the car on the box's own window, the
 * drive alone on a split or a smaller head unit, one row of it on the smallest. Rows rather than a
 * scroll or a wrap, because the driving screen is glanced at, never browsed, and a reading that
 * does not fit is better left off than shrunk.
 */
fun gridSections(live: TripRecorderService.LiveState, spec: MetricSpec, columns: Int): List<GridSection> {
    val driveRows = if (spec.veryCompact) 1 else 2
    val carRows = if (spec.compact) 0 else 1
    return listOf(
        GridSection("THIS DRIVE", driveGrid(live).take(driveRows * columns)),
        GridSection("THE CAR", carGrid(live).take(carRows * columns))
    ).filter { it.stats.isNotEmpty() }
}
