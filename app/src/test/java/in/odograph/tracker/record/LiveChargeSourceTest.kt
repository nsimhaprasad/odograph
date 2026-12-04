package `in`.odograph.tracker.record

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import `in`.odograph.tracker.core.BatteryMath
import `in`.odograph.tracker.core.LiveCharge
import `in`.odograph.tracker.data.BatteryEntity
import `in`.odograph.tracker.data.ChargeEventEntity
import `in`.odograph.tracker.data.OdographDb
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The live charge view as the CHARGE screen loads it: the open session and the frames around it. */
@RunWith(RobolectricTestRunner::class)
class LiveChargeSourceTest {

    private lateinit var db: OdographDb
    private val min = 60_000L
    private val start = 1_792_299_501_000L
    private val tariff = LiveCharge.Tariff(8.0, 25.0, 18.0)

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(), OdographDb::class.java
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() = db.close()

    private fun load(now: Long) =
        LiveChargeSource.load(db.dao(), now, BatteryMath.DEFAULT_CAPACITY_KWH, tariff, kmPerKwh = 6.4)

    private fun charging(tripId: Long, t: Long, soc: Double) = BatteryEntity(
        tripId = tripId, t = t, socPercent = soc, charging = true, chargingPowerKw = 52.9
    )

    @Test
    fun `no open charge shows no live panel`() {
        db.dao().insertChargeEvent(
            ChargeEventEntity(startTime = start, endTime = start + 30 * min, startSoc = 20.0, endSoc = 80.0, kind = 1)
        )
        assertThat(load(start + 40 * min)).isNull()
    }

    /**
     * A charge's frames land under whatever trip was open — the drive that just arrived, or none —
     * so they are found by time, not by trip. A charging frame from yesterday's charge is not this one.
     */
    @Test
    fun `the open charge is drawn from its own frames, whichever trip they were filed under`() {
        val dao = db.dao()
        dao.insertChargeEvent(ChargeEventEntity(startTime = start, endTime = start, startSoc = 21.0, endSoc = 21.0))
        dao.insertBattery(charging(tripId = 7, t = start - 500L, soc = 21.0))
        dao.insertBattery(charging(tripId = -1, t = start + 16 * min, soc = 46.0))
        dao.insertBattery(charging(tripId = -1, t = start - 24 * 60 * min, soc = 60.0))

        val v = load(start + 17 * min)!!

        assertThat(v.soc).isEqualTo(46.0)
        assertThat(v.points.map { it.socPercent }).containsExactly(21.0, 46.0)
    }
}
