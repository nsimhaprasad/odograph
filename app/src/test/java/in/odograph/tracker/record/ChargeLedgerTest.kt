package `in`.odograph.tracker.record

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import `in`.odograph.tracker.core.BatteryMath
import `in`.odograph.tracker.data.OdographDb
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Charge sessions are a stream-of-frames problem; these tests walk the stream one frame at a time
 * and assert what the app would have persisted after each.
 */
@RunWith(RobolectricTestRunner::class)
class ChargeLedgerTest {

    private lateinit var db: OdographDb
    private val min = 60_000L
    private val gap = BatteryMath.CHARGE_SESSION_GAP_MS
    private val homeRate = 8.0
    private val outsideRate = 25.0

    private fun ledger(home: Double = homeRate, outside: Double = outsideRate) =
        ChargeLedger(db.dao(), BatteryMath.DEFAULT_CAPACITY_KWH, home, outside)

    private fun sessions() = db.dao().allChargeEvents()

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(), OdographDb::class.java
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `a plain full charge overnight lands as one slow home session at the home rate`() {
        val dao = db.dao()
        val led = ledger()
        led.observe(true, 30.0, 7.4, 0L)
        led.observe(true, 45.0, 7.4, 120 * min)
        led.observe(true, 60.0, 7.4, 240 * min)
        // Next frame says the plug pulled the session to an end.
        led.observe(false, 60.0, 0.0, 241 * min)

        val session = sessions().single()
        assertThat(session.startSoc).isEqualTo(30.0)
        assertThat(session.endSoc).isEqualTo(60.0)
        assertThat(session.energyKwh).isEqualTo(BatteryMath.round2(BatteryMath.rechargeEnergyKwh(30.0, 60.0, BatteryMath.DEFAULT_CAPACITY_KWH)))
        assertThat(session.kind).isEqualTo(BatteryMath.ChargeKind.SLOW.ordinal)
        // SOC swing × home rate, both rounded to two decimals.
        val expectedCost = BatteryMath.round2(session.energyKwh * homeRate)
        assertThat(session.costInr).isCloseTo(expectedCost, within(1e-9))
    }

    @Test
    fun `a charge the box wakes into mid-way starts from the last recorded level`() {
        val led = ledger()
        // Last trip ended at 51%. The box slept through the start of the charge and the first
        // charging frame it sees is 90% — the pre-wake 51 -> 90 must still belong to this session.
        led.observe(true, 90.0, 28.0, 0L, lastKnownSoc = 51.0)
        led.observe(true, 98.0, 28.0, 10 * min, lastKnownSoc = 90.0)
        led.observe(false, 98.0, 0.0, 11 * min)

        val s = sessions().single()
        assertThat(s.startSoc).isEqualTo(51.0)
        assertThat(s.endSoc).isEqualTo(98.0)
        assertThat(s.energyKwh!!).isCloseTo(
            BatteryMath.rechargeEnergyKwh(51.0, 98.0, BatteryMath.DEFAULT_CAPACITY_KWH), within(0.02)
        )
    }

    /**
     * The Oct 10 shape, woken into more than once: the last drive ended at 51%, the car went on a
     * fast charger with the box off, and the driver got in twice mid-charge. Each wake sees one
     * charging frame and the box dies again. However many times that happens, it is one fill from
     * 51% — not a stub from wherever the first wake happened to land.
     */
    @Test
    fun `several wakes during one charge still book it from where it began`() {
        frame(soc = 51.0, charging = false, power = 0.0, now = 0L)            // the drive ends
        frame(soc = 70.0, charging = true, power = 28.0, now = 30 * min)      // first wake
        frame(soc = 85.0, charging = true, power = 28.0, now = 45 * min)      // second wake
        frame(soc = 100.0, charging = false, power = 0.0, now = 3 * 60 * min) // next morning

        val s = sessions().single()
        assertThat(s.startSoc).isEqualTo(51.0)
        assertThat(s.endSoc).isEqualTo(100.0)
        assertThat(s.kind).isEqualTo(BatteryMath.ChargeKind.FAST.ordinal)
    }

