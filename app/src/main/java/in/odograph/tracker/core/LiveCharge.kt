package `in`.odograph.tracker.core

import `in`.odograph.tracker.core.BatteryMath.ChargeKind
import `in`.odograph.tracker.data.BatteryEntity
import `in`.odograph.tracker.data.ChargeEventEntity
import kotlin.math.ceil

/**
 * The charge in progress, as the CHARGE screen shows it, worked out from what is on disk.
 *
 * The box is powered by the car and goes off and on through a charge whenever somebody gets in or
 * out, so nothing here is carried in memory from one frame to the next. Every figure is rebuilt
 * from the open session and whichever frames happen to exist: the car's own charge clock dates
 * the plug-in even when the box first woke halfway through, the session holds the level before
 * the plug went in, and the latest frame says where the charge is now. A frame missed in between
 * costs a point on the chart, never a wrong number.
 */
object LiveCharge {

    /** A reading older than this is shown with its time: the box was off, or the car is quiet. */
    const val STALE_AFTER_MS = 4 * 60_000L

    /**
     * Readings further apart than this have nothing known between them. Past the parked heartbeat
     * (five minutes, give or take one), so an ordinary interval between polls never reads as a hole.
     */
    const val GAP_MS = 8 * 60_000L

    /** Below this the charger is not delivering enough to project an end from. */
    private const val MIN_PROJECTING_KW = 0.5

    /** The prices a charge is costed at until the driver enters what this one really costs. */
    data class Tariff(val homeRateInr: Double, val outsideRateInr: Double, val gstRatePct: Double)

    /** One reading the box caught while the car was charging. */
    data class Point(val t: Long, val socPercent: Double, val powerKw: Double?)

    /** A stretch with no readings: the box was off, or the car did not answer. */
    data class Gap(val from: Long, val to: Long)

    data class View(
        val sessionId: Long,
        /** When the plug went in, by the car's clock where it gave one. */
        val startedAt: Long,
        /** The level before the plug went in, as the ledger recorded it. */
        val startSoc: Double?,
        val soc: Double,
        /** When the latest reading was taken. */
        val asOf: Long,
        /** True when [asOf] is old enough that the figures are a snapshot, not the present. */
        val stale: Boolean,
        val powerKw: Double?,
        val voltage: Double?,
        val current: Double?,
        val peakKw: Double?,
        val averageKw: Double?,
        val fast: Boolean,
        val addedKwh: Double,
        val endsAt: Long?,
        /** Whether [endsAt] is the car's own estimate or worked out here from the charging speed. */
        val endFromCar: Boolean,
        val minutesLeft: Int?,
        val ratePerKwhInr: Double,
        /** Whether the driver entered this charge's price, rather than the default rate standing. */
        val rateEntered: Boolean,
        val costSoFarInr: Double,
        val costAtFullInr: Double?,
        val carRangeKm: Double?,
        /** Kilometres of driving each hour of charging is adding at the current speed. */
        val rangeKmPerHour: Double?,
        val points: List<Point>,
        val gaps: List<Gap>
    )

    /**
     * The view of [session] from [frames] — any battery rows around its time, in any order; only
     * the charging ones are used. Null when there is no charge level to show at all.
     */
    fun build(
        session: ChargeEventEntity,
        frames: List<BatteryEntity>,
        now: Long,
        capacityKwh: Double,
        tariff: Tariff,
        kmPerKwh: Double?
    ): View? {
        val charging = frames.filter { it.charging == true && it.socPercent != null }.sortedBy { it.t }
        val latest = charging.lastOrNull()
        val soc = latest?.socPercent ?: session.endSoc ?: return null
        val asOf = latest?.t ?: session.endTime ?: session.startTime

        // The car counts the charge from the plug-in whatever the box was doing, so its clock dates
        // a start the box slept through. The earlier of that and the box's first sighting: a charge
        // the car paused and restarted counts only its latest stretch, and the session knows better.
        val carStart = charging.lastOrNull { it.chargeElapsedS != null }
            ?.let { it.t - it.chargeElapsedS!! * 1000L }
        val startedAt = carStart?.let { minOf(it, session.startTime) } ?: session.startTime

        val added = BatteryMath.rechargeEnergyKwh(session.startSoc, soc, capacityKwh)
        val powerKw = latest?.chargingPowerKw
        val peak = (charging.mapNotNull { it.chargingPowerKw } + listOfNotNull(session.peakPowerKw)).maxOrNull()
        val hours = (asOf - startedAt) / 3_600_000.0
        val average = if (hours >= 1.0 / 60.0 && added > 0.0) added / hours else null
        // The ledger's own rule, so the live label is the one the closed session will carry.
        val fast = BatteryMath.chargeKind(
            peak, added, startedAt, asOf, session.samplesTotal, session.samplesAbove
        ) == ChargeKind.FAST

        // The car knows its own taper and its own target; past it, the current speed held to full.
        val carLeft = latest?.chargeTimeRemainingMin
        val endsAt = when {
            carLeft != null -> asOf + carLeft * 60_000L
            powerKw != null && powerKw >= MIN_PROJECTING_KW && soc < 100.0 ->
                asOf + ((100.0 - soc) / 100.0 * capacityKwh / powerKw * 3_600_000.0).toLong()
            else -> null
        }
        val minutesLeft = endsAt?.let { ceil((it - now).coerceAtLeast(0L) / 60_000.0).toInt() }

        // What the driver entered for this charge wins: a bill is the whole cost, a tariff gets GST
        // on top. Until then the rate its speed buys, exactly as the closing ledger will price it.
        val bill = session.enteredBillInr
        val tariffRate = session.enteredRateInr
            ?.let { it * (1.0 + (session.gstRatePct ?: tariff.gstRatePct) / 100.0) }
        val rate = tariffRate ?: if (fast) tariff.outsideRateInr else tariff.homeRateInr
        val toFull = session.startSoc?.let { BatteryMath.rechargeEnergyKwh(it, 100.0, capacityKwh) }

        val times = listOf(startedAt) + charging.map { it.t }
        return View(
            sessionId = session.id,
            startedAt = startedAt,
            startSoc = session.startSoc,
            soc = soc,
            asOf = asOf,
            stale = now - asOf > STALE_AFTER_MS,
            powerKw = powerKw,
            voltage = latest?.workingVoltage,
            current = latest?.workingCurrent,
            peakKw = peak,
            averageKw = average,
            fast = fast,
            addedKwh = added,
            endsAt = endsAt,
            endFromCar = carLeft != null,
            minutesLeft = minutesLeft,
            ratePerKwhInr = if (bill != null && added > 0.0) bill / added else rate,
            rateEntered = bill != null || tariffRate != null,
            costSoFarInr = bill ?: (added * rate),
            costAtFullInr = bill ?: toFull?.times(rate),
            carRangeKm = latest?.rangeKm,
            rangeKmPerHour = if (powerKw != null && kmPerKwh != null) powerKw * kmPerKwh else null,
            points = charging.map { Point(it.t, it.socPercent!!, it.chargingPowerKw) },
            gaps = times.zipWithNext().filter { (a, b) -> b - a > GAP_MS }.map { (a, b) -> Gap(a, b) }
        )
    }
}
