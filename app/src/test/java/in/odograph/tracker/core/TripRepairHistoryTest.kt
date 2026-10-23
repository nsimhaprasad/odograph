package `in`.odograph.tracker.core

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import `in`.odograph.tracker.core.BatteryMath.ChargeKind
import `in`.odograph.tracker.data.BatteryEntity
import `in`.odograph.tracker.data.ChargeEventEntity
import `in`.odograph.tracker.data.OdographDao
import `in`.odograph.tracker.data.OdographDb
import `in`.odograph.tracker.data.PointEntity
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Corrections to history the 18 Oct 2026 audit of the box's database found: rows written by
 * builds that have since been fixed, which no later close or sweep would ever revisit.
 */
@RunWith(RobolectricTestRunner::class)
class TripRepairHistoryTest {

    private lateinit var db: OdographDb
    private val dao: OdographDao get() = db.dao()
    private val cap = BatteryMath.DEFAULT_CAPACITY_KWH
    private val min = 60_000L
    private val oct10 = 1_791_620_000_000L
    private val bootClock = 1_763_175_665_825L   // 15 Nov 2025, the firmware's clock

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(), OdographDb::class.java
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() = db.close()

    private fun closedDrive(at: Long, metres: Double): Long {
        val id = dao.startTrip(at)
        dao.finishTrip(id, at + 10 * min, metres, 600, 600, 10f, 10.0, 10.0, 0.0, 0.0)
        return id
    }

    // ---------------------------------------------------------------- boot-clock phantoms

    @Test
    fun `a zero-distance drive dated on the boot clock is removed with everything under it`() {
        val phantom = dao.startTrip(bootClock)
        dao.appendPoint(PointEntity(0, phantom, bootClock, 13.11, 77.57, 0f, null, 900.0, 5f, false))
        dao.finishTrip(phantom, bootClock + 32_000L, 0.0, 32, 0, 0f, 0.0, 0.0, 0.0, 0.0)
        dao.insertBattery(BatteryEntity(tripId = phantom, t = bootClock, socPercent = 80.0))
        val real = closedDrive(oct10, 10_000.0)

        assertThat(TripRepair.removeBootClockPhantoms(dao)).isEqualTo(1)
        assertThat(dao.tripById(phantom)).isNull()
        assertThat(dao.pointsFor(phantom)).isEmpty()
        assertThat(dao.batteryRangeFor(phantom)).isEmpty()
        assertThat(dao.tripById(real)).isNotNull()
    }

    @Test
    fun `a drive that really went somewhere is kept whatever its date`() {
        val id = closedDrive(bootClock, 5_000.0)
        assertThat(TripRepair.removeBootClockPhantoms(dao)).isEqualTo(0)
        assertThat(dao.tripById(id)).isNotNull()
    }

    // ---------------------------------------------------------------- the box waking in a parked car

    /**
     * 22 Oct 2026: parking under the office, the car crept 21 m, the fix went to a cell tower and
     * the box closed a "drive" one second after the real one. Nineteen of these were in the history.
     */
    @Test
    fun `a drive that never got anywhere is removed, and its readings are kept as parked`() {
        val stub = dao.startTrip(oct10)
        dao.appendPoint(PointEntity(0, stub, oct10, 12.92, 77.65, 2.7f, null, 900.0, 5f, false))
        dao.finishTrip(stub, oct10 + 13_000L, 21.0, 13, 11, 2.7f, 1.6, 0.0, 0.0, 0.0)
        dao.insertBattery(BatteryEntity(tripId = stub, t = oct10, socPercent = 88.0))
        val real = closedDrive(oct10 + 60 * min, 30_000.0)

        assertThat(TripRepair.removeFragments(dao)).isEqualTo(1)

        assertThat(dao.tripById(stub)).isNull()
        assertThat(dao.pointsFor(stub)).isEmpty()
        assertThat(dao.batteryRangeFor(stub)).isEmpty()
        assertThat(dao.batteryBetween(oct10, oct10).map { it.tripId })
            .`as`("the charge level the box read is still a reading").containsExactly(-1L)
        assertThat(dao.tripById(real)).isNotNull()
    }