    /**
     * Same charge, but the car moves before the MG link answers: motion closes the session at the
     * last level the box saw, and the first frame of the drive then says the pack is fuller than
     * that. The rest of the fill must join the same session rather than become a second one.
     */
    @Test
    fun `several wakes then driving off before the car reports still book one fill`() {
        frame(soc = 51.0, charging = false, power = 0.0, now = 0L)
        frame(soc = 70.0, charging = true, power = 28.0, now = 30 * min)
        frame(soc = 85.0, charging = true, power = 28.0, now = 45 * min)
        val driveStart = 3 * 60 * min
        ledger().endByDriving(driveStart)
        db.dao().startTrip(driveStart)
        frame(soc = 100.0, charging = false, power = 0.0, now = driveStart + 2 * min)

        val s = sessions().single()
        assertThat(s.startSoc).isEqualTo(51.0)
        assertThat(s.endSoc).isEqualTo(100.0)
        assertThat(s.kind).isEqualTo(BatteryMath.ChargeKind.FAST.ordinal)
    }

    @Test
    fun `a charge watched from the start ignores the last-known level`() {
        val led = ledger()
        led.observe(true, 51.0, 7.0, 0L, lastKnownSoc = 51.0)
        led.observe(true, 70.0, 7.0, 60 * min, lastKnownSoc = 51.0)
        led.observe(false, 70.0, 0.0, 61 * min)
        assertThat(sessions().single().startSoc).isEqualTo(51.0)
    }

    @Test
    fun `a partial charge - plugged in at 80, pulled at 95`() {
        val dao = db.dao()
        val led = ledger()
        led.observe(true, 80.0, 5.0, 0L)
        led.observe(true, 95.0, 5.0, 90 * min)
        led.observe(false, 95.0, 0.0, 91 * min)

        val s = sessions().single()
        assertThat(s.energyKwh).isEqualTo(BatteryMath.round2(BatteryMath.rechargeEnergyKwh(80.0, 95.0, BatteryMath.DEFAULT_CAPACITY_KWH)))
        assertThat(s.kind).isEqualTo(BatteryMath.ChargeKind.SLOW.ordinal)
    }

    @Test
    fun `a fast charge is priced at the outside rate`() {
        val dao = db.dao()
        val led = ledger()
        led.observe(true, 20.0, 42.0, 0L)
        led.observe(true, 70.0, 42.0, 50 * min)
        led.observe(false, 70.0, 0.0, 51 * min)

        val s = sessions().single()
        assertThat(s.kind).isEqualTo(BatteryMath.ChargeKind.FAST.ordinal)
        assertThat(s.peakPowerKw).isEqualTo(42.0)
        assertThat(s.costInr).isEqualTo(BatteryMath.round2(BatteryMath.round2(BatteryMath.rechargeEnergyKwh(20.0, 70.0, BatteryMath.DEFAULT_CAPACITY_KWH)) * outsideRate))
    }

    @Test
    fun `a box that slept through most of the charge still gets a fair session`() {
        val dao = db.dao()
        val led = ledger()
        led.observe(true, 20.0, 7.0, 0L)
        // The box slept; the next frame wakes eight hours later mid-charge.
        led.observe(true, 95.0, 7.0, 8 * 60 * min)
        led.observe(false, 95.0, 0.0, 8 * 60 * min + min)

        val s = sessions().single()
        // Energy is the SOC swing, not an integration of slept-through hours, so it is exact.
        assertThat(s.energyKwh).isEqualTo(BatteryMath.round2(BatteryMath.rechargeEnergyKwh(20.0, 95.0, BatteryMath.DEFAULT_CAPACITY_KWH)))
        assertThat(s.kind).isEqualTo(BatteryMath.ChargeKind.SLOW.ordinal)
    }

