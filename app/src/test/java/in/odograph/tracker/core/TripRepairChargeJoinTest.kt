package `in`.odograph.tracker.core

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import `in`.odograph.tracker.core.BatteryMath.ChargeKind
import `in`.odograph.tracker.data.BatteryEntity
import `in`.odograph.tracker.data.ChargeEventEntity
import `in`.odograph.tracker.data.OdographDao
import `in`.odograph.tracker.data.OdographDb
import `in`.odograph.tracker.data.PriceReminderEntity
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Putting back together a charge the box booked as two.
 *
 * Written against sessions 32 and 33 on the real box, 1 Nov 2026 at a fast charger: 51→83% from
 * 08:11 to 08:22, priced by the driver at ₹437 for the whole bill, then 83→97% from 08:34 to 08:43,
 * priced again at the default ₹25 a unit. The odometer read the same throughout.
 */
@RunWith(RobolectricTestRunner::class)
class TripRepairChargeJoinTest {

    private lateinit var db: OdographDb
    private val dao: OdographDao get() = db.dao()
    private val capacity = BatteryMath.DEFAULT_CAPACITY_KWH
    private val home = 8.0
    private val outside = 25.0

    private val at0811 = 1_793_500_860_000L
    private val at0822 = 1_793_501_520_000L
    private val at0834 = 1_793_502_240_000L
    private val at0843 = 1_793_502_780_000L

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(), OdographDb::class.java
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() = db.close()

    private fun energy(from: Double, to: Double) =
        BatteryMath.round2(BatteryMath.rechargeEnergyKwh(from, to, capacity))

    private fun fill(
        start: Long, end: Long, from: Double, to: Double, cost: Double, bill: Double? = null,
        kind: ChargeKind = ChargeKind.FAST
    ) = dao.insertChargeEvent(
        ChargeEventEntity(
            startTime = start, endTime = end, startSoc = from, endSoc = to, energyKwh = energy(from, to),
            peakPowerKw = 30.0, samplesTotal = 4, samplesAbove = 4, enteredBillInr = bill,
            kind = kind.ordinal, costInr = cost, placeId = 12
        )
    )

    private fun odometer(t: Long, km: Double) =
        dao.insertBattery(BatteryEntity(tripId = -1, t = t, socPercent = 80.0, odometerKm = km))

    private fun join() = TripRepair.joinInterruptedCharges(dao, capacity, home, outside)

    @Test
    fun `the 1 Nov charge booked as two is one charge again, at the bill that was paid`() {
        val first = fill(at0811, at0822, 51.0, 83.0, cost = 437.0, bill = 437.0)
        fill(at0834, at0843, 83.0, 97.0, cost = 180.5)
        odometer(at0822, 21_212.0)
        odometer(at0834, 21_212.0)

        assertThat(join()).isEqualTo(1)

        val s = dao.allChargeEvents().single()
        assertThat(s.id).isEqualTo(first)
        assertThat(s.startTime).isEqualTo(at0811)
        assertThat(s.endTime).isEqualTo(at0843)
        assertThat(s.startSoc).isEqualTo(51.0)
        assertThat(s.endSoc).isEqualTo(97.0)
        assertThat(s.energyKwh).isEqualTo(energy(51.0, 97.0))
        assertThat(s.kind).isEqualTo(ChargeKind.FAST.ordinal)
        assertThat(s.costInr).isEqualTo(437.0)
        assertThat(s.samplesTotal).isEqualTo(8)
    }

    /**
     * The timestamps exactly as the box holds them. A frame takes its time from the GPS fix,
     * rounded to the second, and the session from the poll, so the second half's first frame
     * (08:34:38.000) lands 58 ms after the session it opened (08:34:37.942). Build 89 looked for
     * a reading up to the session's start, found none, and left the pair apart.
     */
    @Test
    fun `the second half's first frame may be stamped just after the session it opened`() {
        val first = dao.insertChargeEvent(
            ChargeEventEntity(
                startTime = 1_793_500_862_151L, endTime = 1_793_501_537_000L, startSoc = 51.0, endSoc = 83.0,
                energyKwh = 16.51, peakPowerKw = 53.3, samplesTotal = 6, samplesAbove = 6,
                enteredBillInr = 437.0, kind = ChargeKind.FAST.ordinal, costInr = 437.0, placeId = 12
            )
        )
        dao.insertChargeEvent(
            ChargeEventEntity(
                startTime = 1_793_502_277_942L, endTime = 1_793_502_807_653L, startSoc = 83.0, endSoc = 97.0,
                energyKwh = 7.22, peakPowerKw = 26.9, samplesTotal = 3, samplesAbove = 2,
                kind = ChargeKind.FAST.ordinal, costInr = 180.5, placeId = 12
            )
        )
        odometer(1_793_501_444_000L, 25_029.6)
        odometer(1_793_502_278_000L, 25_029.6)
        // The drive away: the car's first frames after the charge, the odometer moving.
        odometer(1_793_502_815_000L, 25_029.9)

        assertThat(join()).isEqualTo(1)
        val s = dao.allChargeEvents().single()
        assertThat(s.id).isEqualTo(first)
        assertThat(s.endSoc).isEqualTo(97.0)
        assertThat(s.costInr).isEqualTo(437.0)
    }

