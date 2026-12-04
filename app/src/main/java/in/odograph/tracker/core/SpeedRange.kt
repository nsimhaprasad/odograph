package `in`.odograph.tracker.core

import `in`.odograph.tracker.data.BatteryEntity

/**
 * What a full pack carries at the speed it is being driven at.
 *
 * The range used to come from the last ten drives, and the last ten drives are a mix that changes
 * every weekend. A week of commuting left the screen quoting 399 km at full on the Saturday
 * morning of a highway trip the car ran out of near 320; a highway weekend left Monday's commute
 * undersold by the same margin the other way. Neither number was wrong about the drives it had
 * averaged. It was answering for a mix of driving that was about to stop.
 *
 * What does not change from one week to the next is what this car costs at a given speed. So the
 * history is cut into stretches of about five kilometres, each with the speed it was driven at and
 * the energy the car's own counter says it took, and the cost is learned per speed. Town is one
 * figure, because below about fifty the cost is set by traffic and air conditioning rather than by
 * the speed itself. Above that the cost climbs with air resistance, so it is learned in bands of
 * ten kilometres an hour, smoothed toward a fitted curve so that a band seen for one overtake does
 * not speak for itself, and carried upward past the fastest speed the history knows.
 */
object SpeedRange {

    /** How far one stretch runs before it is closed and a new one begins, km. */
    const val STRETCH_KM = 5.0

    /**
     * Frames further apart than this have nothing known between them, so no stretch spans them.
     *
     * Past the two-minute driving poll with room for a slow answer from MG. A longer silence is
     * the box switched off or a link that dropped, and a stretch drawn across it would date the
     * distance to the wrong minutes and read as a crawl.
     */
    const val MAX_FRAME_GAP_MS = 6 * 60_000L

    /** A stretch cut short by a gap or the end of a drive still counts from here, km. */
    const val MIN_STRETCH_KM = 1.0

    /** Below this speed a stretch is town driving, km/h, and every town stretch is pooled. */
    const val TOWN_MAX_KMH = 50.0

    /**
     * From this speed a stretch is highway driving for the plan figure, km/h.
     *
     * Above [TOWN_MAX_KMH] on purpose. Fifty to sixty is an arterial road as often as a highway,
     * and the plan figure is for the drive out of town.
     */
    const val HIGHWAY_MIN_KMH = 60.0

    /** Driving the curve needs behind it before it is trusted over the rolling figure, km. */
    const val MIN_KM = 100.0

    /** Highway driving needed before the highway plan figure is shown, km. */
    const val MIN_HIGHWAY_KM = 30.0

    /**
     * How many kilometres of the fitted curve each speed band is blended with.
     *
     * A band with hundreds of kilometres behind it says what it measured. A band with one
     * overtake in it is mostly the curve, which is the right amount of belief in one overtake.
     */
    const val PRIOR_KM = 30.0

    /** How far back the speed being driven now is read from, milliseconds. */
    const val RECENT_WINDOW_MS = 10 * 60_000L

    /** Shortest window the speed being driven is read from, milliseconds. */
    const val MIN_RECENT_MS = 4 * 60_000L

    /** How far a drive must have gone before its own conditions move the range, km. */
    const val TODAY_MIN_KM = 10.0

    /** How many kilometres of an ordinary day the drive's own figure is blended with. */
    const val TODAY_PRIOR_KM = 20.0

    /** The most today's conditions move the range, as a share either way. */
    const val TODAY_MAX_SHIFT = 0.20

    private const val BAND_KMH = 10.0

    /** Bands from [TOWN_MAX_KMH] upward; the last is everything from 120 up. */
    private const val BANDS = 8

    /** One piece of a drive: how fast, how far, and what the car's counter says it took. */
    data class Stretch(val speedKmh: Double, val km: Double, val kwh: Double) {
        val kwhPer100Km: Double get() = kwh / km * 100.0
    }