    @Test
    fun `a charge whose final frames were slept through still books its energy on wake`() {
        val dao = db.dao()
        val led = ledger()
        led.observe(true, 30.0, 6.0, 0L)
        led.observe(true, 40.0, 6.0, 10 * min)
        // The box died mid-charge and woke after the session was long over: the closing frame's
        // SOC books the final quarter of the charge the box never saw.
        led.observe(false, 95.0, 0.0, gap + 20 * min)

        val all = sessions()
        assertThat(all).hasSize(1)
        val s = all.single()
        assertThat(s.kind).isNotNull()
        assertThat(s.energyKwh).isEqualTo(BatteryMath.round2(BatteryMath.rechargeEnergyKwh(30.0, 95.0, BatteryMath.DEFAULT_CAPACITY_KWH)))
        assertThat(s.endSoc).isEqualTo(95.0)
    }

    @Test
    fun `a charge that genuinely persisted across a sleep is one honest session`() {
        val dao = db.dao()
        val led = ledger()
        led.observe(true, 30.0, 6.0, 0L)
        led.observe(true, 40.0, 6.0, 10 * min)
        // The box slept through the night but the car was still charging when it woke: the SOC
        // swing from the wake frame captures exactly what went in.
        led.observe(true, 70.0, 6.0, gap + 20 * min)
        led.observe(false, 70.0, 0.0, gap + 21 * min)

        val all = sessions()
        assertThat(all).hasSize(1)
        assertThat(all.single().startSoc).isEqualTo(30.0)
        assertThat(all.single().energyKwh).isEqualTo(
            BatteryMath.round2(BatteryMath.rechargeEnergyKwh(30.0, 70.0, BatteryMath.DEFAULT_CAPACITY_KWH))
        )
    }

    @Test
    fun `a reboot that keeps the charge alive within the gap continues the same session`() {
        val dao = db.dao()
        val led = ledger()
        led.observe(true, 30.0, 6.0, 0L)
        // Rebooted at 3am, back up at 3:04 and still charging: same night, same session.
        led.observe(true, 33.0, 6.0, 4 * min)
        led.observe(true, 45.0, 6.0, 30 * min)
        led.observe(false, 45.0, 0.0, 31 * min)

        assertThat(sessions()).hasSize(1)
        assertThat(sessions().single().startSoc).isEqualTo(30.0)
        assertThat(sessions().single().energyKwh).isEqualTo(
            BatteryMath.round2(BatteryMath.rechargeEnergyKwh(30.0, 45.0, BatteryMath.DEFAULT_CAPACITY_KWH))
        )
    }

    /**
     * Nothing here says the car stayed where it was: no frame carried the odometer. Without that
     * the two halves cannot be told from two charges, so they stay as the box saw them.
     */
    @Test
    fun `a pause with nothing to say the car stayed put stays two sessions`() {
        val dao = db.dao()
        val led = ledger()
        led.observe(true, 20.0, 3.0, 0L)
        led.observe(true, 30.0, 3.0, 60 * min)
        led.observe(false, 30.0, 0.0, 61 * min)
        led.observe(true, 30.0, 3.0, 120 * min)
        led.observe(true, 40.0, 3.0, 180 * min)
        led.observe(false, 40.0, 0.0, 181 * min)

        val all = sessions()
        assertThat(all).hasSize(2)
        all.forEach { assertThat(it.kind).isEqualTo(BatteryMath.ChargeKind.SLOW.ordinal) }
        assertThat(all.sumOf { it.energyKwh }).isEqualTo(
            BatteryMath.round2(BatteryMath.rechargeEnergyKwh(20.0, 30.0, BatteryMath.DEFAULT_CAPACITY_KWH)) +
            BatteryMath.round2(BatteryMath.rechargeEnergyKwh(30.0, 40.0, BatteryMath.DEFAULT_CAPACITY_KWH))
        )
    }

    // ------------------------------------------------- a charge interrupted without moving

    /** A frame as the poller writes it, with the car's own odometer. */
    private fun frame(t: Long, soc: Double, charging: Boolean, odo: Double?) =
        `in`.odograph.tracker.data.BatteryEntity(
            tripId = -1, t = t, socPercent = soc, charging = charging, odometerKm = odo
        )

