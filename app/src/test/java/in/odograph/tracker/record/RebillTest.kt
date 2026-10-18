package `in`.odograph.tracker.record

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import `in`.odograph.tracker.core.BatteryMath.ChargeKind
import `in`.odograph.tracker.data.ChargeEventEntity
import `in`.odograph.tracker.data.OdographDao
import `in`.odograph.tracker.data.OdographDb
import `in`.odograph.tracker.ui.saveChargeCost
import `in`.odograph.tracker.ui.saveChargeEdit
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A drive is priced from the fills before it, once, when it closes. A fill corrected afterwards —
 * a start level the box woke past, a bill entered a day later — left every drive already priced
 * from it where it was: the 10 Oct fast charge read as ₹112 a kilowatt-hour and priced 23 drives
 * at ₹12–14 a kilowatt-hour until it aged out of the window.
 */
@RunWith(RobolectricTestRunner::class)
class RebillTest {

    private lateinit var db: OdographDb
    private val dao: OdographDao get() = db.dao()

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(), OdographDb::class.java
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() = db.close()

    /** A home fill of 10 kWh for ₹80, then the fast charge recorded at a sixth of its size. */
    private fun fills(fastBill: Double? = 462.0): Long {
        dao.insertChargeEvent(
            ChargeEventEntity(
                startTime = 1_000_000L, endTime = 1_500_000L, startSoc = 50.0, endSoc = 69.0,
                energyKwh = 10.0, costInr = 80.0, kind = ChargeKind.SLOW.ordinal
            )
        )
        return dao.insertChargeEvent(
            ChargeEventEntity(
                startTime = 2_000_000L, endTime = 2_500_000L, startSoc = 90.0, endSoc = 98.0,
                energyKwh = 4.13, costInr = fastBill ?: (4.13 * 25.0), kind = ChargeKind.FAST.ordinal,
                enteredBillInr = fastBill, gstRatePct = fastBill?.let { 18.0 }
            )
        )
    }

    private fun measuredDrive(at: Long, kwh: Double): Long {
        val id = dao.startTrip(at)
        dao.finishTrip(id, at + 600_000L, 25_000.0, 600, 600, 15f, 15.0, 10.0, 0.0, 0.0)
        dao.setChargeSummary(id, 80.0, 70.0, kwh)
        dao.setTripCost(id, TripRecovery.driveCost(dao, kwh, at))
        return id
    }

    @Test
    fun `re-billing prices every drive from the fills as they now stand`() {
        val fast = fills()
        val drive = measuredDrive(5_000_000L, 10.0)
        assertThat(dao.tripById(drive)!!.costInr!!).isCloseTo(542.0 / 14.13 * 10.0, within(0.01))

        dao.setChargeEdit(fast, 24.86, null, ChargeKind.FAST.ordinal, null, 462.0, 18.0, 462.0)
        TripRecovery.rebillDrives(dao)

        assertThat(dao.tripById(drive)!!.costInr!!).isCloseTo(542.0 / 34.86 * 10.0, within(0.01))
    }

    @Test
    fun `an estimated drive's estimated cost follows the fills too`() {
        val fast = fills()
        val id = dao.startTrip(5_000_000L)
        dao.finishTrip(id, 5_600_000L, 25_000.0, 600, 600, 15f, 15.0, 10.0, 0.0, 0.0)
        dao.setEstimatedEnergy(id, 5.0, 999.0)

        dao.setChargeEdit(fast, 24.86, null, ChargeKind.FAST.ordinal, null, 462.0, 18.0, 462.0)
        TripRecovery.rebillDrives(dao)

        assertThat(dao.tripById(id)!!.estimatedCostInr!!).isCloseTo(542.0 / 34.86 * 5.0, within(0.01))
    }

    /** The fix on the CHARGE screen: the start level corrected to where the car really was. */
    @Test
    fun `correcting a charge on the charge screen re-prices the drives after it`() {
        val fast = fills()
        val drive = measuredDrive(5_000_000L, 10.0)

        saveChargeEdit(
            dao, fast, energyKwh = 24.86, deliveredKwh = null, kind = ChargeKind.FAST.ordinal,
            rateInr = null, billInr = 462.0, gstRatePct = 18.0, homeRate = 8.0, outsideRate = 25.0,
            placeLabel = null, startSoc = 51.0, endSoc = 98.0
        )

        assertThat(dao.tripById(drive)!!.costInr!!).isCloseTo(542.0 / 34.86 * 10.0, within(0.01))
    }

    @Test
    fun `pricing a finished fast charge re-prices the drives after it`() {
        val fast = fills(fastBill = null)
        val drive = measuredDrive(5_000_000L, 10.0)

        saveChargeCost(dao, fast, deliveredKwh = null, rateInr = null, billInr = 200.0, gstRatePct = 18.0)

        assertThat(dao.tripById(drive)!!.costInr!!).isCloseTo(280.0 / 14.13 * 10.0, within(0.01))
    }
}
