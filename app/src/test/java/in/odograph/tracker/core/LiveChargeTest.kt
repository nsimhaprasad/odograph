package `in`.odograph.tracker.core

import `in`.odograph.tracker.data.BatteryEntity
import `in`.odograph.tracker.data.ChargeEventEntity
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.Test

/**
 * The live charge dashboard, worked out from what is on disk.
 *
 * The figures are the real fast charge of 18 Oct 2026: plugged in at 10:26:15 at 21%, and three
 * frames the box caught — 10:28:21 (21%), 10:38:53 (38%) and 10:44:09 (46%) — at about 53 kW,
 * with the car counting down 67, 57 and 52 minutes. The box is powered by the car and can go off
 * and on any number of times in a charge, so nothing here may depend on it having stayed on: every
 * figure has to come out right from whichever frames happen to be there.
 */
class LiveChargeTest {

    private val cap = BatteryMath.DEFAULT_CAPACITY_KWH
    private val tariff = LiveCharge.Tariff(homeRateInr = 8.0, outsideRateInr = 25.0, gstRatePct = 18.0)

    private val plugIn = 1_792_299_375_000L   // 10:26:15, the car's own start
    private val f1 = 1_792_299_501_000L       // 10:28:21
    private val f2 = 1_792_300_133_000L       // 10:38:53
    private val f3 = 1_792_300_449_000L       // 10:44:09
    private val min = 60_000L

    private fun frame(
        t: Long, soc: Double, kw: Double? = 52.9, elapsedS: Int? = ((t - plugIn) / 1000).toInt(),
        leftMin: Int? = null, charging: Boolean = true, rangeKm: Double? = null
    ) = BatteryEntity(
        tripId = -1, t = t, socPercent = soc, charging = charging, chargingPowerKw = kw,
        workingVoltage = 335.0, workingCurrent = 157.9, chargeTimeRemainingMin = leftMin,
        chargeElapsedS = elapsedS, rangeKm = rangeKm
    )

    /** The ledger's open row: first seen at [f1], from the level before the plug went in. */
    private fun session(
        startSoc: Double? = 21.0, rate: Double? = null, gst: Double? = null, bill: Double? = null
    ) = ChargeEventEntity(
        id = 22, startTime = f1, startSoc = startSoc, endTime = f3, endSoc = 46.0,
        peakPowerKw = 53.4, samplesTotal = 3, samplesAbove = 3,
        enteredRateInr = rate, gstRatePct = gst, enteredBillInr = bill
    )

    private val today = listOf(
        frame(f1, 21.0, leftMin = 67, rangeKm = 88.0),
        frame(f2, 38.0, leftMin = 57, rangeKm = 159.0),
        frame(f3, 46.0, leftMin = 52, rangeKm = 196.0)
    )

    private fun view(
        frames: List<BatteryEntity> = today,
        s: ChargeEventEntity = session(),
        now: Long = f3 + 30_000L,
        kmPerKwh: Double? = 6.4
    ) = LiveCharge.build(s, frames, now, cap, tariff, kmPerKwh)!!

    // ---------------------------------------------------------------- when and from where

    @Test
    fun `the charge started when the car says, not when the box first saw it`() {
        assertThat(view().startedAt).isEqualTo(plugIn)
    }

    @Test
    fun `with no car clock the start is when the box first saw it`() {
        val noClock = today.map { it.copy(chargeElapsedS = null) }
        assertThat(view(frames = noClock).startedAt).isEqualTo(f1)
    }

    @Test
    fun `added energy runs from the level before plug-in to the latest reading`() {
        val v = view()
        assertThat(v.startSoc).isEqualTo(21.0)
        assertThat(v.soc).isEqualTo(46.0)
        assertThat(v.addedKwh).isCloseTo(0.25 * cap, within(0.01))
    }

    /**
     * The box saw 10:28, went off, and woke at 10:44. One frame either side of a gap is all it has,
     * and the picture must be the same one it would have drawn having watched throughout.
     */
    @Test
    fun `the box going off and on mid-charge still gives one consistent picture`() {
        val v = view(frames = listOf(today[0], today[2]))
        assertThat(v.startedAt).isEqualTo(plugIn)
        assertThat(v.soc).isEqualTo(46.0)
        assertThat(v.addedKwh).isCloseTo(0.25 * cap, within(0.01))
        assertThat(v.gaps).containsExactly(LiveCharge.Gap(f1, f3))
    }

    @Test
    fun `a box that woke only now still knows when the charge began`() {
        val v = view(frames = listOf(today[2]), s = session().copy(startTime = f3))
        assertThat(v.startedAt).isEqualTo(plugIn)
        assertThat(v.gaps).containsExactly(LiveCharge.Gap(plugIn, f3))
    }

