package `in`.odograph.tracker.record

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import `in`.odograph.tracker.core.BatteryMath
import `in`.odograph.tracker.core.MgFixtures
import `in`.odograph.tracker.core.SpeedRange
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
 * The figures the driving screen shows, worked out from one frame.
 *
 * This was the middle of the telematics poll and had no test at all; the only way to see what it
 * did was to drive. Now the same arithmetic runs over an in-memory history.
 */
@RunWith(RobolectricTestRunner::class)
class LiveRangeReadoutTest {

    private lateinit var db: OdographDb
    private val dao: OdographDao get() = db.dao()
    private val capacity = 52.9

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(), OdographDb::class.java
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() = db.close()

    /** A closed drive of [km] that used [kwh], started at [at]. */
    private fun closedDrive(at: Long, km: Double, kwh: Double): Long {
        val id = dao.startTrip(at)
        dao.appendPoint(PointEntity(0, id, at, 12.9700, 77.5900, 0f, null, 900.0, 5f, false))
        dao.appendPoint(
            PointEntity(0, id, at + 600_000L, 12.9700 + km / 111.32, 77.5900, 15f, null, 900.0, 5f, false)
        )
        TripRecovery.close(dao, id)
        dao.setChargeSummary(id, 80.0, 70.0, kwh)
        return id
    }

    private fun readout(tripId: Long, distanceM: Double, energy: Double?, soc: Double = 60.0) =
        LiveRangeReadout.compute(
            dao, tripId, distanceM, soc, MgFixtures.charge(soc = soc, rangeKm = 200.0),
            capacity, accuracy = null, energy = energy
        )

    /**
     * Below the gate the app has nothing of its own to say and quotes the car. That is not a
     * fallback for a failure; it is the honest answer while there is no history.
     */
    @Test
    fun `with too few drives the car's own range at full is quoted`() {
        val open = dao.startTrip(5_000_000L)

        val r = readout(open, 4_000.0, energy = 0.7)

        // The car's range at full: 200 km at 60% -> 333 km.
        assertThat(r.rangeAtFullKm!!).isCloseTo(200.0 / 0.6, within(1.0))
        assertThat(r.smartRangeKm).isNull()
    }

    @Test
    fun `with enough drives the range comes from what those drives cost`() {
        // Five drives at 16 kWh/100km: 25 km for 4 kWh each.
        repeat(BatteryMath.MIN_TRIPS_FOR_REAL_ESTIMATE) {
            closedDrive(1_000_000L + it * 3_600_000L, km = 25.0, kwh = 4.0)
        }
        val open = dao.startTrip(90_000_000L)

        // The live drive is on the same rate, so it does not move the estimate.
        val r = readout(open, 10_000.0, energy = 1.6)

        assertThat(r.rangeAtFullKm!!).isCloseTo(capacity / 16.0 * 100.0, within(2.0))
        assertThat(r.smartRangeKm!!).isCloseTo(capacity * 0.6 / 16.0 * 100.0, within(2.0))
    }

    @Test
    fun `this drive's own mileage is what it has done over what it has used`() {
        val open = dao.startTrip(5_000_000L)

        val r = readout(open, 8_000.0, energy = 1.0)

        assertThat(r.kmPerKwh!!).isCloseTo(8.0, within(0.01))
    }

    @Test
    fun `no energy yet means no mileage and no cost, not zero`() {
        val open = dao.startTrip(5_000_000L)

        val r = readout(open, 3_000.0, energy = null)

        assertThat(r.kmPerKwh).isNull()
        assertThat(r.tripCostInr).isNull()
    }

    /**
     * Priced as the archive will price it: from the fills that preceded the drive, not from a
     * flat tariff. The same function bills both, so the two cannot disagree.
     */
    @Test
    fun `the running cost is billed from the fills before the drive`() {
        // One fill before the drive: 10 kWh for 80 rupees. Classified, because a session with no
        // kind is one the ledger has not finished with, and fillsBefore rightly ignores it.
        dao.insertChargeEvent(
            ChargeEventEntity(
                startTime = 1_000_000L, endTime = 2_000_000L, startSoc = 50.0, endSoc = 70.0,
                energyKwh = 10.0, costInr = 80.0, kind = 0
            )
        )
        val open = dao.startTrip(5_000_000L)

        val r = readout(open, 10_000.0, energy = 2.0)

        assertThat(r.tripCostInr!!).isCloseTo(16.0, within(0.01))
    }

