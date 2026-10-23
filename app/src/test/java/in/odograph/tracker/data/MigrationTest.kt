package `in`.odograph.tracker.data

import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Version 1 was never exported, so MigrationTestHelper cannot drive this. Building a v1-shaped
 * database from the original DDL and running the real migration against it tests the same thing:
 * that the statements apply and that existing drives survive.
 */
@RunWith(RobolectricTestRunner::class)
class MigrationTest {

    private val v1Trips = """
        CREATE TABLE IF NOT EXISTS `trips` (
            `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
            `startedAt` INTEGER NOT NULL, `endedAt` INTEGER,
            `distanceM` REAL NOT NULL, `durationS` INTEGER NOT NULL,
            `movingS` INTEGER NOT NULL, `maxSpeedMps` REAL NOT NULL,
            `avgSpeedMps` REAL NOT NULL, `slowestKmMps` REAL NOT NULL,
            `startLat` REAL, `startLon` REAL, `endLat` REAL, `endLon` REAL,
            `clusterId` INTEGER, `socStart` REAL, `socEnd` REAL, `energyKwh` REAL,
            `syncedAt` INTEGER)
    """.trimIndent()

    // The v2 DDL is the exported 2.json schema. Running MIGRATION_2_3 against it proves the
    // upgrade is purely additive: nothing here is touched once the battery table exists.
    private val v2Trips = """
        CREATE TABLE IF NOT EXISTS `trips` (
            `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
            `startedAt` INTEGER NOT NULL, `endedAt` INTEGER,
            `distanceM` REAL NOT NULL, `durationS` INTEGER NOT NULL,
            `movingS` INTEGER NOT NULL, `maxSpeedMps` REAL NOT NULL,
            `avgSpeedMps` REAL NOT NULL, `slowestKmMps` REAL NOT NULL,
            `startLat` REAL, `startLon` REAL, `endLat` REAL, `endLon` REAL,
            `clusterId` INTEGER, `startPlaceId` INTEGER, `endPlaceId` INTEGER,
            `syncedAt` INTEGER, `socStart` REAL, `socEnd` REAL, `energyKwh` REAL)
    """.trimIndent()

    private val v2Points = """
        CREATE TABLE IF NOT EXISTS `points` (
            `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
            `tripId` INTEGER NOT NULL, `t` INTEGER NOT NULL,
            `lat` REAL NOT NULL, `lon` REAL NOT NULL, `speedMps` REAL NOT NULL,
            `bearingDeg` REAL, `altitudeM` REAL, `accuracyM` REAL NOT NULL,
            `interpolated` INTEGER NOT NULL)
    """.trimIndent()

    private val v2Places = """
        CREATE TABLE IF NOT EXISTS `places` (
            `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
            `lat` REAL NOT NULL, `lon` REAL NOT NULL, `visits` INTEGER NOT NULL,
            `label` TEXT, `autoName` TEXT, `geocodedAt` INTEGER)
    """.trimIndent()

    private var helper: SupportSQLiteOpenHelper? = null