    /** One poll: the frame written first, then handed to the ledger, as the recorder does both. */
    private fun charge(
        led: ChargeLedger, t: Long, soc: Double, charging: Boolean, kw: Double, odo: Double?
    ): ChargeLedger.Change {
        db.dao().insertBattery(frame(t - 500L, soc, charging, odo))
        return led.observe(charging, soc, kw, t, odometerKm = odo)
    }

    private val eight11 = (8 * 60 + 11) * min

    /**
     * 1 Nov 2026 at a fast charger. The box saw the charge stop at 08:22 with the car at 83%, the
     * driver priced that part at ₹437 — the whole bill — and the charge carried on at 08:34 to 97%.
     * It was booked as two sessions and the second priced again at ₹25 a unit, so the charge
     * screen said ₹617 for a ₹437 charge. The car never moved: it is one charge.
     */
    @Test
    fun `a charge that stops and starts again without the car moving is one charge`() {
        val led = ledger()
        charge(led, eight11, 51.0, true, 30.0, odo = 21_212.0)
        charge(led, eight11 + 6 * min, 70.0, true, 30.0, odo = 21_212.0)
        charge(led, eight11 + 11 * min, 83.0, true, 30.0, odo = 21_212.0)
        val first = charge(led, eight11 + 11 * min + 30_000, 83.0, false, 0.0, odo = 21_212.0)
        db.dao().setChargeCost((first as ChargeLedger.Change.Closed).event.id, null, 437.0, null, 437.0)

        val resumed = charge(led, eight11 + 23 * min, 83.0, true, 30.0, odo = 21_212.0)
        charge(led, eight11 + 32 * min, 97.0, true, 30.0, odo = 21_212.0)
        charge(led, eight11 + 33 * min, 97.0, false, 0.0, odo = 21_212.0)

        assertThat(resumed).isInstanceOf(ChargeLedger.Change.Resumed::class.java)
        val s = sessions().single()
        assertThat(s.startSoc).isEqualTo(51.0)
        assertThat(s.endSoc).isEqualTo(97.0)
        assertThat(s.energyKwh).isEqualTo(
            BatteryMath.round2(BatteryMath.rechargeEnergyKwh(51.0, 97.0, BatteryMath.DEFAULT_CAPACITY_KWH))
        )
        assertThat(s.kind).isEqualTo(BatteryMath.ChargeKind.FAST.ordinal)
        assertThat(s.costInr).`as`("the bill covers the whole charge").isEqualTo(437.0)
    }

    @Test
    fun `a charge after the car has been driven is a new charge`() {
        val led = ledger()
        charge(led, eight11, 51.0, true, 30.0, odo = 21_212.0)
        charge(led, eight11 + 11 * min, 83.0, true, 30.0, odo = 21_212.0)
        charge(led, eight11 + 12 * min, 83.0, false, 0.0, odo = 21_212.0)
        charge(led, eight11 + 40 * min, 78.0, true, 30.0, odo = 21_226.0)
        charge(led, eight11 + 50 * min, 95.0, true, 30.0, odo = 21_226.0)
        charge(led, eight11 + 51 * min, 95.0, false, 0.0, odo = 21_226.0)

        assertThat(sessions()).hasSize(2)
    }

    /** Hours later at the same spot is a charge of its own, with a bill of its own. */
    @Test
    fun `a charge resumed hours later is a new charge`() {
        val led = ledger()
        charge(led, eight11, 51.0, true, 30.0, odo = 21_212.0)
        charge(led, eight11 + 11 * min, 83.0, true, 30.0, odo = 21_212.0)
        charge(led, eight11 + 12 * min, 83.0, false, 0.0, odo = 21_212.0)
        charge(led, eight11 + 12 * min + BatteryMath.CHARGE_REJOIN_GAP_MS + min, 83.0, true, 30.0, odo = 21_212.0)
        charge(led, eight11 + 12 * min + BatteryMath.CHARGE_REJOIN_GAP_MS + 10 * min, 95.0, false, 0.0, odo = 21_212.0)

        assertThat(sessions()).hasSize(2)
    }