    // ------------------------------------------------- the prediction holds still

    /**
     * The 200-to-400 ride. Two kilometres in, on one counter tick, this drive's own rate is
     * 5 kWh/100km; a kilometre later, on one charge-level step, it is 26. Neither may move the
     * prediction, because neither is a measurement yet.
     */
    @Test
    fun `a drive's first kilometres do not move the prediction`() {
        repeat(BatteryMath.MIN_TRIPS_FOR_REAL_ESTIMATE) {
            closedDrive(1_000_000L + it * 3_600_000L, km = 25.0, kwh = 4.0)
        }
        val open = dao.startTrip(90_000_000L)
        val before = readout(open, 0.0, energy = null).rangeAtFullKm!!

        val tick = readout(open, 2_000.0, energy = 0.1).rangeAtFullKm!!
        val step = readout(open, 3_000.0, energy = 0.52).rangeAtFullKm!!

        assertThat(tick).isCloseTo(before, within(0.5))
        assertThat(step).isCloseTo(before, within(0.5))
    }

    /** Once it is a sample it joins — weighted by its distance, so it nudges rather than swings. */
    @Test
    fun `a drive that has gone far enough joins the prediction, gently`() {
        repeat(BatteryMath.MIN_TRIPS_FOR_REAL_ESTIMATE) {
            closedDrive(1_000_000L + it * 3_600_000L, km = 25.0, kwh = 4.0)
        }
        val open = dao.startTrip(90_000_000L)
        val before = readout(open, 0.0, energy = null).rangeAtFullKm!!

        // 10 km at 20 kWh/100km against a history at 16: thirstier, so a little less range.
        val after = readout(open, 10_000.0, energy = 2.0).rangeAtFullKm!!

        assertThat(after).isLessThan(before)
        assertThat(after / before).isGreaterThan(0.95)
    }

    /**
     * Between trips the prediction is still ours. Dropping it left the car's own quote on the
     * glass, which is what made the figure jump at every stop.
     */
    @Test
    fun `with no trip open the app still quotes its own range`() {
        repeat(BatteryMath.MIN_TRIPS_FOR_REAL_ESTIMATE) {
            closedDrive(1_000_000L + it * 3_600_000L, km = 25.0, kwh = 4.0)
        }

        val r = readout(tripId = -1L, distanceM = 0.0, energy = null)

        assertThat(r.rangeAtFullKm!!).isCloseTo(capacity / 16.0 * 100.0, within(2.0))
        assertThat(r.smartRangeKm).isNotNull()
        assertThat(r.tripCostInr).`as`("nothing to bill without a drive").isNull()
    }

    // ---- range by speed ----

    /** Town at 13 kWh/100 km, highway at 15 near 80 and 18 near 105: the shape this car has. */
    private val curve = SpeedRange.learn(
        List(40) { SpeedRange.Stretch(28.0, 5.0, 0.65) } +
            List(40) { SpeedRange.Stretch(80.0, 5.0, 0.75) } +
            List(40) { SpeedRange.Stretch(105.0, 5.0, 0.90) }
    )!!

    /** The open drive's frames: [minutes] at [kmh] using [kwhPerMinute], one a minute, ending at [end]. */
    private fun driving(trip: Long, minutes: Int, kmh: Double, end: Long = 50_000_000L, kwhPerMinute: Double = 0.1) {
        (0..minutes).forEach { k ->
            dao.insertBattery(
                BatteryEntity(
                    tripId = trip, t = end - (minutes - k) * 60_000L, socPercent = 60.0, charging = false,
                    odometerKm = 20_000.0 + kmh / 60.0 * k, powerUsageSinceLastChargeKwh = 5.0 + k * kwhPerMinute
                )
            )
        }
    }

    private fun bySpeed(tripId: Long, soc: Double = 60.0) =
        LiveRangeReadout.compute(
            dao, tripId, 30_000.0, soc, MgFixtures.charge(soc = soc, rangeKm = 200.0),
            capacity, accuracy = null, energy = 4.0, curve = curve
        )