    @Test
    fun `only charging frames count, oldest first`() {
        val parkedBefore = frame(f1 - 20 * min, 21.0, kw = 0.0, charging = false)
        val v = view(frames = listOf(today[2], parkedBefore, today[0], today[1]))
        assertThat(v.points.map { it.t }).containsExactly(f1, f2, f3)
    }

    // ---------------------------------------------------------------- when it ends

    @Test
    fun `the end is the car's own estimate, counted from its frame`() {
        val v = view(now = f3 + 10 * min)
        assertThat(v.endsAt).isEqualTo(f3 + 52 * min)
        assertThat(v.endFromCar).isTrue()
        assertThat(v.minutesLeft).isEqualTo(42)
    }

    @Test
    fun `time left never goes below zero`() {
        assertThat(view(now = f3 + 90 * min).minutesLeft).isEqualTo(0)
    }

    @Test
    fun `without the car's estimate the end is worked out from the charging speed`() {
        val v = view(frames = listOf(frame(f3, 50.0, kw = 50.0, leftMin = null)))
        // Half the pack at 50 kW is 26.45 kWh, about 32 minutes.
        assertThat(v.endFromCar).isFalse()
        assertThat((v.endsAt!! - f3) / 60_000.0).isCloseTo(31.7, within(0.2))
    }

    @Test
    fun `no speed and no estimate gives no end time`() {
        val v = view(frames = listOf(frame(f3, 50.0, kw = 0.0, leftMin = null)))
        assertThat(v.endsAt).isNull()
        assertThat(v.minutesLeft).isNull()
    }

    // ---------------------------------------------------------------- what it costs

    @Test
    fun `a fast charge with no price entered is costed at the outside rate`() {
        val v = view()
        assertThat(v.fast).isTrue()
        assertThat(v.rateEntered).isFalse()
        assertThat(v.ratePerKwhInr).isEqualTo(25.0)
        assertThat(v.costSoFarInr).isCloseTo(0.25 * cap * 25.0, within(0.01))
        assertThat(v.costAtFullInr!!).isCloseTo(0.79 * cap * 25.0, within(0.01))
    }

    @Test
    fun `a slow charge is costed at the home rate`() {
        // The same 25% at a home socket's 3.3 kW: four hours, not eighteen minutes.
        val hours = 3_600_000L
        val slow = listOf(
            frame(plugIn + 2 * hours, 33.0, kw = 3.3),
            frame(plugIn + 4 * hours, 46.0, kw = 3.3)
        )
        val s = session().copy(startTime = plugIn + 2 * hours, peakPowerKw = 3.3, samplesAbove = 0)
        val v = view(frames = slow, s = s, now = plugIn + 4 * hours)
        assertThat(v.fast).isFalse()
        assertThat(v.ratePerKwhInr).isEqualTo(8.0)
    }

    @Test
    fun `a tariff entered for this charge wins, with GST on top`() {
        val v = view(s = session(rate = 20.0, gst = 18.0))
        assertThat(v.rateEntered).isTrue()
        assertThat(v.ratePerKwhInr).isCloseTo(23.6, within(0.001))
    }

    @Test
    fun `a bill entered for this charge is the cost`() {
        val v = view(s = session(bill = 900.0))
        assertThat(v.costSoFarInr).isEqualTo(900.0)
        assertThat(v.costAtFullInr).isEqualTo(900.0)
    }

    // ---------------------------------------------------------------- how it is going

    @Test
    fun `a reading more than a few minutes old is marked stale`() {
        assertThat(view(now = f3 + 1 * min).stale).isFalse()
        assertThat(view(now = f3 + 5 * min).stale).isTrue()
    }

    @Test
    fun `average speed is the energy added over the time since the car began`() {
        // 13.2 kWh over 17 min 54 s.
        assertThat(view().averageKw!!).isCloseTo(44.3, within(0.1))
    }

    @Test
    fun `peak speed is the highest the charge has reached`() {
        assertThat(view().peakKw).isEqualTo(53.4)
    }

    @Test
    fun `range added per hour is the charging speed at the car's mileage`() {
        assertThat(view().rangeKmPerHour!!).isCloseTo(52.9 * 6.4, within(0.01))
        assertThat(view(kmPerKwh = null).rangeKmPerHour).isNull()
    }

    @Test
    fun `the latest frame supplies speed, volts, amps and the car's range`() {
        val v = view()
        assertThat(v.powerKw).isEqualTo(52.9)
        assertThat(v.voltage).isEqualTo(335.0)
        assertThat(v.current).isEqualTo(157.9)
        assertThat(v.carRangeKm).isEqualTo(196.0)
    }
}
