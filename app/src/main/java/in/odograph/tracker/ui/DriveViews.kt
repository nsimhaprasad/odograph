package `in`.odograph.tracker.ui

import `in`.odograph.tracker.core.DriveTrace
import `in`.odograph.tracker.core.SpeedRange
import kotlin.math.abs

/**
 * The views that turn in the dial's place, and the pace of the battery's ions, decided without
 * Compose.
 *
 * Asked for on 1 Nov 2026: behind three dots, the range dial, a line of how fast the battery is
 * going, and the charge across the drive heading for the reserve. They turn by themselves and the
 * driver can move them on; a view joins the turn only once the drive has given it something to
 * show, so the first kilometres are the dial alone rather than two empty charts.
 */
enum class DriveView { DIAL, USAGE, CHARGE }

/** One stretch of the drive: where it ended, what it cost, and what its speed usually costs. */
data class UsagePoint(val atKm: Double, val kwhPer100Km: Double, val usualKwhPer100Km: Double)

/** How fast the battery is going: the drive stretch by stretch, and the last few together. */
data class UsageView(val points: List<UsagePoint>, val nowKwhPer100Km: Double, val vsUsualPct: Int)

/** How many of the latest stretches make "now": about fifteen kilometres, not one hill. */
const val USAGE_NOW_STRETCHES = 3

/**
 * The usage view for this drive's [stretches], or null before there are two of them to draw a
 * line between, or without a [curve] to say what usual is. Usual is what each stretch's own speed
 * costs this car, so a drive from town onto the highway is not read as getting heavier.
 */
fun usageView(stretches: List<SpeedRange.Stretch>, curve: SpeedRange.Curve?): UsageView? {
    if (curve == null || stretches.size < 2) return null
    var at = 0.0
    val points = stretches.map { s ->
        at += s.km
        UsagePoint(at, s.kwhPer100Km, curve.kwhPer100KmAt(s.speedKmh))
    }
    val recent = stretches.takeLast(USAGE_NOW_STRETCHES)
    val km = recent.sumOf { it.km }
    val now = recent.sumOf { it.kwh } / km * 100.0
    val usual = recent.sumOf { it.km * curve.kwhPer100KmAt(it.speedKmh) } / km
    return UsageView(points, now, Math.round((now / usual - 1.0) * 100.0).toInt())
}

/** The charge the views count down to, percent: below it a driver is charging, not planning. */
const val RESERVE_PERCENT = 10.0

/** The charge across the drive so far, and how much further it goes before the reserve. */
data class ChargeView(
    val points: List<DriveTrace.Point>,
    val nowKm: Double,
    val socNow: Double,
    val kmToReserve: Double
) {
    /** How far into the drive the reserve is reached, km. */
    val reserveAtKm: Double get() = nowKm + kmToReserve
}

/**
 * The charge view, or null with fewer than two readings to draw a line through, no charge or
 * range to project from, or a charge already in the reserve. The projection is the dial's own
 * range at the speed being driven, so the two never disagree about how far the charge goes.
 */
fun chargeView(trace: List<DriveTrace.Point>, socNow: Double?, rangeHereKm: Double?): ChargeView? {
    if (trace.size < 2 || socNow == null || rangeHereKm == null || socNow <= RESERVE_PERCENT) return null
    return ChargeView(trace, trace.last().km, socNow, rangeHereKm * (socNow - RESERVE_PERCENT) / socNow)
}

/** The views in the turn: the dial always, the others once they have something to show. */
fun driveViews(usage: UsageView?, charge: ChargeView?): List<DriveView> = buildList {
    add(DriveView.DIAL)
    if (usage != null) add(DriveView.USAGE)
    if (charge != null) add(DriveView.CHARGE)
}

/**
 * The power flowing out of the battery, kW, or into it as a negative while charging.
 *
 * Driving, it is what the speed costs this car (the same curve the dial reads) times the speed,
 * heavier on a heavy day. Worked out from the speedometer rather than measured, because the car
 * reports its battery every two minutes and the ions should answer the accelerator now.
 */
fun batteryFlowKw(
    speedKmh: Double,
    driving: Boolean,
    curve: SpeedRange.Curve?,
    charging: Boolean,
    chargingPowerKw: Double?,
    todayFactor: Double = 1.0
): Double = when {
    charging -> -(chargingPowerKw ?: HOME_CHARGE_KW)
    driving && speedKmh > 0.0 ->
        (curve?.kwhPer100KmAt(speedKmh) ?: DEFAULT_KWH_PER_100_KM) * speedKmh / 100.0 / todayFactor
    else -> 0.0
}

/** A home charger's power, kW, for a charge the car has not yet reported a power for. */
private const val HOME_CHARGE_KW = 3.3

/** What this car costs on average before a curve is learned, kW·h per 100 km. */
private const val DEFAULT_KWH_PER_100_KM = 15.0

/** The flow at which the ions cross the battery at [ION_PACE_AT_REFERENCE], kW: a highway cruise. */
private const val ION_REFERENCE_KW = 15.0

/** Crossings of the battery per second at [ION_REFERENCE_KW]. */
private const val ION_PACE_AT_REFERENCE = 0.4f

/** The slowest the ions drift, crossings per second: parked, they are still just moving. */
const val ION_PACE_MIN = 0.02f

/** The fastest, crossings per second: a fast charger, still a drift and not a blur. */
const val ION_PACE_MAX = 1.2f

/**
 * How fast the ions cross the battery for [flowKw], crossings per second: in proportion to the
 * flow, towards the terminal as the battery gives and away from it as it fills.
 */
fun ionPace(flowKw: Double): Float {
    val pace = (abs(flowKw) / ION_REFERENCE_KW).toFloat() * ION_PACE_AT_REFERENCE
    val held = pace.coerceIn(ION_PACE_MIN, ION_PACE_MAX)
    return if (flowKw < 0.0) -held else held
}