    /** What this car costs at each speed, kW·h per 100 km. */
    class Curve(
        /** Every stretch below [TOWN_MAX_KMH], pooled. */
        val townKwhPer100Km: Double,
        /** Every stretch from [HIGHWAY_MIN_KMH] up, pooled; null with too little highway behind it. */
        val highwayKwhPer100Km: Double?,
        /** The band centred on 55 km/h, then 65, and on to 125. */
        private val bands: DoubleArray,
        /** Air resistance: the fitted cost grows by this per (km/h)². */
        private val dragPerKmh2: Double,
        /** Which bands have real driving behind them, rather than only the fitted curve. */
        private val driven: BooleanArray = BooleanArray(BANDS) { true }
    ) {
        /**
         * The cheapest this car has been to drive, town or open road: only speeds it has actually
         * been driven at, so the far end of the dial is never a speed the curve merely imagines.
         */
        val bestKwhPer100Km: Double =
            (listOf(townKwhPer100Km) + bands.indices.filter { driven[it] }.map { bands[it] }).min()

        fun kwhPer100KmAt(speedKmh: Double): Double {
            if (speedKmh < TOWN_MAX_KMH) return townKwhPer100Km
            val first = centre(0)
            val last = centre(BANDS - 1)
            if (speedKmh <= first) return bands[0]
            // Faster than any band: the top band, climbing as the drag the history measured climbs.
            if (speedKmh >= last) return bands[BANDS - 1] + dragPerKmh2 * (speedKmh * speedKmh - last * last)
            val k = ((speedKmh - first) / BAND_KMH).toInt()
            val f = (speedKmh - centre(k)) / BAND_KMH
            return bands[k] + (bands[k + 1] - bands[k]) * f
        }
    }

    private fun centre(band: Int): Double = TOWN_MAX_KMH + BAND_KMH / 2 + band * BAND_KMH

    private fun bandOf(speedKmh: Double): Int =
        ((speedKmh - TOWN_MAX_KMH) / BAND_KMH).toInt().coerceIn(0, BANDS - 1)

    /**
     * [frames] cut into stretches, drive by drive.
     *
     * Only frames taken while driving that carry both of the car's counters: the odometer for the
     * distance and the energy-used counter for the cost, both of the car's own measuring, over the
     * same minutes. Charging frames and parked frames say nothing about driving.
     */
    fun stretches(frames: List<BatteryEntity>): List<Stretch> {
        val out = mutableListOf<Stretch>()
        frames
            .filter {
                it.tripId >= 0 && it.charging != true &&
                    it.odometerKm != null && it.powerUsageSinceLastChargeKwh != null
            }
            .groupBy { it.tripId }
            .values
            .forEach { drive ->
                val f = drive.sortedBy { it.t }
                var i = 0
                while (i < f.size - 1) {
                    var j = i
                    while (j + 1 < f.size && f[j + 1].t - f[j].t <= MAX_FRAME_GAP_MS &&
                        f[j].odometerKm!! - f[i].odometerKm!! < STRETCH_KM
                    ) j++
                    if (j == i) {
                        i++
                        continue
                    }
                    stretch(f[i], f[j])?.let { out += it }
                    i = j
                }
            }
        return out
    }

    private fun stretch(a: BatteryEntity, b: BatteryEntity): Stretch? {
        val km = b.odometerKm!! - a.odometerKm!!
        // The counter restarts after a charge; a stretch across that is not a measurement.
        val kwh = b.powerUsageSinceLastChargeKwh!! - a.powerUsageSinceLastChargeKwh!!
        val hours = (b.t - a.t) / 3_600_000.0
        if (km < MIN_STRETCH_KM || kwh < 0.0 || hours <= 0.0) return null
        return Stretch(km / hours, km, kwh)
    }

    /** The curve [stretches] describe, or null with too little driving behind it to mean anything. */
    fun learn(stretches: List<Stretch>): Curve? {
        val all = stretches.filter { it.km > 0.0 && it.speedKmh.isFinite() }
        if (all.sumOf { it.km } < MIN_KM) return null

        val town = all.filter { it.speedKmh < TOWN_MAX_KMH }
        val open = all.filter { it.speedKmh >= TOWN_MAX_KMH }
        val townCost = pooled(town) ?: pooled(all)!!
        val highway = all.filter { it.speedKmh >= HIGHWAY_MIN_KMH }
            .takeIf { s -> s.sumOf { it.km } >= MIN_HIGHWAY_KM }
            ?.let { pooled(it) }

        // Each band pooled, then the curve fitted through the bands that have real distance behind
        // them, so one overtake cannot bend it. Never downhill: a history that happens to read
        // cheaper at speed is noise, not physics.
        val measured = (0 until BANDS).map { k -> open.filter { bandOf(it.speedKmh) == k } }
        val (base, drag) = fit(
            measured.mapIndexedNotNull { k, s ->
                val km = s.sumOf { it.km }
                if (km >= PRIOR_KM) Triple(centre(k), pooled(s)!!, km) else null
            }
        ) ?: ((pooled(open) ?: townCost) to 0.0)
        // The fit smooths the bands it was drawn through and carries the cost upward past them. It
        // is not allowed to carry it downward: below the slowest open-road speed driven, a quadratic
        // through two highway bands falls toward a cost no car has, cheaper than town.
        val driven = BooleanArray(BANDS) { k -> measured[k].sumOf { it.km } >= PRIOR_KM }
        val slowest = driven.indexOfFirst { it }.coerceAtLeast(0)
        val bands = DoubleArray(BANDS) { k ->
            val at = centre(maxOf(k, slowest))
            val prior = base + drag * at * at
            (measured[k].sumOf { it.kwh } + prior / 100.0 * PRIOR_KM) /
                (measured[k].sumOf { it.km } + PRIOR_KM) * 100.0
        }
        // Past the cheapest open-road speed, going faster never costs less. A history that reads
        // 75 cheaper than 65 is noise, and a dial built on it would reward speeding up.
        val cheapest = bands.indices.minBy { bands[it] }
        for (k in cheapest + 1 until BANDS) bands[k] = maxOf(bands[k], bands[k - 1])
        return Curve(townCost, highway, bands, drag, driven)
    }