    /** The car's own counters saw it go somewhere, whatever the GPS made of it. */
    @Test
    fun `a short drive the car measured is kept`() {
        val byCar = closedDrive(oct10, 40.0)
        dao.setCarCounters(byCar, 0.3, 1.2)
        val byEnergy = closedDrive(oct10 + 60 * min, 40.0)
        dao.setChargeSummary(byEnergy, 80.0, 79.0, 0.6)

        assertThat(TripRepair.removeFragments(dao)).isZero()
        assertThat(dao.tripById(byCar)).isNotNull()
        assertThat(dao.tripById(byEnergy)).isNotNull()
    }

    @Test
    fun `a drive still open is never a fragment`() {
        val open = dao.startTrip(oct10)
        assertThat(TripRepair.removeFragments(dao)).isZero()
        assertThat(dao.tripById(open)).isNotNull()
    }

    // ---------------------------------------------------------------- fills the box woke into

    private fun resting(t: Long, soc: Double) =
        dao.insertBattery(BatteryEntity(tripId = -1, t = t, socPercent = soc, charging = false))

    private fun fill(start: Long, from: Double, to: Double, kind: ChargeKind, bill: Double? = null): Long {
        val energy = BatteryMath.round2(BatteryMath.rechargeEnergyKwh(from, to, cap))
        return dao.insertChargeEvent(
            ChargeEventEntity(
                startTime = start, endTime = start + 17 * min, startSoc = from, endSoc = to,
                energyKwh = energy, kind = kind.ordinal,
                costInr = bill ?: BatteryMath.round2(energy * if (kind == ChargeKind.FAST) 25.0 else 8.0),
                enteredBillInr = bill, gstRatePct = bill?.let { 18.0 }
            )
        )
    }

    /** 10 Oct 2026: the drive ended at 51%, the box woke into the fast charge at 90%. */
    @Test
    fun `a fill the box woke into is re-anchored to the level before the plug went in`() {
        resting(oct10, 51.0)
        val start = oct10 + 29 * min
        dao.insertBattery(BatteryEntity(tripId = -1, t = start - 500L, socPercent = 90.0, charging = true))
        val id = fill(start, 90.0, 98.0, ChargeKind.FAST, bill = 462.0)

        assertThat(TripRepair.restoreFillStarts(dao, cap, homeRateInr = 8.0, outsideRateInr = 25.0)).isEqualTo(1)

        val f = dao.chargeEventById(id)!!
        assertThat(f.startSoc).isEqualTo(51.0)
        assertThat(f.energyKwh).isCloseTo(0.47 * cap, within(0.01))
        assertThat(f.costInr).`as`("the bill is what was paid").isEqualTo(462.0)
    }

    @Test
    fun `a re-anchored fill with no price entered is costed at its kind's rate`() {
        resting(oct10, 50.0)
        val id = fill(oct10 + 60 * min, 70.0, 100.0, ChargeKind.SLOW)

        TripRepair.restoreFillStarts(dao, cap, homeRateInr = 8.0, outsideRateInr = 25.0)

        assertThat(dao.chargeEventById(id)!!.costInr!!).isCloseTo(0.5 * cap * 8.0, within(0.01))
    }

    @Test
    fun `a fill that starts where the car already was is left alone`() {
        resting(oct10, 90.0)
        fill(oct10 + 5 * min, 90.0, 98.0, ChargeKind.FAST)
        assertThat(TripRepair.restoreFillStarts(dao, cap, 8.0, 25.0)).isEqualTo(0)
    }

    /** The rise in between is already booked: re-anchoring would count it twice. */
    @Test
    fun `a fill with another fill ending in the gap before it is left alone`() {
        resting(oct10, 40.0)
        fill(oct10 + 10 * min, 40.0, 60.0, ChargeKind.SLOW)
        val second = fill(oct10 + 60 * min, 60.0, 80.0, ChargeKind.SLOW)

        assertThat(TripRepair.restoreFillStarts(dao, cap, 8.0, 25.0)).isEqualTo(0)
        assertThat(dao.chargeEventById(second)!!.startSoc).isEqualTo(60.0)
    }

    /** A level from days before says nothing about where this plug-in began. */
    @Test
    fun `a level from too long before the fill is not trusted`() {
        resting(oct10, 30.0)
        val id = fill(oct10 + 20 * 60 * min, 70.0, 90.0, ChargeKind.SLOW)
        assertThat(TripRepair.restoreFillStarts(dao, cap, 8.0, 25.0)).isEqualTo(0)
        assertThat(dao.chargeEventById(id)!!.startSoc).isEqualTo(70.0)
    }

    // ---------------------------------------------------------------- drives that sat until morning