    @Test
    fun `a charging frame without a soc keeps the session open but adds no energy`() {
        val dao = db.dao()
        val led = ledger()
        led.observe(true, 50.0, 8.0, 0L)
        led.observe(true, null, 8.0, 5 * min)

        val s = sessions().single()
        assertThat(s.kind).isNull()
        assertThat(s.energyKwh).isEqualTo(0.0)
    }

    @Test
    fun `a session with no energy costs zero yet is still closed and classified slow`() {
        val dao = db.dao()
        val led = ledger()
        led.observe(true, 50.0, 0.0, 0L)
        led.observe(false, 50.0, 0.0, min)

        val s = sessions().single()
        assertThat(s.kind).isEqualTo(BatteryMath.ChargeKind.SLOW.ordinal)
        assertThat(s.costInr).isEqualTo(0.0)
    }

    @Test
    fun `say some fills were at home and some outside - the blended rate prices later drives`() {
        val dao = db.dao()
        val led = ledger()
        // An all-night 4 kW home fill: 10 -> 60 over three hours stays a slow (home) session.
        led.observe(true, 10.0, 4.0, 0L)
        led.observe(true, 60.0, 4.0, 200 * min)
        led.observe(false, 60.0, 0.0, 201 * min)
        // A highway fast fill later the same day: 60 -> 95 at 40 kW.
        led.observe(true, 60.0, 40.0, 240 * min)
        led.observe(true, 95.0, 40.0, 264 * min)
        led.observe(false, 95.0, 0.0, 265 * min)

        val fills = dao.fillsBefore(500 * min)
        assertThat(fills).hasSize(2)
        val weighted = fills.sumOf { it.costInr!! } / fills.sumOf { it.energyKwh }
        // Build expected from the same rounding the ledger uses.
        val homeKwh = BatteryMath.round2(BatteryMath.rechargeEnergyKwh(10.0, 60.0, BatteryMath.DEFAULT_CAPACITY_KWH))
        val fastKwh = BatteryMath.round2(BatteryMath.rechargeEnergyKwh(60.0, 95.0, BatteryMath.DEFAULT_CAPACITY_KWH))
        val homeCost = BatteryMath.round2(homeKwh * homeRate)
        val fastCost = BatteryMath.round2(fastKwh * outsideRate)
        val expected = (homeCost + fastCost) / (homeKwh + fastKwh)
        assertThat(weighted).isCloseTo(expected, within(1e-9))
        // Only priced fills are offered; an open session never prices a drive.
        assertThat(dao.fillsBefore(500 * min).count { it.costInr == null }).isZero()
    }

    @Test
    fun `a later drive prices itself from the fills that started before it`() {
        val dao = db.dao()
        val led = ledger()
        led.observe(true, 30.0, 6.0, 0L)
        led.observe(true, 60.0, 6.0, 120 * min)
        led.observe(false, 60.0, 0.0, 121 * min)

        // Drive starts at 50% SOC and finishes at 30% over 40 real km.
        val trip = dao.startTrip(500 * min)
        dao.appendPoint(`in`.odograph.tracker.data.PointEntity(0, trip, 500 * min, 12.97, 77.59, 0f, null, 900.0, 5f, false))
        dao.appendPoint(`in`.odograph.tracker.data.PointEntity(0, trip, 520 * min, 13.0, 77.6, 15f, null, 900.0, 5f, false))
        dao.insertBattery(`in`.odograph.tracker.data.BatteryEntity(0, trip, 500 * min, socPercent = 50.0, charging = false))
        dao.insertBattery(`in`.odograph.tracker.data.BatteryEntity(0, trip, 520 * min, socPercent = 30.0, charging = false))

        TripRecovery.recoverAndStart(dao, nowFromGnss = 600 * min)

        val closed = dao.tripById(trip)!!
        assertThat(closed.energyKwh).isCloseTo(
            BatteryMath.round2(BatteryMath.consumedKwh(dao.batteryRangeFor(trip), BatteryMath.DEFAULT_CAPACITY_KWH) ?: 0.0), within(1e-9))
        assertThat(closed.costInr).isCloseTo(BatteryMath.round2(closed.energyKwh!! * homeRate), within(1e-9))
    }

