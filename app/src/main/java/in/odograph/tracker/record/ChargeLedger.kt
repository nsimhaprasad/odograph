package `in`.odograph.tracker.record

import `in`.odograph.tracker.core.BatteryMath
import `in`.odograph.tracker.core.ChargeReconciler
import `in`.odograph.tracker.core.BatteryMath.ChargeKind
import `in`.odograph.tracker.data.ChargeEventEntity
import `in`.odograph.tracker.data.OdographDao

/**
 * Turns a stream of polling frames into completed, priced charge sessions.
 *
 * Each frame is a livestream of "charging?" plus SOC plus power. Everything else falls out of
 * two rules:
 *
 *  - A row opens on the first charging frame and advances with every charging frame, recording
 *    energy from the SOC swing (never an integration of slept-through hours). The car saying it
 *    is charging is the truth that matters: even if the box slept for the night between frames,
 *    the SOC swing still captures exactly what went in, so a frame after a gap extends the
 *    session rather than ending it.
 *  - The plug pulled is the authoritative end: the first frame where the car reports "not
 *    charging" closes the session, visible end-time and closing SOC set from that frame. A frame
 *    that is merely stale — the box died and woke to find the charge already over — closes the
 *    session too, with the closing frame's SOC so the final kW·h the box never saw is still
 *    booked.
 *
 * Closing classifies by the consistent speed, not a lone spike: every power reading is tallied,
 * and once enough readings exist the majority at or above the fast threshold decides. A single
 * gration spike never makes a home charge a "fast charge", and a momentary dip never demotes a
 * real fastcharger; only with too few readings to judge does the peak swing back in. The session
 * is then priced with whichever rate that kind buys, unless the driver already entered a real
 * price (a tariff with GST, or a total bill) into the still-open session — that wins, because
 * what you actually paid beats any rate.
 *
 * The cost of the honesty: a session that slept across two genuinely separate charges is merged,
 * and its kWh attributed from the endpoint swing. The capture-coverage display shows those gaps,
 * so the mistake is visible rather than silently folded in.
 *
 * A parked charge that belongs to no drive still gets a session: the box only ever writes battery
 * frames under whichever trip is open, and a culled trip deletes its frames, so the session row
 * is the survivor that stays.
 */
