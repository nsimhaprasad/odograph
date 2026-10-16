package `in`.odograph.tracker.core

import io.windsor.telematics.ChargeStatus
import io.windsor.telematics.LoginRejectedException
import io.windsor.telematics.OtpRequiredException
import io.windsor.telematics.SessionExpiredException
import io.windsor.telematics.Status

/**
 * What an MG frame means, separated from what the recorder does about it.
 *
 * The poll loop reads a frame, writes rows, moves the charge ledger on and updates the live state
 * in one pass, so the small readings the screen depends on — the charging power, which odometer to
 * believe, whether the frame carries a battery reading at all — were arithmetic buried inside a
 * suspending function that needs a database and a network. None of it could be checked without
 * running the whole loop, which is how a double-applied scale factor once clamped every 30 kW
 * public charger to SLOW and stayed clamped until someone noticed on the glass.
 *
 * As pure functions over the decoded types they can be fed the library's own captured frames.
 */
object Telematics {

    /**
     * Charging power, kW.
     *
     * The decoder has already applied the confirmed scales — `chargingVoltage` is real volts and
     * `chargingCurrent` real amps — so this is straight V × I and nothing may re-scale it. The
     * regression worth remembering: applying the raw scale factors a second time here divided
     * every reading by enough to put a 30 kW DC charger under the fast threshold.
     */
    fun chargePowerKw(ch: ChargeStatus?): Double =
        if (ch == null) 0.0 else ch.chargingVoltage * ch.chargingCurrent / 1000.0

    /**
     * The car's own dash odometer, km, or null when this frame quotes none.
     *
     * The status frame is preferred and the charging frame stands in, because a normal MG frame
     * carries an odometer in one or the other — which is what makes anchoring to the dash viable
     * rather than a calibration exercise. See [Odometer.adoptCarOdo].
     */
    fun carOdometerKm(status: Status): Double? = status.odometerKm ?: status.charge?.odometerKm

    /**
     * Whether this frame carries a real battery reading.
     *
     * A charging block without a SOC is not charge data, it is noise — recording it would make a
     * battery-less drive look instrumented and would let a null SOC through into the energy
     * arithmetic. Both the battery row and every derived readout gate on this.
     */
    fun hasBatteryReading(ch: ChargeStatus?): Boolean = ch?.soc != null

    /**
     * The car's own remaining-range estimate, km, or null when it quotes none.
     *
     * Treated as nullable on purpose even though the decoded field is not: a frame that has no
     * charge block at all has no range either, and a zero is the car saying "empty", not "unknown".
     */
    fun carRangeKm(ch: ChargeStatus?): Double? = ch?.rangeKm

    /**
     * What a full charge would carry, km, extrapolated from the car's own quote at this SOC.
     *
     * Only honest while the box has too few instrumented drives to measure efficiency itself; once
     * it can, [BatteryMath.rangeAtFullKwh] supersedes this. Guarded against a zero SOC, where the
     * extrapolation is a division by zero rather than an estimate.
     */
    fun carRangeAtFullKm(ch: ChargeStatus?): Double? {
        val soc = ch?.soc ?: return null
        val range = ch.rangeKm
        return if (soc > 0.0) range / soc * 100.0 else null
    }

    /**
     * What this frame implies the pack holds, kWh: stored energy over the percentage it represents.
     *
     * A decode check, NOT a way to discover the car's capacity, and the difference has already
     * caused one wrong conclusion. Every frame should agree on this figure whatever charge level it
     * was captured at; when they stop agreeing, the SOC or energy field has drifted off its bit
     * offset. That is all it is good for.
     *
     * It must never configure [BatteryMath.DEFAULT_CAPACITY_KWH] or `Settings.batteryCapacityKwh`.
     * The library's golden frames come from another owner's Windsor (their fixture set is tagged
     * `haos-mg-ismart-india`) and imply ~37 kWh, while this project's car is the 52.9 kWh Pro —
     * so a figure derived this way from someone else's capture would have silently rewritten every
     * energy and cost figure by a factor of 1.4. The car does not transmit its own capacity at all:
     * the library's BatteryCapacityTest confirms the `totalBatteryCapacityKwh` presence bit is
     * clear in every captured frame. Capacity is configuration, not telemetry.
     *
     * Null at a zero SOC, where the division says nothing.
     */
    fun impliedCapacityKwh(ch: ChargeStatus?): Double? {
        val soc = ch?.soc ?: return null
        return if (soc > 0.0) ch.batteryEnergyKwh / soc * 100.0 else null
    }