    @Test
    fun `a drive that puts energy back in is never billed for a refund`() {
        val dao = db.dao()
        val trip = dao.startTrip(500 * min)
        dao.appendPoint(`in`.odograph.tracker.data.PointEntity(0, trip, 500 * min, 12.97, 77.59, 0f, null, 900.0, 5f, false))
        dao.appendPoint(`in`.odograph.tracker.data.PointEntity(0, trip, 520 * min, 13.0, 77.6, 15f, null, 900.0, 5f, false))
        dao.insertBattery(
            `in`.odograph.tracker.data.BatteryEntity(0, trip, 500 * min, socPercent = 40.0, charging = false)
        )
        dao.insertBattery(
            `in`.odograph.tracker.data.BatteryEntity(0, trip, 520 * min, socPercent = 43.0, charging = false)
        )
        TripRecovery.recoverAndStart(dao, nowFromGnss = 600 * min)

        val closed = dao.tripById(trip)!!
        assertThat(closed.energyKwh).isLessThan(0.0)
        assertThat(closed.costInr).isEqualTo(0.0)
    }

    // ---- daily coverage ----

    @Test
    fun `coverage upsert widens the day window from first to last poll`() {
        val dao = db.dao()
        dao.insertTelemetryDayIfAbsent(20260913, first = 1_000L, last = 1_000L)
        dao.setTelemetryDayLast(20260913, 5_000L)
        dao.setTelemetryDayLast(20260913, 12_000L)
        dao.insertTelemetryDayIfAbsent(20260914, first = 100_000L, last = 110_000L)

        val days = dao.allTelemetryDays()
        assertThat(days).hasSize(2)
        assertThat(days[0].firstPollAt).isEqualTo(1_000L)
        assertThat(days[0].lastPollAt).isEqualTo(12_000L)
    }

    private fun within(tolerance: Double) = org.assertj.core.data.Offset.offset(tolerance)

    // ------------------------------------------- charges that happened with nobody watching

    /**
     * The whole reason this exists. The box is powered by the car, so it switches off at the exact
     * moment the car gets plugged in: a fill that runs to 100% overnight produces no frames, no
     * session, and no record that the energy ever arrived. The pack is simply fuller in the
     * morning and the history cannot say why.
     */
    @Test
    fun `a charge that happened while the box was off is worked out from the level`() {
        val dao = db.dao()
        // Last thing the app saw: parked at 40% in the evening.
        dao.insertBattery(battery(t = 0L, soc = 40.0))

        // Morning, first poll after the car was started. Not charging any more; simply full.
        val change = poll(soc = 95.0, charging = false, now = 12 * 60 * min)

        assertThat(change).isInstanceOf(ChargeLedger.Change.Closed::class.java)
        val s = sessions().single()
        assertThat(s.startSoc).isEqualTo(40.0)
        assertThat(s.endSoc).isEqualTo(95.0)
        assertThat(s.energyKwh).`as`("55% of the pack").isGreaterThan(20.0)
        assertThat(s.reconstructed).isTrue()
        assertThat(s.costInr).`as`("priced at the home rate").isNotNull()
    }

    /**
     * The driver's own report: the session was recorded, the box went off, and the charge carried
     * on to 100%. One session that reaches 100%, not a stub at 60% plus a mystery.
     */
    @Test
    fun `a session the box stopped watching is carried to where the charge actually ended`() {
        val dao = db.dao()
        val led = ledger()
        led.observe(true, 25.0, 7.4, 0L)
        led.observe(true, 60.0, 7.4, 60 * min)
        led.observe(false, 60.0, 7.4, 90 * min)   // the plug appeared to come out; the box died
        dao.insertBattery(battery(t = 90 * min, soc = 60.0))

        // Hours later the car is started and says it is full.
        poll(soc = 100.0, charging = false, now = 8 * 60 * min)

        val s = sessions().single()
        assertThat(s.endSoc).`as`("one session, carried to the end").isEqualTo(100.0)
        assertThat(s.startSoc).isEqualTo(25.0)
        assertThat(s.reconstructed).isTrue()
    }