    private fun openV4(): SupportSQLiteDatabase {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        ctx.deleteDatabase("migration-test.db")
        val h = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ctx)
                .name("migration-test.db")
                .callback(object : SupportSQLiteOpenHelper.Callback(4) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        // The v4 trips table is the v2 shape plus the cost column 3->4 added.
                        db.execSQL(v2Trips.replace("`energyKwh` REAL)", "`energyKwh` REAL, `costInr` REAL)"))
                        db.execSQL(v2Points)
                        db.execSQL(v2Places)
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, old: Int, new: Int) = Unit
                })
                .build()
        )
        helper = h
        return h.writableDatabase
    }

    private fun openV1(): SupportSQLiteDatabase {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        ctx.deleteDatabase("migration-test.db")
        val h = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ctx)
                .name("migration-test.db")
                .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(v1Trips)
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, old: Int, new: Int) = Unit
                })
                .build()
        )
        helper = h
        return h.writableDatabase
    }

    private fun openV2(): SupportSQLiteDatabase {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        ctx.deleteDatabase("migration-test.db")
        val h = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ctx)
                .name("migration-test.db")
                .callback(object : SupportSQLiteOpenHelper.Callback(2) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(v2Trips)
                        db.execSQL(v2Points)
                        db.execSQL(v2Places)
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, old: Int, new: Int) = Unit
                })
                .build()
        )
        helper = h
        return h.writableDatabase
    }

    private val v5ChargeEvents = """
        CREATE TABLE IF NOT EXISTS `charge_events` (
            `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
            `startTime` INTEGER NOT NULL, `startSoc` REAL,
            `endTime` INTEGER, `endSoc` REAL, `energyKwh` REAL NOT NULL,
            `peakPowerKw` REAL, `kind` INTEGER, `costInr` REAL)
    """.trimIndent()

    /** The v5 shape: v4 plus the elevation columns 4->5 added. */
    private fun openV5(): SupportSQLiteDatabase {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        ctx.deleteDatabase("migration-test.db")
        val h = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ctx)
                .name("migration-test.db")
                .callback(object : SupportSQLiteOpenHelper.Callback(5) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            v2Trips.replace("`energyKwh` REAL)", "`energyKwh` REAL, `costInr` REAL, `elevGainM` REAL NOT NULL DEFAULT 0, `elevLossM` REAL NOT NULL DEFAULT 0)")
                        )
                        db.execSQL(v5ChargeEvents)
                        db.execSQL(v2Points)
                        db.execSQL(v2Places)
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, old: Int, new: Int) = Unit
                })
                .build()
        )
        helper = h
        return h.writableDatabase
    }

    private val v6Battery = """
        CREATE TABLE IF NOT EXISTS `battery` (
            `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
            `tripId` INTEGER NOT NULL, `t` INTEGER NOT NULL,
            `socPercent` REAL, `charging` INTEGER, `rangeKm` REAL,
            `chargingPowerKw` REAL, `workingVoltage` REAL, `workingCurrent` REAL)
    """.trimIndent()

    private val v6ChargeEvents = """
        CREATE TABLE IF NOT EXISTS `charge_events` (
            `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
            `startTime` INTEGER NOT NULL, `startSoc` REAL,
            `endTime` INTEGER, `endSoc` REAL, `energyKwh` REAL NOT NULL,
            `peakPowerKw` REAL, `kind` INTEGER, `costInr` REAL,
            `samplesTotal` INTEGER NOT NULL DEFAULT 0,
            `samplesAbove` INTEGER NOT NULL DEFAULT 0,
            `enteredRateInr` REAL, `enteredBillInr` REAL, `gstRatePct` REAL)
    """.trimIndent()

    /** The v6 shape: v5 plus the charge evidence 5->6 added, and the battery table from 2->3. */
    private fun openV6(): SupportSQLiteDatabase {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        ctx.deleteDatabase("migration-test.db")
        val h = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ctx)
                .name("migration-test.db")
                .callback(object : SupportSQLiteOpenHelper.Callback(6) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            v2Trips.replace("`energyKwh` REAL)", "`energyKwh` REAL, `costInr` REAL, `elevGainM` REAL NOT NULL DEFAULT 0, `elevLossM` REAL NOT NULL DEFAULT 0)")
                        )
                        db.execSQL(v6ChargeEvents)
                        db.execSQL(v6Battery)
                        db.execSQL(v2Points)
                        db.execSQL(v2Places)
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, old: Int, new: Int) = Unit
                })
                .build()
        )
        helper = h
        return h.writableDatabase
    }

    /** The v7 shape: v6 plus the reminder table and the richer battery columns 6->7 added. */
    private fun openV7(): SupportSQLiteDatabase {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        ctx.deleteDatabase("migration-test.db")
        val h = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ctx)
                .name("migration-test.db")
                .callback(object : SupportSQLiteOpenHelper.Callback(7) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            v2Trips.replace("`energyKwh` REAL)", "`energyKwh` REAL, `costInr` REAL, `elevGainM` REAL NOT NULL DEFAULT 0, `elevLossM` REAL NOT NULL DEFAULT 0)")
                        )
                        db.execSQL(v6ChargeEvents)
                        db.execSQL(v2Points)
                        db.execSQL(v2Places)
                        db.execSQL(
                            """CREATE TABLE IF NOT EXISTS `battery` (
                                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                                `tripId` INTEGER NOT NULL, `t` INTEGER NOT NULL,
                                `socPercent` REAL, `charging` INTEGER, `rangeKm` REAL,
                                `chargingPowerKw` REAL, `workingVoltage` REAL, `workingCurrent` REAL,
                                `odometerKm` REAL, `batteryEnergyKwh` REAL, `chargeTimeRemainingMin` INTEGER,
                                `distanceSinceLastChargeKm` REAL, `powerUsageSinceLastChargeKwh` REAL)"""
                        )
                        db.execSQL(
                            """CREATE TABLE IF NOT EXISTS `price_reminders` (
                                `eventId` INTEGER NOT NULL PRIMARY KEY,
                                `raisedAt` INTEGER NOT NULL, `ignoredAt` INTEGER)"""
                        )
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, old: Int, new: Int) = Unit
                })
                .build()
        )
        helper = h
        return h.writableDatabase
    }

    @After
    fun tearDown() {
        helper?.close()
    }

    @Test
    fun `migrating from v1 keeps existing drives and adds the new columns`() {
        val db = openV1()
        db.execSQL(
            """INSERT INTO trips (startedAt, endedAt, distanceM, durationS, movingS,
               maxSpeedMps, avgSpeedMps, slowestKmMps)
               VALUES (1000, 2000, 5000.0, 60, 55, 20.0, 18.0, 4.0)"""
        )

        OdographDb.MIGRATION_1_2.migrate(db)

        db.query("SELECT startedAt, distanceM, startPlaceId FROM trips").use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.getLong(0)).isEqualTo(1000L)
            assertThat(c.getDouble(1)).isEqualTo(5000.0)
            assertThat(c.isNull(2)).`as`("startPlaceId defaults to null").isTrue()
        }
    }

    @Test
    fun `migrating from v1 creates the places table`() {
        val db = openV1()
        OdographDb.MIGRATION_1_2.migrate(db)

        db.execSQL("INSERT INTO places (lat, lon, visits) VALUES (12.97, 77.59, 3)")
        db.query("SELECT lat, lon, visits, label, autoName FROM places").use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.getDouble(0)).isEqualTo(12.97)
            assertThat(c.getInt(2)).isEqualTo(3)
            assertThat(c.isNull(3)).isTrue()
        }
    }

    @Test
    fun `migrating from v2 keeps existing drives, points, and places intact`() {
        val db = openV2()
        db.execSQL(
            """INSERT INTO trips (startedAt, endedAt, distanceM, durationS, movingS,
               maxSpeedMps, avgSpeedMps, slowestKmMps, startPlaceId, endPlaceId)
               VALUES (1000, 2000, 5000.0, 60, 55, 20.0, 18.0, 4.0, 1, 1)"""
        )
        db.execSQL(
            """INSERT INTO points (tripId, t, lat, lon, speedMps, accuracyM, interpolated)
               VALUES (1, 1000, 12.97, 77.59, 0.0, 5.0, 0)"""
        )
        db.execSQL("INSERT INTO places (lat, lon, visits) VALUES (12.97, 77.59, 3)")

        OdographDb.MIGRATION_2_3.migrate(db)

        db.query("SELECT startedAt, distanceM, startPlaceId FROM trips").use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.getLong(0)).isEqualTo(1000L)
            assertThat(c.getDouble(1)).isEqualTo(5000.0)
            assertThat(c.getLong(2)).isEqualTo(1L)
        }
        db.query("SELECT lat, lon FROM points").use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.getDouble(0)).isEqualTo(12.97)
            assertThat(c.getDouble(1)).isEqualTo(77.59)
        }
        db.query("SELECT visits FROM places").use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.getInt(0)).isEqualTo(3)
        }
    }

    @Test
    fun `migrating from v4 adds the elevation columns for battery-context totals`() {
        val db = openV4()
        db.execSQL(
            """INSERT INTO trips (startedAt, endedAt, distanceM, durationS, movingS,
               maxSpeedMps, avgSpeedMps, slowestKmMps)
               VALUES (1000, 2000, 5000.0, 60, 55, 20.0, 18.0, 4.0)"""
        )

        OdographDb.MIGRATION_4_5.migrate(db)

        // Existing drives survive with a honest flat-road default of zero climb.
        db.query("SELECT distanceM, elevGainM, elevLossM FROM trips").use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.getDouble(0)).isEqualTo(5000.0)
            assertThat(c.getDouble(1)).isEqualTo(0.0)
            assertThat(c.getDouble(2)).isEqualTo(0.0)
        }
        // The new columns accept the values recovery writes.
        db.execSQL("UPDATE trips SET elevGainM = 214.0, elevLossM = 98.0 WHERE startedAt = 1000")
    }

    @Test
    fun `migrating from v5 adds the charge evidence and driver-price columns`() {
        val db = openV5()
        db.execSQL(
            """INSERT INTO charge_events (startTime, startSoc, endTime, endSoc, energyKwh, peakPowerKw, kind, costInr)
               VALUES (1000, 30.0, 3600000, 60.0, 14.76, 7.4, 0, 118.08)"""
        )

        OdographDb.MIGRATION_5_6.migrate(db)

        // Existing sessions survive with a honest no-evidence default; the counts accept updates.
        db.query("SELECT energyKwh, samplesTotal, samplesAbove FROM charge_events").use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.getDouble(0)).isEqualTo(14.76)
            assertThat(c.getInt(1)).isEqualTo(0)
            assertThat(c.getInt(2)).isEqualTo(0)
        }
        // The driver-price columns accept what the dialog writes.
        db.execSQL(
            "UPDATE charge_events SET samplesTotal = 42, samplesAbove = 40, " +
                "enteredRateInr = 20.0, enteredBillInr = NULL, gstRatePct = 18.0 WHERE startTime = 1000"
        )
        db.query("SELECT samplesTotal, samplesAbove, enteredRateInr, gstRatePct FROM charge_events").use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.getInt(0)).isEqualTo(42)
            assertThat(c.getInt(1)).isEqualTo(40)
            assertThat(c.getDouble(2)).isEqualTo(20.0)
            assertThat(c.getDouble(3)).isEqualTo(18.0)
        }
    }

    @Test
    fun `migrating from v2 adds the battery table the telematics poller writes to`() {
        val db = openV2()
        db.execSQL(
            """INSERT INTO trips (startedAt, endedAt, distanceM, durationS, movingS,
               maxSpeedMps, avgSpeedMps, slowestKmMps)
               VALUES (1000, 2000, 5000.0, 60, 55, 20.0, 18.0, 4.0)"""
        )

        OdographDb.MIGRATION_2_3.migrate(db)

        // The battery table accepts a row for a trip and the index it was built with works.
        db.execSQL(
            """INSERT INTO battery (tripId, t, socPercent, charging, rangeKm)
               VALUES (1, 1500, 82.0, 1, 210)"""
        )
        db.query(
            """SELECT tripId, socPercent, charging, rangeKm FROM battery
               WHERE tripId = ? AND t = ?""",
            arrayOf(1L, 1500L)
        ).use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.getLong(0)).isEqualTo(1L)
            assertThat(c.getDouble(1)).isEqualTo(82.0)
            assertThat(c.getInt(2)).isEqualTo(1)
            assertThat(c.getDouble(3)).isEqualTo(210.0)
        }
    }

    @Test
    fun `migrating from v6 adds the reminder table and the richer battery columns`() {
        val db = openV6()
        db.execSQL(
            """INSERT INTO battery (tripId, t, socPercent, charging, rangeKm, workingVoltage, workingCurrent)
               VALUES (1, 1500, 82.0, 1, 210, 178.5, 40)"""
        )
        db.execSQL(
            """INSERT INTO charge_events (startTime, energyKwh, kind, costInr, samplesTotal, samplesAbove)
               VALUES (1000, 14.76, 0, 118.08, 42, 40)"""
        )

        OdographDb.MIGRATION_6_7.migrate(db)

        // The parked frame keeps its values, and the new MG charge fields accept what the poller
        // writes: odometer, stored energy, minutes remaining, and the since-last-charge pair.
        db.execSQL(
            """INSERT INTO battery (tripId, t, socPercent, charging, rangeKm,
                                    odometerKm, batteryEnergyKwh, chargeTimeRemainingMin,
                                    distanceSinceLastChargeKm, powerUsageSinceLastChargeKwh)
               VALUES (-1, 2000, 78.0, 0, 130, 31042.7, 38.5, NULL, 4.2, 1.7)"""
        )
        db.query("SELECT socPercent, odometerKm, powerUsageSinceLastChargeKwh FROM battery WHERE tripId = -1").use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.getDouble(0)).isEqualTo(78.0)
            assertThat(c.getDouble(1)).isEqualTo(31042.7)
            assertThat(c.getDouble(2)).isEqualTo(1.7)
        }
        // The reminder table accepts the durable ask the poller writes on an unpriced fast close.
        db.execSQL("INSERT INTO price_reminders (eventId, raisedAt) VALUES (1, 5000)")
        db.query("SELECT eventId, raisedAt, ignoredAt FROM price_reminders").use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.getLong(0)).isEqualTo(1L)
            assertThat(c.getLong(1)).isEqualTo(5000L)
            assertThat(c.isNull(2)).isTrue()
        }
        // The reminder row updates the way the dialog writes its decline.
        db.execSQL("UPDATE price_reminders SET ignoredAt = 9000 WHERE eventId = 1")
    }

    @Test
    fun `migrating from v7 adds wall-meter, location columns and reclassifies mislabelled fast sessions`() {
        val db = openV7()
        // A 30 kW public charger that the v0.1.0 power bug mislabelled SLOW (0): 15.5 kWh in
        // roughly half an hour is ~30 kW average — the reclassification must flip it to FAST.
        db.execSQL(
            """INSERT INTO charge_events (startTime, endTime, energyKwh, peakPowerKw, kind, costInr)
               VALUES (1000, 1900000, 15.5, 0.0, 0, 124.0)"""
        )
        // A genuine overnight home charge stays SLOW: 15 kWh across 6 h is ~2.5 kW.
        db.execSQL(
            """INSERT INTO charge_events (startTime, endTime, energyKwh, peakPowerKw, kind, costInr)
               VALUES (2000000, 6000000 + 2000000, 15.0, 0.0, 0, 120.0)"""
        )

        OdographDb.MIGRATION_7_8.migrate(db)

        // The new columns exist and accept what the poller and driver write.
        db.execSQL(
            "UPDATE charge_events SET deliveredKwh = 17.4, placeId = 1, lat = 12.97, lon = 77.59 WHERE startTime = 1000"
        )
        db.query(
            "SELECT startTime, kind, deliveredKwh, placeId, lat, lon FROM charge_events WHERE startTime = 1000"
        ).use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.getInt(1)).isEqualTo(1) // FAST after reclassification.
            assertThat(c.getDouble(2)).isEqualTo(17.4)
            assertThat(c.getLong(3)).isEqualTo(1L)
            assertThat(c.getDouble(4)).isEqualTo(12.97)
            assertThat(c.getDouble(5)).isEqualTo(77.59)
        }
        // The long slow home session was not touched.
        db.query(
            "SELECT kind FROM charge_events WHERE startTime = 2000000"
        ).use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.getInt(0)).isEqualTo(0) // SLOW stays SLOW.
        }
    }

    /**
     * Every session already in the table was built from live frames, so false is the correct
     * backfill and not merely a convenient default: marking existing rows as reconstructed would
     * tell the driver the app had guessed at charges it actually watched happen.
     */
    @Test
    fun `migrating from v9 marks existing sessions as watched rather than reconstructed`() {
        val db = openV7()
        OdographDb.MIGRATION_7_8.migrate(db)
        OdographDb.MIGRATION_8_9.migrate(db)
        db.execSQL(
            """INSERT INTO charge_events (startTime, endTime, energyKwh, peakPowerKw, kind, costInr)
               VALUES (1000, 1900000, 15.5, 7.4, 0, 124.0)"""
        )

        OdographDb.MIGRATION_9_10.migrate(db)

        db.query("SELECT reconstructed FROM charge_events WHERE startTime = 1000").use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.getInt(0)).`as`("a session the box watched").isEqualTo(0)
        }
        // And the column accepts what the reconciler writes.
        db.execSQL("UPDATE charge_events SET reconstructed = 1 WHERE startTime = 1000")
        db.query("SELECT reconstructed FROM charge_events WHERE startTime = 1000").use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.getInt(0)).isEqualTo(1)
        }
    }

    /**
     * The car's own trip counters, kept beside our own figure rather than instead of it. Nullable
     * and backfilled with nothing: drives recorded before this have no reading, and inventing one
     * would fabricate the very evidence the comparison exists to gather.
     */
    @Test
    fun `migrating from v10 makes room for what the car counted`() {
        val db = openV7()
        OdographDb.MIGRATION_7_8.migrate(db)
        OdographDb.MIGRATION_8_9.migrate(db)
        OdographDb.MIGRATION_9_10.migrate(db)
        db.execSQL(
            """INSERT INTO trips
               (startedAt, endedAt, distanceM, durationS, movingS, maxSpeedMps, avgSpeedMps,
                slowestKmMps, elevGainM, elevLossM)
               VALUES (1000, 2000, 5000.0, 600, 540, 18.0, 9.0, 3.0, 0.0, 0.0)"""
        )

        OdographDb.MIGRATION_10_11.migrate(db)

        db.query("SELECT carEnergyKwh, carDistanceKm FROM trips WHERE startedAt = 1000").use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.isNull(0)).`as`("no reading, not a reading of zero").isTrue()
            assertThat(c.isNull(1)).isTrue()
        }
        db.execSQL("UPDATE trips SET carEnergyKwh = 2.5, carDistanceKm = 18.4 WHERE startedAt = 1000")
        db.query("SELECT carEnergyKwh, carDistanceKm FROM trips WHERE startedAt = 1000").use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.getDouble(0)).isEqualTo(2.5)
            assertThat(c.getDouble(1)).isEqualTo(18.4)
        }
    }

    /**
     * Only five of the thirty fields the telematics library exposes were being stored. This makes
     * room for the ones that matter — whether the climate control was running, what the car calls
     * the charge it is taking, the pack size it reports — all nullable, because a frame that was
     * never recorded cannot be reconstructed and a zero would be a reading that never happened.
     */
    @Test
    fun `migrating from v11 makes room for the readings that were being discarded`() {
        val db = openV7()
        OdographDb.MIGRATION_7_8.migrate(db)
        OdographDb.MIGRATION_8_9.migrate(db)
        OdographDb.MIGRATION_9_10.migrate(db)
        OdographDb.MIGRATION_10_11.migrate(db)
        db.execSQL("INSERT INTO battery (tripId, t, socPercent) VALUES (1, 1000, 80.0)")

        OdographDb.MIGRATION_11_12.migrate(db)

        db.query(
            "SELECT climateRunning, interiorTempC, chargingType, pluggedIn, carCapacityKwh, auxVoltage " +
                "FROM battery WHERE t = 1000"
        ).use { c ->
            assertThat(c.moveToFirst()).isTrue()
            (0..5).forEach { assertThat(c.isNull(it)).`as`("column $it").isTrue() }
        }
        db.execSQL(
            "UPDATE battery SET climateRunning = 1, interiorTempC = 26, chargingType = 2, " +
                "pluggedIn = 1, carCapacityKwh = 52.9, auxVoltage = 12.6 WHERE t = 1000"
        )
        db.query("SELECT climateRunning, carCapacityKwh FROM battery WHERE t = 1000").use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.getInt(0)).isEqualTo(1)
            assertThat(c.getDouble(1)).isEqualTo(52.9)
        }
        // And the drive-level share the efficiency split reads.
        db.execSQL(
            """INSERT INTO trips
               (startedAt, endedAt, distanceM, durationS, movingS, maxSpeedMps, avgSpeedMps,
                slowestKmMps, elevGainM, elevLossM)
               VALUES (1000, 2000, 5000.0, 600, 540, 18.0, 9.0, 3.0, 0.0, 0.0)"""
        )
        db.execSQL("UPDATE trips SET climateShare = 0.75 WHERE startedAt = 1000")
        db.query("SELECT climateShare FROM trips WHERE startedAt = 1000").use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.getDouble(0)).isEqualTo(0.75)
        }
    }

    /**
     * The rest of what the car sends. A sweep rather than another field at a time: a column is
     * cheap, and a frame that goes by unrecorded is evidence destroyed. All nullable, because a
     * frame that never carried a reading must not gain a zero.
     */
    @Test
    fun `migrating from v12 makes room for the rest of the frame`() {
        val db = openV7()
        OdographDb.MIGRATION_7_8.migrate(db)
        OdographDb.MIGRATION_8_9.migrate(db)
        OdographDb.MIGRATION_9_10.migrate(db)
        OdographDb.MIGRATION_10_11.migrate(db)
        OdographDb.MIGRATION_11_12.migrate(db)
        db.execSQL("INSERT INTO battery (tripId, t, socPercent) VALUES (1, 1000, 80.0)")

        OdographDb.MIGRATION_12_13.migrate(db)

        db.query(
            "SELECT carJourneyId, tyreFlPsi, carGpsStatus, chargerSupplier, staticDrainRaw " +
                "FROM battery WHERE t = 1000"
        ).use { c ->
            assertThat(c.moveToFirst()).isTrue()
            (0..4).forEach {
                assertThat(c.isNull(it)).`as`("an unrecorded reading, column $it").isTrue()
            }
        }
        // And every new column accepts what the poller writes.
        db.execSQL(
            "UPDATE battery SET carJourneyId = 4471, carJourneyDistanceRaw = 138, " +
                "engineStatusRaw = 1, powerModeRaw = 2, handbrake = 0, " +
                "tyreFlPsi = 32.5, tyreFrPsi = 32.0, tyreRlPsi = 31.5, tyreRrPsi = 31.0, " +
                "carGpsSatellites = 9, carGpsStatus = 'FIX_3D', carSpeedKmh = 47.0, " +
                "chargerId = 'PILE-1', chargerSupplier = 'ChargeZone', lastChargeEndKwh = 29.8, " +
                "staticDrainRaw = 3, chargeElapsedS = 1800, dayDistanceRaw = 421, " +
                "dayPowerRaw = 64 WHERE t = 1000"
        )
        db.query(
            "SELECT carJourneyId, tyreFlPsi, carGpsStatus, chargerSupplier FROM battery WHERE t = 1000"
        ).use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.getInt(0)).isEqualTo(4471)
            assertThat(c.getDouble(1)).isEqualTo(32.5)
            assertThat(c.getString(2)).isEqualTo("FIX_3D")
            assertThat(c.getString(3)).isEqualTo("ChargeZone")
        }
    }

    /**
     * Somewhere to put a figure that was reckoned rather than measured.
     *
     * The drives this is for are the ones the telematics link was down during, which on a box
     * powered only while driving is a great many of them. What matters here is that the existing
     * measured figures are untouched and that the estimate lands in a *different* column: the
     * efficiency model selects on `energyKwh`, and an estimate sitting there would be learned
     * from, which is a failure nothing downstream could detect.
     */
    @Test
    fun `migrating from v13 separates reckoned energy from measured energy`() {
        val db = openV7()
        OdographDb.MIGRATION_7_8.migrate(db)
        OdographDb.MIGRATION_8_9.migrate(db)
        OdographDb.MIGRATION_9_10.migrate(db)
        OdographDb.MIGRATION_10_11.migrate(db)
        OdographDb.MIGRATION_11_12.migrate(db)
        OdographDb.MIGRATION_12_13.migrate(db)
        db.execSQL(
            "INSERT INTO trips (startedAt, endedAt, distanceM, durationS, movingS, " +
                "maxSpeedMps, avgSpeedMps, slowestKmMps, energyKwh, costInr) " +
                "VALUES (1000, 2000, 22000.0, 3600, 3000, 20.0, 6.1, 4.0, 3.5, 28.0)"
        )

        OdographDb.MIGRATION_13_14.migrate(db)

        // The measured drive is exactly as it was, and has gained no estimate.
        db.query(
            "SELECT energyKwh, costInr, estimatedEnergyKwh, estimatedCostInr, energySource " +
                "FROM trips WHERE startedAt = 1000"
        ).use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.getDouble(0)).isEqualTo(3.5)
            assertThat(c.getDouble(1)).isEqualTo(28.0)
            assertThat(c.isNull(2)).`as`("a measured drive gains no estimate").isTrue()
            assertThat(c.isNull(3)).isTrue()
            assertThat(c.isNull(4)).`as`("provenance is unknown for drives recorded before it").isTrue()
        }

        // A drive with no measurement can carry an estimate without ever touching energyKwh.
        db.execSQL(
            "INSERT INTO trips (startedAt, endedAt, distanceM, durationS, movingS, " +
                "maxSpeedMps, avgSpeedMps, slowestKmMps, estimatedEnergyKwh, estimatedCostInr) " +
                "VALUES (5000, 6000, 40000.0, 3600, 3400, 22.0, 11.1, 5.0, 6.4, 51.2)"
        )
        db.query(
            "SELECT energyKwh, estimatedEnergyKwh FROM trips WHERE startedAt = 5000"
        ).use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.isNull(0)).`as`("the model's column stays empty").isTrue()
            assertThat(c.getDouble(1)).isEqualTo(6.4)
        }

        // And that is what keeps it out of the learning set, which selects on energyKwh alone.
        db.query("SELECT COUNT(*) FROM trips WHERE energyKwh IS NOT NULL").use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.getInt(0)).`as`("only the measured drive is learnable").isEqualTo(1)
        }
    }

    /** Backfill is measurement, so it belongs in energyKwh — labelled, not segregated. */
    @Test
    fun `a backfilled drive is stored as measured, and says so`() {
        val db = openV7()
        OdographDb.MIGRATION_7_8.migrate(db)
        OdographDb.MIGRATION_8_9.migrate(db)
        OdographDb.MIGRATION_9_10.migrate(db)
        OdographDb.MIGRATION_10_11.migrate(db)
        OdographDb.MIGRATION_11_12.migrate(db)
        OdographDb.MIGRATION_12_13.migrate(db)
        OdographDb.MIGRATION_13_14.migrate(db)
        db.execSQL(
            "INSERT INTO trips (startedAt, endedAt, distanceM, durationS, movingS, " +
                "maxSpeedMps, avgSpeedMps, slowestKmMps, energyKwh, costInr, energySource) " +
                "VALUES (9000, 9500, 25000.0, 1800, 1700, 25.0, 13.9, 6.0, 4.0, 32.0, 'backfill')"
        )

        db.query("SELECT COUNT(*) FROM trips WHERE energyKwh IS NOT NULL").use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.getInt(0)).`as`("recovered energy is real energy").isEqualTo(1)
        }
        db.query("SELECT energySource FROM trips WHERE startedAt = 9000").use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.getString(0)).isEqualTo("backfill")
        }
    }

    /** The coolest and warmest the outside got during each drive. */
    @Test
    fun `migrating from v14 makes room for the temperature range`() {
        val db = openV7()
        listOf(
            OdographDb.MIGRATION_7_8, OdographDb.MIGRATION_8_9, OdographDb.MIGRATION_9_10,
            OdographDb.MIGRATION_10_11, OdographDb.MIGRATION_11_12, OdographDb.MIGRATION_12_13,
            OdographDb.MIGRATION_13_14
        ).forEach { it.migrate(db) }
        db.execSQL(
            "INSERT INTO trips (startedAt, endedAt, distanceM, durationS, movingS, " +
                "maxSpeedMps, avgSpeedMps, slowestKmMps, avgTempC) " +
                "VALUES (1000, 2000, 22000.0, 3600, 3000, 20.0, 6.1, 4.0, 26.5)"
        )

        OdographDb.MIGRATION_14_15.migrate(db)

        db.query("SELECT avgTempC, minTempC, maxTempC FROM trips WHERE startedAt = 1000").use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.getDouble(0)).isEqualTo(26.5)
            assertThat(c.isNull(1)).`as`("a drive recorded before this has no range").isTrue()
            assertThat(c.isNull(2)).isTrue()
        }
    }

    @Test
    fun `migrating from v16 makes room for what the sheet was sent`() {
        val db = openV7()
        listOf(
            OdographDb.MIGRATION_7_8, OdographDb.MIGRATION_8_9, OdographDb.MIGRATION_9_10,
            OdographDb.MIGRATION_10_11, OdographDb.MIGRATION_11_12, OdographDb.MIGRATION_12_13,
            OdographDb.MIGRATION_13_14, OdographDb.MIGRATION_14_15, OdographDb.MIGRATION_15_16
        ).forEach { it.migrate(db) }

        OdographDb.MIGRATION_16_17.migrate(db)

        db.execSQL("INSERT INTO docs_sent (kind, rowId, fingerprint) VALUES ('trip', 7, -42)")
        db.query("SELECT kind, rowId, fingerprint FROM docs_sent").use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.getString(0)).isEqualTo("trip")
            assertThat(c.getLong(1)).isEqualTo(7)
            assertThat(c.getLong(2)).isEqualTo(-42)
            assertThat(c.count).`as`("an upgraded box has sent nothing it can vouch for").isEqualTo(1)
        }
    }
}