    private fun frame(tripId: Long, t: Long, soc: Double, charging: Boolean, kw: Double = 0.0) =
        dao.insertBattery(
            BatteryEntity(tripId = tripId, t = t, socPercent = soc, charging = charging, chargingPowerKw = kw)
        )

    /**
     * 16 Sep 2026: home at 00:30, recorded until 08:03 with the car charging under the drive. The
     * drive ends at the arrival, and the overnight charge is no part of what it used.
     */
    @Test
    fun `a drive that sat until morning ends where it arrived, and so does its energy`() {
        val id = dao.startTrip(oct10)
        (0..10).forEach { i ->
            dao.appendPoint(PointEntity(0, id, oct10 + i * min, 12.97 + i * 0.0054, 77.59, 10f, null, 900.0, 5f, false))
        }
        (11..190).forEach { i ->
            dao.appendPoint(PointEntity(0, id, oct10 + i * min, 12.97 + 10 * 0.0054, 77.59, 0f, null, 900.0, 5f, false))
        }
        dao.finishTrip(id, oct10 + 190 * min, 6_000.0, 190 * 60L, 600, 10f, 10.0, 10.0, 0.0, 0.0)
        frame(id, oct10, 80.0, charging = false)
        frame(id, oct10 + 10 * min, 70.0, charging = false)
        frame(id, oct10 + 60 * min, 75.0, charging = true, kw = 3.3)
        frame(id, oct10 + 180 * min, 85.0, charging = true, kw = 3.3)
        dao.setChargeSummary(id, 80.0, 85.0, 9.9)

        assertThat(TripRepair.trimOvernightDwells(dao, cap)).isEqualTo(1)

        val t = dao.tripById(id)!!
        assertThat(t.endedAt).isEqualTo(oct10 + 11 * min)
        assertThat(t.durationS).isEqualTo(11 * 60L)
        assertThat(t.distanceM).`as`("distance was measured from the full track").isEqualTo(6_000.0)
        assertThat(t.energyKwh!!).isCloseTo(0.10 * cap, within(0.01))
        assertThat(t.socEnd).isEqualTo(70.0)
    }

    @Test
    fun `a drive already ending at its arrival is left alone`() {
        val id = dao.startTrip(oct10)
        (0..10).forEach { i ->
            dao.appendPoint(PointEntity(0, id, oct10 + i * min, 12.97 + i * 0.0054, 77.59, 10f, null, 900.0, 5f, false))
        }
        dao.appendPoint(PointEntity(0, id, oct10 + 11 * min, 13.024, 77.59, 0f, null, 900.0, 5f, false))
        dao.finishTrip(id, oct10 + 11 * min, 6_000.0, 11 * 60L, 600, 10f, 10.0, 10.0, 0.0, 0.0)

        assertThat(TripRepair.trimOvernightDwells(dao, cap)).isEqualTo(0)
    }

    // ---------------------------------------------------------------- drives that ended on a charger

    /**
     * 16 Sep 2026: a 177 km drive whose last frame was the fast charger it pulled into, closed
     * before charging frames at a drive's ends were left out. The charger's power was counted as
     * energy the drive used: 31.47 kWh for a pack that fell 27.
     */
    @Test
    fun `a drive that ended on a charger is measured again without the charge`() {
        val id = closedDrive(oct10, 177_300.0)
        frame(id, oct10, 85.0, charging = false)
        frame(id, oct10 + 150 * min, 34.0, charging = false)
        frame(id, oct10 + 156 * min, 35.0, charging = true, kw = 52.3)
        dao.setChargeSummary(id, 85.0, 35.0, 31.47)

        assertThat(TripRepair.remeasureChargerEndedDrives(dao, cap)).isEqualTo(1)

        assertThat(dao.tripById(id)!!.energyKwh!!).isCloseTo(0.51 * cap, within(0.01))
    }

    @Test
    fun `a drive with no charging at its ends keeps its energy`() {
        val id = closedDrive(oct10, 25_000.0)
        frame(id, oct10, 80.0, charging = false)
        frame(id, oct10 + 30 * min, 73.0, charging = false)
        dao.setChargeSummary(id, 80.0, 73.0, 3.9)

        assertThat(TripRepair.remeasureChargerEndedDrives(dao, cap)).isEqualTo(0)
        assertThat(dao.tripById(id)!!.energyKwh).isEqualTo(3.9)
    }
}