    /**
     * The pack size the car implies, taken across many frames rather than one.
     *
     * The single-frame version above answers whether a decode is sane. This answers what the pack
     * actually is — the only route to that figure on this vehicle, which a live poll confirmed
     * sends no capacity field at all. One frame cannot settle it: the charge level arrives as a
     * whole percent, so a lone reading at 73% carries half a percent of rounding, which on this
     * pack is a third of a kilowatt-hour.
     *
     * The median, because the error is a rounding artefact rather than noise around a true value —
     * a mean would faithfully average the rounding along with the measurement.
     */
    fun impliedPackKwh(clues: List<Pair<Double, Double>>, minReadings: Int = 5): Double? {
        val packs = clues.mapNotNull { (soc, held) ->
            if (soc > 0.0 && held > 0.0) held / soc * 100.0 else null
        }.filter { it.isFinite() && it in 20.0..120.0 }
        if (packs.size < minReadings) return null
        val sorted = packs.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2.0
    }

    /**
     * Whether a poll failure means the saved session is no longer any good, as against a passing
     * outage that the next poll will ride out.
     *
     * The telematics library surfaces a refused token in the message — an invalid TAP session, or
     * an HTTP 401/403 — and as two explicit types: [LoginRejectedException] from the sign-in path,
     * and [SessionExpiredException] when the account has been signed in on another device (MG keeps
     * one session per account, so opening the iSMART phone app ends the box's). Everything else
     * (connect/read timeouts, DNS, 5xx) is transport, and the token is still perfectly valid;
     * forgetting it over those is what drove the repeated-login loop that MG answers with an OTP
     * challenge.
     */
    fun isSessionRejection(e: Throwable): Boolean {
        if (e is LoginRejectedException || e is SessionExpiredException) return true
        val m = (e.message ?: "") + " | " + (e.cause?.message ?: "")
        return "session is invalid" in m || "HTTP 401" in m || "HTTP 403" in m
    }

    /** What the poller does after a failed round. */
    enum class FailureAction {
        /** A passing outage: keep the session and try again once the backoff has passed. */
        RETRY_LATER,

        /** The server dropped the session: forget it and sign in once, now. */
        SIGN_IN_AGAIN,

        /**
         * MG wants the code it texted. Signing in again without it texts a new code and voids the
         * one on its way, so nothing more goes out until the driver types it.
         */
        ASK_FOR_CODE,

        /** MG refused the credentials themselves. The same ones cannot succeed; wait for new ones. */
        STOP_UNTIL_NEW_CREDENTIALS
    }

    /**
     * What a failure means for the next round. Sign-in refusals come first: [isSessionRejection]
     * counts them as a dead session too, but signing in again with credentials MG has just refused
     * is a stream of failed logins — the quickest way to a locked account. A refusal straight after
     * the driver typed a code is a mistyped code, not a wrong password, so it asks again.
     */
    fun failureAction(e: Throwable, afterTypedCode: Boolean = false): FailureAction = when {
        e is OtpRequiredException -> FailureAction.ASK_FOR_CODE
        e is LoginRejectedException ->
            if (afterTypedCode) FailureAction.ASK_FOR_CODE else FailureAction.STOP_UNTIL_NEW_CREDENTIALS
        isSessionRejection(e) -> FailureAction.SIGN_IN_AGAIN
        else -> FailureAction.RETRY_LATER
    }
}