    /** Neither half priced by hand: the whole is priced at the rate its kind buys, once. */
    @Test
    fun `an unpriced pair is priced as one charge`() {
        fill(at0811, at0822, 51.0, 83.0, cost = energy(51.0, 83.0) * outside)
        fill(at0834, at0843, 83.0, 97.0, cost = energy(83.0, 97.0) * outside)
        odometer(at0822, 21_212.0)
        odometer(at0834, 21_212.0)

        join()

        assertThat(dao.allChargeEvents().single().costInr).isEqualTo(BatteryMath.round2(energy(51.0, 97.0) * outside))
    }

    @Test
    fun `two charges with a drive between them stay two`() {
        fill(at0811, at0822, 51.0, 83.0, cost = 437.0, bill = 437.0)
        fill(at0834, at0843, 80.0, 97.0, cost = 180.5)
        odometer(at0822, 21_212.0)
        odometer(at0834, 21_219.0)

        assertThat(join()).isEqualTo(0)
        assertThat(dao.allChargeEvents()).hasSize(2)
    }

    /**
     * The car pulled away just after the first charge, came back to the charger, and plugged in
     * again. The reading that matters is the one where the second charge began, not the first
     * reading after the first one ended, which is only the start of the drive.
     */
    @Test
    fun `a drive between the two is read where the second charge began`() {
        fill(at0811, at0822, 51.0, 83.0, cost = 437.0, bill = 437.0)
        fill(at0834, at0843, 76.0, 97.0, cost = 180.5)
        odometer(at0822, 21_212.0)
        odometer(at0822 + 30_000L, 21_212.3)
        odometer(at0834 + 1_000L, 21_230.0)

        assertThat(join()).isEqualTo(0)
    }

    /** No frame carried the odometer, so nothing says the car stayed put. */
    @Test
    fun `charges the box never saw the odometer for stay as they are`() {
        fill(at0811, at0822, 51.0, 83.0, cost = 437.0, bill = 437.0)
        fill(at0834, at0843, 83.0, 97.0, cost = 180.5)

        assertThat(join()).isEqualTo(0)
        assertThat(dao.allChargeEvents()).hasSize(2)
    }

    @Test
    fun `a charge hours after the last is its own charge`() {
        fill(at0811, at0822, 51.0, 83.0, cost = 437.0, bill = 437.0)
        val later = at0822 + 5 * 3_600_000L
        fill(later, later + 600_000L, 83.0, 97.0, cost = 180.5)
        odometer(at0822, 21_212.0)
        odometer(later, 21_212.0)

        assertThat(join()).isEqualTo(0)
    }

    @Test
    fun `joining again changes nothing`() {
        fill(at0811, at0822, 51.0, 83.0, cost = 437.0, bill = 437.0)
        fill(at0834, at0843, 83.0, 97.0, cost = 180.5)
        odometer(at0822, 21_212.0)
        odometer(at0834, 21_212.0)
        join()
        val once = dao.allChargeEvents()

        assertThat(join()).isEqualTo(0)
        assertThat(dao.allChargeEvents()).isEqualTo(once)
    }

    /** A reminder to price the half that went would ask about a charge that no longer exists. */
    @Test
    fun `no reminder is left asking about the half that went`() {
        fill(at0811, at0822, 51.0, 83.0, cost = 437.0, bill = 437.0)
        val second = fill(at0834, at0843, 83.0, 97.0, cost = 180.5)
        dao.upsertReminder(PriceReminderEntity(eventId = second, raisedAt = at0843))
        odometer(at0822, 21_212.0)
        odometer(at0834, 21_212.0)

        join()

        assertThat(dao.newestPendingReminder()).isNull()
    }
}
