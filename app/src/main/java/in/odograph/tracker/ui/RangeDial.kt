package `in`.odograph.tracker.ui

import `in`.odograph.tracker.core.SpeedRange
import kotlin.math.roundToInt

/**
 * The range dial on the driving screen, decided without Compose.
 *
 * One range number, for the speed being driven, set on a half-dial whose far end is the best this
 * charge could do. The driver picked this over an eco band on the speedometer and a bar under the
 * number (25 Oct 2026), on the condition that it stay easy to read: one number, words that say
 * what it means, no drop to zero at a signal, and advice only when it is worth having.
 */

/** How much of the best this charge could do is being got, as the dial colours it. */
enum class DialZone { GOOD, CAUTION, POOR }

data class RangeDial(
    /** How far the charge goes at the speed being driven, km. */
    val km: Double,
    /** The far end of the dial: the same charge at the car's cheapest speed, km. */
    val bestKm: Double,
    /** What the number means: KM RANGE parked, KM IN TOWN below town speed, KM AT THIS SPEED above. */
    val label: String,
    val zone: DialZone,
    /** One line of advice out of the green, or null. */
    val tip: String?
) {
    /** Where the needle sits, 0 at the near end and 1 at the best. */
    val share: Double get() = if (bestKm > 0.0) km / bestKm else 0.0
}

/** At least this share of the best is driving well. */
const val DIAL_GOOD_SHARE = 0.90

/** Below this share of the best the range is being spent fast. */
const val DIAL_CAUTION_SHARE = 0.75

/** Below this speed there is no tip: town costs are traffic and air conditioning, not speed. */
const val DIAL_TIP_MIN_KMH = 60.0

/** A tip must give back at least this many km to be worth a glance. */
const val DIAL_TIP_MIN_GAIN_KM = 10

fun dialZone(share: Double): DialZone = when {
    share >= DIAL_GOOD_SHARE -> DialZone.GOOD
    share >= DIAL_CAUTION_SHARE -> DialZone.CAUTION
    else -> DialZone.POOR
}

/** The speed a tip suggests: twenty below the speed to the nearest ten, and never below fifty. */
fun tipSpeedKmh(speedKmh: Double): Int =
    maxOf(SpeedRange.TOWN_MAX_KMH.toInt(), (speedKmh / 10.0).roundToInt() * 10 - 20)

/**
 * The dial for [socPercent] at [speedKmh], or null when there is nothing to draw it from — no
 * curve learned yet, or no charge reading — and the plain range number stands instead.
 *
 * [driving] is whether a drive is open. Parked, the dial reads the range in town, because every
 * drive starts there; stopped at a signal mid-drive it reads the same, never zero.
 */
fun rangeDial(
    socPercent: Double?,
    speedKmh: Double,
    driving: Boolean,
    curve: SpeedRange.Curve?,
    capacityKwh: Double
): RangeDial? {
    if (curve == null || socPercent == null) return null
    val speed = if (driving) speedKmh.coerceAtLeast(0.0) else 0.0
    fun kmAt(kwhPer100Km: Double) = capacityKwh * socPercent.coerceIn(0.0, 100.0) / 100.0 / kwhPer100Km * 100.0

    val km = kmAt(curve.kwhPer100KmAt(speed))
    val best = kmAt(curve.bestKwhPer100Km)
    val zone = dialZone(if (best > 0.0) km / best else 0.0)
    val tip = if (zone != DialZone.GOOD && speed >= DIAL_TIP_MIN_KMH) {
        val slower = tipSpeedKmh(speed)
        val gain = (kmAt(curve.kwhPer100KmAt(slower.toDouble())) - km).roundToInt()
        if (gain >= DIAL_TIP_MIN_GAIN_KM) "At $slower km/h: +$gain km" else null
    } else null

    return RangeDial(
        km = km,
        bestKm = best,
        label = when {
            !driving -> "KM RANGE"
            speed < SpeedRange.TOWN_MAX_KMH -> "KM IN TOWN"
            else -> "KM AT THIS SPEED"
        },
        zone = zone,
        tip = tip
    )
}