class ChargeLedger(
    private val dao: OdographDao,
    private val capacityKwh: Double,
    private val homeRateInr: Double,
    private val outsideRateInr: Double
) {

    /** What a batch of frames did to the ledger, so the caller can prompt the driver. */
    sealed interface Change {
        data object None : Change
        /** A fresh session opened from this frame; the driver may pre-price a fast one. */
        data class Opened(val event: ChargeEventEntity) : Change
        /** A session closed and was priced; a fast one may be worth correcting with the real bill. */
        data class Closed(val event: ChargeEventEntity) : Change
        /** A charge that stopped and started again where it was carries on as the same session. */
        data class Resumed(val event: ChargeEventEntity) : Change
    }

    fun observe(
        charging: Boolean?,
        socPercent: Double?,
        powerKw: Double?,
        now: Long,
        lastKnownSoc: Double? = null,
        odometerKm: Double? = null
    ): Change {
        var open = dao.openChargeEvent()
        val sampleAbove = powerKw != null && powerKw >= BatteryMath.FAST_CHARGE_KW

        // A stale row is only worth closing when the car is not (or no longer) charging: the box
        // died and woke to find the charge over. If the car still says it is charging, the gap is
        // just missing frames and the session lives on — the SOC swing will book the sleep.
        if (open != null && charging != true && isStale(open, now)) {
            close(open, now, socPercent)
            open = null
        }

        if (charging == true) {
            if (open == null) {
                resumable(now, odometerKm)?.let { last ->
                    dao.reopenChargeEvent(last.id)
                    // Open again, so this frame advances it like any other charging frame.
                    observe(charging, socPercent, powerKw, now, lastKnownSoc, odometerKm)
                    return Change.Resumed(dao.chargeEventById(last.id) ?: last)
                }
                // Anchor the start to the last charge level actually recorded, not to whatever the
                // SOC had climbed to by the time the box woke. The box sleeps between trips, so a
                // charge begun at 51% is first seen at 90%: the pre-wake 51 -> 90 is real charge and
                // belongs to this session or it is lost. SOC only rises by charging, so a last-known
                // level below the current one is where this fill began.
                val start = if (socPercent != null && lastKnownSoc != null && lastKnownSoc < socPercent)
                    lastKnownSoc else socPercent
                val openEnergy = if (start != null && socPercent != null)
                    BatteryMath.round2(BatteryMath.rechargeEnergyKwh(start, socPercent, capacityKwh))
                else 0.0
                val event = ChargeEventEntity(
                    startTime = now,
                    startSoc = start,
                    endTime = now,
                    endSoc = socPercent,
                    energyKwh = openEnergy,
                    peakPowerKw = powerKw?.coerceAtLeast(0.0),
                    samplesTotal = if (powerKw != null) 1 else 0,
                    samplesAbove = if (sampleAbove) 1 else 0
                )
                val id = dao.insertChargeEvent(event)
                return Change.Opened(event.copy(id = id))
            }
            // The SOC may be missing (a frame without SOC is worthless as energy evidence) but the
            // power reading is still evidence of the charger's speed, so it is tallied regardless.
            val energy = if (socPercent == null) {
                open.energyKwh
            } else {
                BatteryMath.round2(BatteryMath.rechargeEnergyKwh(open.startSoc, socPercent, capacityKwh))
            }
            val peak = maxOf(
                open.peakPowerKw ?: 0.0,
                powerKw?.coerceAtLeast(0.0) ?: 0.0
            )
            val samplesTotal = open.samplesTotal + if (powerKw != null) 1 else 0
            val samplesAbove = open.samplesAbove + if (sampleAbove) 1 else 0
            dao.advanceChargeEvent(
                open.id, endTime = now, endSoc = socPercent,
                energyKwh = energy, peakPowerKw = peak,
                samplesTotal = samplesTotal, samplesAbove = samplesAbove
            )
            return Change.None
        }

        // The car now says it is not charging. That ends the session for now; if charging picks up
        // again before the car has moved, [resumable] carries the same session on. If there was
        // no open session it is a nop.
        if (open != null) return close(open, now, socPercent)
        return Change.None
    }

    /**
     * Ends an open session because the car started driving, whatever the last telematics frame
     * said. A moving car physically cannot be charging, so motion is as authoritative an end as
     * "not charging" — and it works even when the MG link is down and the goodbye frame never
     * arrives. The closing SOC is the last one the car reported, so the energy the box saw is
     * still booked.
     */
    fun endByDriving(now: Long): Change {
        val open = dao.openChargeEvent() ?: return Change.None
        return close(open, now, open.endSoc)
    }

    /**
     * Books energy that arrived while nobody was watching.
     *
     * Everything above this needs frames to work with, and on this car there usually are none.
     * The box is powered by the vehicle, so it switches off at exactly the moment the vehicle gets
     * plugged in; a fill that runs to 100% overnight produces no frames and therefore no session,
     * and the pack is simply fuller in the morning with nothing to explain it.
     *
     * So the state of charge is checked against what the ledger can account for, every time the
     * car says anything at all. A car sitting at 80% after a session that ended at 60%, with no
     * drive in between, is not a puzzle — it is forty percent of a pack that went in unwatched,
     * and it is booked. See [ChargeReconciler] for what may and may not be concluded from that.
     */
    fun reconcileWithSoc(
        /**
         * What the app knew about the pack *before* this frame, captured by the caller before the
         * frame was written.
         *
         * A parameter rather than a lookup, and the distinction is the whole feature. The poller
         * writes each frame to the battery table the instant it arrives, several steps before it
         * gets here, so a ledger that went looking for "the most recent reading" would find the
         * very frame it is being asked about — baseline and latest identical, every rise exactly
         * zero, and a reconciliation that can never once fire. It passed every test that built the
         * situation by hand and would have done nothing whatsoever on the car.
         */
        previous: ChargeReconciler.Reading?,
        socPercent: Double?,
        charging: Boolean?,
        now: Long
    ): Change {
        if (socPercent == null) return Change.None
        // A live session is the business of observe(): frames are arriving and it is already
        // advancing on them, so stepping in here would book the same energy twice.
        if (charging == true) return Change.None
        if (previous == null) return Change.None

        val latest = dao.latestChargeEvent()
        val session = latest?.let {
            ChargeReconciler.Session(
                id = it.id,
                endSoc = it.endSoc,
                endedAt = it.endTime ?: it.startTime,
                open = it.kind == null
            )
        }
        val driven = session?.let { dao.distanceBetween(it.endedAt, now) } ?: 0.0

        return when (
            val action = ChargeReconciler.reconcile(
                lastKnown = previous,
                latest = ChargeReconciler.Reading(socPercent, now),
                lastSession = session,
                drivenSinceM = driven
            )
        ) {
            ChargeReconciler.Action.Nothing -> Change.None

            is ChargeReconciler.Action.Extend -> {
                val row = dao.chargeEventById(action.sessionId) ?: return Change.None
                val energy = BatteryMath.round2(
                    BatteryMath.rechargeEnergyKwh(row.startSoc, action.toSoc, capacityKwh)
                )
                dao.extendReconstructed(action.sessionId, action.at, action.toSoc, energy)
                reprice(action.sessionId)
                Change.Closed(
                    row.copy(endTime = action.at, endSoc = action.toSoc, energyKwh = energy)
                )
            }

            is ChargeReconciler.Action.Record -> {
                val energy = BatteryMath.round2(
                    BatteryMath.rechargeEnergyKwh(action.fromSoc, action.toSoc, capacityKwh)
                )
                // No power was ever measured, so there is no evidence of speed and no honest way
                // to call it fast. Slow is not a guess dressed up as a fact: it is what an
                // unwatched fill overwhelmingly is on this car, and it is the cheaper assumption,
                // so an error here understates a bill rather than inventing one.
                val kind = ChargeKind.SLOW
                val event = ChargeEventEntity(
                    startTime = action.from,
                    startSoc = action.fromSoc,
                    endTime = action.to,
                    endSoc = action.toSoc,
                    energyKwh = energy,
                    kind = kind.ordinal,
                    costInr = BatteryMath.round2(energy * homeRateInr),
                    reconstructed = true
                )
                val id = dao.insertChargeEvent(event)
                Change.Closed(event.copy(id = id))
            }
        }
    }

    /** Re-prices a session whose energy has changed, using the kind it was already given. */
    private fun reprice(id: Long) {
        val row = dao.chargeEventById(id) ?: return
        val kind = row.kind ?: ChargeKind.SLOW.ordinal
        val entered = BatteryMath.sessionCostInr(
            row.energyKwh, row.deliveredKwh, row.enteredRateInr, row.enteredBillInr, row.gstRatePct
        )
        val cost = BatteryMath.round2(
            if (kind == ChargeKind.FAST.ordinal) entered ?: row.energyKwh * outsideRateInr
            else entered ?: row.energyKwh * homeRateInr
        )
        dao.closeChargeEvent(id, kind, cost)
    }

    /**
     * The session a charge starting [now] is really the rest of, or null when it is a charge of
     * its own.
     *
     * The box closes a session the moment the car stops saying it is charging, and the car says
     * that for reasons that are not the end of a charge: the driver getting in, a charger pausing,
     * a session the station restarts. The 1 Nov 2026 fast charge was booked as two, and the bill
     * entered for the first half priced only that half while the second was charged again at the
     * default rate. What makes it one charge is that the car never moved, and the car's own
     * odometer is the evidence: the same reading now as when the last session ended, a little
     * while ago. Without that evidence the two stay apart, as they always have.
     */
    private fun resumable(now: Long, odometerKm: Double?): ChargeEventEntity? {
        if (odometerKm == null) return null
        val last = dao.latestChargeEvent() ?: return null
        if (last.kind == null || last.reconstructed) return null
        val ended = last.endTime ?: return null
        if (now - ended > BatteryMath.CHARGE_REJOIN_GAP_MS) return null
        val then = dao.carOdoKmAt(ended) ?: return null
        return last.takeIf { kotlin.math.abs(odometerKm - then) < BatteryMath.CHARGE_REJOIN_MAX_MOVED_KM }
    }

    private fun isStale(open: ChargeEventEntity, now: Long): Boolean =
        now - (open.endTime ?: open.startTime) > BatteryMath.CHARGE_SESSION_GAP_MS

    /**
     * Closes an open session, taking the closing frame's SOC so a charge whose final frames were
     * slept through still books its real energy. Classifies it from the consistent power evidence
     * and prices it, so the row becomes a billed fill that later drives can draw their rate from.
     * A rate or bill the driver already entered into the open session wins over the default rate.
     */
    private fun close(open: ChargeEventEntity, now: Long, closingSoc: Double?): Change.Closed {
        val endSoc = closingSoc ?: open.endSoc
        val energy = if (open.startSoc != null && endSoc != null) {
            BatteryMath.round2(BatteryMath.rechargeEnergyKwh(open.startSoc, endSoc, capacityKwh))
        } else {
            open.energyKwh
        }
        val peak = open.peakPowerKw ?: 0.0
        val kind = BatteryMath.chargeKind(
            peak, energy, open.startTime, now,
            open.samplesTotal, open.samplesAbove
        )
        val entered = BatteryMath.sessionCostInr(energy, open.deliveredKwh, open.enteredRateInr, open.enteredBillInr, open.gstRatePct)
        val cost = BatteryMath.round2(
            if (kind == ChargeKind.FAST) {
                entered ?: energy * outsideRateInr
            } else {
                // A rate entered expecting a fast charge means nothing on a slow one; the grid rate
                // the driver configured is the truth for home charging.
                energy * homeRateInr
            }
        )
        val closed = open.copy(
            endTime = now, endSoc = endSoc, energyKwh = energy, kind = kind.ordinal, costInr = cost
        )
        dao.advanceChargeEvent(
            open.id, endTime = now, endSoc = endSoc, energyKwh = energy, peakPowerKw = peak,
            samplesTotal = open.samplesTotal, samplesAbove = open.samplesAbove
        )
        dao.closeChargeEvent(open.id, kind.ordinal, cost)
        return Change.Closed(closed)
    }
}