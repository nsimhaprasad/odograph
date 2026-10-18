package `in`.odograph.tracker.core

/**
 * The range question the rolling estimate cannot answer: at the rate I am going *now*, how far
 * can I get.
 *
 * The drive screen's main number is built from the last ten drives. That is the right default —
 * recent driving predicts the next hour better than last spring does — but it is meant to hold
 * still, and a driver who has just joined a motorway wants to see the consequence. This answers
 * from the drive in progress alone, and where it disagrees with the rolling figure is itself
 * information — a live number far above it is a gentle hour, and far below it is a hint to ease
 * off.
 *
 * A "lifetime" figure used to sit alongside it and was retired: the app only sees the drives it
 * recorded with a measured energy since tracking began, which is not the car's lifetime.
 */
object RangeModel {

    /**
     * Distance this drive must cover before it can speak about its own consumption, metres.
     *
     * Two kilometres, matching [BatteryMath.MIN_EFFICIENCY_DISTANCE_M]. Below that the figure is
     * mostly quantisation: the car reports whole percent, so one percent of the pack is the
     * smallest energy it can express, and across a short hop that single step is the entire
     * measurement.
     */
    const val MIN_LIVE_DISTANCE_M = BatteryMath.MIN_EFFICIENCY_DISTANCE_M

    /**
     * Energy this drive must have drawn before its own figure is trusted, kW·h.
     *
     * The distance gate is not enough on its own. The car reports charge in whole percent — about
     * half a kilowatt-hour a step — so a drive well past [MIN_LIVE_DISTANCE_M] can still have only
     * a single step of energy against it, and one step is a ±50% measurement. Dividing a growing
     * distance by that frozen half-a-kilowatt-hour makes the figure climb between ticks and drop
     * at the next: a sawtooth the driver reads as the range "suddenly increasing". Three steps in,
     * the quantisation is under a fifth and the figure is worth showing.
     */
    const val MIN_LIVE_ENERGY_KWH = 1.5

    /**
     * What the drive in progress is costing, from its own energy and its own distance.
     *
     * No history, no correction, no smoothing. This is the one number on the screen that is
     * allowed to be volatile, because a driver asking it has just changed something — joined a
     * motorway, switched the air conditioning on, started up a hill — and wants to see the
     * consequence rather than have it averaged away.
     *
     * It is volatile once it appears, but it does not appear until [MIN_LIVE_ENERGY_KWH] has
     * actually been drawn. Below that the whole-percent energy reading is too coarse to divide by,
     * and what looks like volatility is quantisation rather than driving.
     */
    fun liveKwhPer100Km(energyKwh: Double?, distanceM: Double): Double? {
        if (distanceM < MIN_LIVE_DISTANCE_M) return null
        if (energyKwh == null || energyKwh < MIN_LIVE_ENERGY_KWH) return null
        return BatteryMath.kwhPer100Km(energyKwh, distanceM)
    }

    /**
     * How far the charge in the pack goes at a given consumption.
     *
     * Null rather than infinity when the consumption is zero or unknown: a range of "no limit" is
     * the single most dangerous number this app could put in front of a driver.
     */
    fun remainingKm(capacityKwh: Double, socPercent: Double?, kwhPer100Km: Double?): Double? {
        if (socPercent == null || kwhPer100Km == null || kwhPer100Km <= 0.0) return null
        if (capacityKwh <= 0.0) return null
        val km = BatteryMath.rangeAtSocKwh(capacityKwh, socPercent, kwhPer100Km)
        return km.takeIf { it.isFinite() && it >= 0.0 }
    }
}