    private fun pooled(s: List<Stretch>): Double? {
        val km = s.sumOf { it.km }
        return if (km > 0.0) s.sumOf { it.kwh } / km * 100.0 else null
    }

    /**
     * Least squares of cost on speed², each point a band (speed, cost, km) weighted by its
     * distance: (cost at rest, cost per (km/h)²). Null with fewer than two bands to fit through.
     */
    private fun fit(points: List<Triple<Double, Double, Double>>): Pair<Double, Double>? {
        val w = points.sumOf { it.third }
        if (points.size < 2 || w <= 0.0) return null
        val xBar = points.sumOf { (v, _, km) -> km * v * v } / w
        val yBar = points.sumOf { (_, cost, km) -> km * cost } / w
        val sxx = points.sumOf { (v, _, km) -> km * (v * v - xBar) * (v * v - xBar) }
        if (sxx <= 0.0) return null
        val sxy = points.sumOf { (v, cost, km) -> km * (v * v - xBar) * (cost - yBar) }
        val drag = (sxy / sxx).coerceAtLeast(0.0)
        return (yBar - drag * xBar) to drag
    }

    /**
     * How far today's conditions move the range: 1 for an ordinary day, below it when this drive
     * is costing more than the history says its speeds cost, above it when less.
     *
     * The curve knows what this car costs at a speed, not what it costs today: air conditioning on
     * full, a car full of people, rain, a ghat climb. The drive in progress does know, so once it
     * has [TODAY_MIN_KM] behind it what it has used on the car's own counter is set against what
     * the curve expected at the speeds it was driven at. Blended with [TODAY_PRIOR_KM] of an
     * ordinary day, so ten kilometres up a hill cannot speak for the rest of the day, and held to
     * [TODAY_MAX_SHIFT] either way. Never this drive's own average, which jumps on every climb and
     * descent and would set the dial chasing the road.
     */
    fun todayFactor(drive: List<Stretch>, curve: Curve): Double {
        val km = drive.sumOf { it.km }
        if (km < TODAY_MIN_KM) return 1.0
        val used = drive.sumOf { it.kwh }
        val expected = drive.sumOf { it.km * curve.kwhPer100KmAt(it.speedKmh) / 100.0 }
        if (used <= 0.0 || expected <= 0.0) return 1.0
        val ordinary = TODAY_PRIOR_KM * expected / km
        val costs = (used + ordinary) / (expected + ordinary)
        return (1.0 / costs).coerceIn(1.0 - TODAY_MAX_SHIFT, 1.0 + TODAY_MAX_SHIFT)
    }

    /**
     * The speed the drive in progress has held over the last ten minutes, km/h, from the car's own
     * odometer; null until the frames span enough time to say.
     *
     * Ten minutes rather than the latest pair of frames, so a junction or a toll plaza does not
     * swing the range, and a slip road onto the motorway shows within a few polls.
     */
    fun recentSpeedKmh(frames: List<BatteryEntity>): Double? {
        val f = frames.filter { it.odometerKm != null && it.charging != true }.sortedBy { it.t }
        val latest = f.lastOrNull() ?: return null
        val from = f.firstOrNull { latest.t - it.t <= RECENT_WINDOW_MS } ?: return null
        val ms = latest.t - from.t
        if (ms < MIN_RECENT_MS) return null
        val km = latest.odometerKm!! - from.odometerKm!!
        return if (km >= 0.0) km / (ms / 3_600_000.0) else null
    }
}