    /** Parked, or not yet under way: town, because that is where every drive starts. */
    @Test
    fun `with no drive open the range is the town figure`() {
        val r = bySpeed(tripId = -1L)

        assertThat(r.rangeAtFullKm!!).isCloseTo(capacity / 13.0 * 100.0, within(0.5))
        assertThat(r.smartRangeKm!!).isCloseTo(capacity * 0.6 / 13.0 * 100.0, within(0.5))
        assertThat(r.atSpeedKmh).isNull()
    }

    /** The Saturday morning: the commute's figure would promise what the motorway cannot give. */
    @Test
    fun `on the highway the range is quoted at the speed being driven`() {
        val open = dao.startTrip(40_000_000L)
        driving(open, minutes = 12, kmh = 105.0)

        val r = bySpeed(open)

        assertThat(r.atSpeedKmh!!).isCloseTo(105.0, within(0.5))
        assertThat(r.rangeAtFullKm!!).isCloseTo(capacity / curve.kwhPer100KmAt(105.0) * 100.0, within(0.5))
        assertThat(r.rangeAtFullKm!!).isLessThan(capacity / 15.0 * 100.0)
    }

    @Test
    fun `in town traffic a drive is quoted the town figure`() {
        val open = dao.startTrip(40_000_000L)
        driving(open, minutes = 12, kmh = 25.0)

        val r = bySpeed(open)

        assertThat(r.atSpeedKmh).isNull()
        assertThat(r.rangeAtFullKm!!).isCloseTo(capacity / 13.0 * 100.0, within(0.5))
    }

    /** What to plan on before setting off, either way, whichever kind of week it has been. */
    @Test
    fun `both plan figures are always given`() {
        val r = bySpeed(tripId = -1L)

        assertThat(r.townAtFullKm!!).isCloseTo(capacity / 13.0 * 100.0, within(0.5))
        assertThat(r.highwayAtFullKm!!).isCloseTo(capacity / 16.5 * 100.0, within(0.5))
    }

    /** A hot afternoon on the highway: what this drive is costing moves the range, within limits. */
    @Test
    fun `a drive costing more than its speeds usually do brings the range down`() {
        val open = dao.startTrip(40_000_000L)
        val usual = 105.0 / 60.0 * curve.kwhPer100KmAt(105.0) / 100.0
        driving(open, minutes = 20, kmh = 105.0, kwhPerMinute = usual * 1.2)

        val r = bySpeed(open)

        assertThat(r.todayFactor).isLessThan(0.95)
        assertThat(r.smartRangeKm!!)
            .isCloseTo(capacity * 0.6 / curve.kwhPer100KmAt(105.0) * 100.0 * r.todayFactor, within(0.5))
    }

    /** What the views beside the dial draw: this drive's stretches and its charge, km by km. */
    @Test
    fun `an open drive's readout carries its stretches and its charge across the drive`() {
        val open = dao.startTrip(40_000_000L)
        driving(open, minutes = 20, kmh = 105.0)

        val r = bySpeed(open)

        assertThat(r.stretches.sumOf { it.km }).isCloseTo(105.0 / 3.0, within(0.1))
        assertThat(r.trace.first().km).isEqualTo(0.0)
        assertThat(r.trace.last().km).isCloseTo(105.0 / 3.0, within(0.1))
    }

    @Test
    fun `parked, there are no stretches and no trace`() {
        val r = bySpeed(tripId = -1L)

        assertThat(r.stretches).isEmpty()
        assertThat(r.trace).isEmpty()
    }

    @Test
    fun `parked, there is no today to go by`() {
        assertThat(bySpeed(tripId = -1L).todayFactor).isEqualTo(1.0)
    }

    @Test
    fun `without a speed curve there are no plan figures and the rolling range stands`() {
        repeat(BatteryMath.MIN_TRIPS_FOR_REAL_ESTIMATE) {
            closedDrive(1_000_000L + it * 3_600_000L, km = 25.0, kwh = 4.0)
        }
        val r = readout(tripId = -1L, distanceM = 0.0, energy = null)

        assertThat(r.townAtFullKm).isNull()
        assertThat(r.highwayAtFullKm).isNull()
        assertThat(r.rangeAtFullKm!!).isCloseTo(capacity / 16.0 * 100.0, within(1.0))
    }
}