    /** Energy is not booked twice: a reconciled session is repriced, not duplicated. */
    @Test
    fun `reconciling twice does not book the same energy again`() {
        val dao = db.dao()
        dao.insertBattery(battery(t = 0L, soc = 40.0))

        poll(soc = 95.0, charging = false, now = 6 * 60 * min)
        val afterFirst = sessions().single()
        poll(soc = 95.0, charging = false, now = 7 * 60 * min)

        assertThat(sessions()).hasSize(1)
        assertThat(sessions().single().energyKwh).isEqualTo(afterFirst.energyKwh)
    }

    /** A live session belongs to observe(); reconciling alongside it must not double-book. */
    @Test
    fun `a charge in progress is left alone`() {
        val dao = db.dao()
        val led = ledger()
        led.observe(true, 30.0, 7.4, 0L)
        dao.insertBattery(battery(t = 0L, soc = 30.0))
        led.observe(true, 55.0, 7.4, 60 * min)

        poll(soc = 55.0, charging = true, now = 60 * min, led = led)

        assertThat(sessions()).hasSize(1)
    }

    @Test
    fun `a pack that only emptied books nothing`() {
        db.dao().insertBattery(battery(t = 0L, soc = 80.0))

        val change = poll(soc = 52.0, charging = false, now = 4 * 60 * min)

        assertThat(change).isEqualTo(ChargeLedger.Change.None)
        assertThat(sessions()).isEmpty()
    }

    /** With no earlier reading there is no baseline, and no baseline is not a baseline of zero. */
    @Test
    fun `a first reading on a fresh box is not a charge from empty`() {
        val change = poll(soc = 72.0, charging = false, now = 60 * min)

        assertThat(change).isEqualTo(ChargeLedger.Change.None)
        assertThat(sessions()).isEmpty()
    }

    /**
     * One telematics frame, in the recorder's order: the level before it is read first, the frame
     * is written, then the session stream sees it and the ledger is reconciled against that level.
     */
    private fun frame(soc: Double, charging: Boolean, power: Double, now: Long) {
        val before = db.dao().lastSocBefore(now)?.let { row ->
            row.socPercent?.let { `in`.odograph.tracker.core.ChargeReconciler.Reading(it, row.t) }
        }
        db.dao().insertBattery(battery(t = now - 500L, soc = soc))
        val led = ledger()
        led.observe(charging, soc, power, now, before?.socPercent)
        led.reconcileWithSoc(before, soc, charging, now)
    }

    private fun battery(t: Long, soc: Double) = `in`.odograph.tracker.data.BatteryEntity(
        tripId = -1, t = t, socPercent = soc
    )

    /**
     * One poll, in the order the recorder actually performs it.
     *
     * The frame is written to the battery table first and reconciled afterwards, which is what the
     * poller does and what makes the baseline worth being careful about: a ledger that looked up
     * "the most recent reading" at reconcile time would find this very frame and compare it with
     * itself. Every rise would come out as zero and the reconciliation would never once fire —
     * while still passing any test that assembled the situation by hand instead of replaying it.
     */
    private fun poll(
        soc: Double,
        charging: Boolean,
        now: Long,
        led: ChargeLedger = ledger()
    ): ChargeLedger.Change {
        val before = db.dao().lastSocBefore(now)?.let { row ->
            row.socPercent?.let { `in`.odograph.tracker.core.ChargeReconciler.Reading(it, row.t) }
        }
        // Stamped with the GPS fix rather than the poll, because that is what the recorder does —
        // and the half-second between them is the whole bug. A frame written at exactly `now`
        // slips past a `t < now` lookup and hides the fault; a frame written a moment earlier,
        // which is every real frame, is found and compared against itself.
        db.dao().insertBattery(battery(t = now - 500L, soc = soc))
        return led.reconcileWithSoc(before, soc, charging, now)
    }
}