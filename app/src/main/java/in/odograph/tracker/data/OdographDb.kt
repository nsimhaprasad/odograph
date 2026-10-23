package `in`.odograph.tracker.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.File

@Database(
    entities = [TripEntity::class, PointEntity::class, PlaceEntity::class, BatteryEntity::class, ChargeEventEntity::class, DailyTelemetryEntity::class, PriceReminderEntity::class, DocsSentEntity::class],
    version = 17,
    exportSchema = true
)
abstract class OdographDb : RoomDatabase() {

    abstract fun dao(): OdographDao

    companion object {

        /** Adds places, and the two columns linking a trip to where it began and ended. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `places` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `lat` REAL NOT NULL,
                        `lon` REAL NOT NULL,
                        `visits` INTEGER NOT NULL,
                        `label` TEXT,
                        `autoName` TEXT,
                        `geocodedAt` INTEGER)"""
                )
                db.execSQL("ALTER TABLE `trips` ADD COLUMN `startPlaceId` INTEGER")
                db.execSQL("ALTER TABLE `trips` ADD COLUMN `endPlaceId` INTEGER")
            }
        }

        /** Adds the per-trip battery snapshot table the iSMART poller writes to. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `battery` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `tripId` INTEGER NOT NULL,
                        `t` INTEGER NOT NULL,
                        `socPercent` REAL,
                        `charging` INTEGER,
                        `rangeKm` REAL,
                        `chargingPowerKw` REAL,
                        `workingVoltage` REAL,
                        `workingCurrent` REAL)"""
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_battery_tripId_t` ON `battery` (`tripId`, `t`)"
                )
            }
        }

        /**
         * Battery intelligence: trip cost, charge sessions (which survive their trip being
         * culled), and per-day capture windows.
         */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `trips` ADD COLUMN `costInr` REAL")
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `charge_events` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `startTime` INTEGER NOT NULL,
                        `startSoc` REAL,
                        `endTime` INTEGER,
                        `endSoc` REAL,
                        `energyKwh` REAL NOT NULL,
                        `peakPowerKw` REAL,
                        `kind` INTEGER,
                        `costInr` REAL)"""
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_charge_events_startTime` ON `charge_events` (`startTime`)"
                )
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `daily_telemetry` (
                        `day` INTEGER NOT NULL PRIMARY KEY,
                        `firstPollAt` INTEGER NOT NULL,
                        `lastPollAt` INTEGER NOT NULL)"""
                )
            }
        }

        /** Per-trip climb and descent, the elevation context battery consumption depends on. */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `trips` ADD COLUMN `elevGainM` REAL NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `trips` ADD COLUMN `elevLossM` REAL NOT NULL DEFAULT 0")
            }
        }

        /**
         * Consistent fast-charge detection and driver-entered session costs: charge sessions now
         * keep the power-reading evidence that decides fast vs slow, and whatever the driver
         * entered to price the session (a tariff + GST or a total bill).
         */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `charge_events` ADD COLUMN `samplesTotal` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `charge_events` ADD COLUMN `samplesAbove` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `charge_events` ADD COLUMN `enteredRateInr` REAL")
                db.execSQL("ALTER TABLE `charge_events` ADD COLUMN `enteredBillInr` REAL")
                db.execSQL("ALTER TABLE `charge_events` ADD COLUMN `gstRatePct` REAL")
            }
        }

        /**
         * Persistent fast-charge price reminders and richer MG charge capture into battery rows.
         * The reminder survives whatever the app did with its live prompt: it is the durable "you
         * still owe this answer" record that surfaces at the next drive until APPLY or IGNORE.
         */
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `price_reminders` (
                        `eventId` INTEGER NOT NULL PRIMARY KEY,
                        `raisedAt` INTEGER NOT NULL,
                        `ignoredAt` INTEGER)"""
                )
                db.execSQL("ALTER TABLE `battery` ADD COLUMN `odometerKm` REAL")
                db.execSQL("ALTER TABLE `battery` ADD COLUMN `batteryEnergyKwh` REAL")
                db.execSQL("ALTER TABLE `battery` ADD COLUMN `chargeTimeRemainingMin` INTEGER")
                db.execSQL("ALTER TABLE `battery` ADD COLUMN `distanceSinceLastChargeKm` REAL")
                db.execSQL("ALTER TABLE `battery` ADD COLUMN `powerUsageSinceLastChargeKwh` REAL")
            }
        }

        /**
         * Wall-meter kWh, charge location, and historical misclassification fix: the power
         * calculation bug (v0.1.0) double-scaled already-decoded values, marking every 30 kW
         * public session as SLOW. Historical sessions are reclassified from their stored
         * energyKwh and time window (average power ≥ 10 kW → FAST), which is the closest we
         * can get — the raw-frame log only keeps the last 24 captures and per-frame charging
         * power was also corrupted.
         */
        /**
         * Keeps the outside temperature the car has been reporting all along.
         *
         * Nullable and backfilled with nothing: drives recorded before this have no temperature
         * and inventing one would put fabricated conditions into the very history the efficiency
         * figures are learned from.
         */
        /**
         * The rest of what the car sends.
         *
         * A deliberate sweep rather than another field at a time: recording costs a column and
         * cannot be done retroactively, and every frame that goes by unrecorded is evidence
         * destroyed. What these are *used* for is a separate question with a separate bar — the
         * journey id in particular is recorded here to be checked against the app's own inferred
         * boundaries before anything is allowed to depend on it.
         *
         * All nullable. A frame that never carried a reading must not gain a zero.
         */
        /**
         * Somewhere to put a figure that was reckoned rather than measured.
         *
         * The box is powered by the car and the car goes through basements, tunnels and forest, so
         * drives with no telematics frames in them are ordinary. Those drives used to keep their
         * nulls forever. Now they can carry an indicative figure — in its own column, because
         * `energyKwh` is what the efficiency model learns from and a model fed its own output
         * cannot tell that it has stopped learning anything.
         */
        /** What the sheet holds of each drive and charge. Starts empty: nothing is vouched for yet. */
        val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `docs_sent` (`kind` TEXT NOT NULL, " +
                        "`rowId` INTEGER NOT NULL, `fingerprint` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`kind`, `rowId`))"
                )
            }
        }

        /** The coolest and warmest the outside got during each drive. Nullable, backfilled by nothing. */
        val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `trips` ADD COLUMN `driveMode` TEXT")
            }
        }

        val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `trips` ADD COLUMN `minTempC` REAL")
                db.execSQL("ALTER TABLE `trips` ADD COLUMN `maxTempC` REAL")
            }
        }

        val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                listOf(
                    "estimatedEnergyKwh" to "REAL",
                    "estimatedCostInr" to "REAL",
                    "energySource" to "TEXT"
                ).forEach { (name, type) ->
                    db.execSQL("ALTER TABLE `trips` ADD COLUMN `$name` $type")
                }
            }
        }

        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                listOf(
                    "carJourneyId" to "INTEGER", "carJourneyDistanceRaw" to "INTEGER",
                    "engineStatusRaw" to "INTEGER", "powerModeRaw" to "INTEGER",
                    "handbrake" to "INTEGER",
                    "tyreFlPsi" to "REAL", "tyreFrPsi" to "REAL",
                    "tyreRlPsi" to "REAL", "tyreRrPsi" to "REAL",
                    "carGpsSatellites" to "INTEGER", "carGpsStatus" to "TEXT",
                    "carSpeedKmh" to "REAL",
                    "chargerId" to "TEXT", "chargerSupplier" to "TEXT",
                    "lastChargeEndKwh" to "REAL", "staticDrainRaw" to "INTEGER",
                    "chargeElapsedS" to "INTEGER",
                    "dayDistanceRaw" to "INTEGER", "dayPowerRaw" to "INTEGER"
                ).forEach { (name, type) ->
                    db.execSQL("ALTER TABLE `battery` ADD COLUMN `$name` $type")
                }
            }
        }

        /**
         * Keeps the readings the car was already sending and nobody was writing down.
         *
         * Only five of the thirty fields the telematics library exposes were being stored. Most of
         * the rest are genuinely uninteresting — which door is open — but these are not: whether
         * the climate control was running is the largest non-motive load there is, the charge type
         * is the AC/DC answer the app was inferring from power samples instead of reading, and the
         * pack capacity would replace a constant typed into the source with the car's own number.
         *
         * All nullable and backfilled with nothing. A frame that was never recorded cannot be
         * reconstructed, and a zero here would be a reading that never happened.
         */
        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `battery` ADD COLUMN `climateRunning` INTEGER")
                db.execSQL("ALTER TABLE `battery` ADD COLUMN `interiorTempC` INTEGER")
                db.execSQL("ALTER TABLE `battery` ADD COLUMN `chargingType` INTEGER")
                db.execSQL("ALTER TABLE `battery` ADD COLUMN `pluggedIn` INTEGER")
                db.execSQL("ALTER TABLE `battery` ADD COLUMN `carCapacityKwh` REAL")
                db.execSQL("ALTER TABLE `battery` ADD COLUMN `auxVoltage` REAL")
                // Denormalised onto the drive for the same reason the temperature is: every
                // efficiency question asked later is "what did this cost and under what
                // conditions", and rejoining thousands of frames to answer it is the shape of
                // query that stops being free once there are years of them.
                db.execSQL("ALTER TABLE `trips` ADD COLUMN `climateShare` REAL")
            }
        }

        /**
         * Keeps what the car's own trip counters said, beside what we measured.
         *
         * Nullable and backfilled with nothing: drives recorded before this have no reading, and
         * inventing one would put a fabricated comparison into the very evidence the comparison
         * exists to gather.
         */
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `trips` ADD COLUMN `carEnergyKwh` REAL")
                db.execSQL("ALTER TABLE `trips` ADD COLUMN `carDistanceKm` REAL")
            }
        }

        /**
         * Marks which charge sessions were watched and which were worked out afterwards.
         *
         * Everything already in the table was built from live frames, so false is the correct
         * backfill rather than a convenient default.
         */
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `charge_events` ADD COLUMN `reconstructed` INTEGER NOT NULL DEFAULT 0"
                )
            }
        }

        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `battery` ADD COLUMN `exteriorTempC` INTEGER")
                db.execSQL("ALTER TABLE `trips` ADD COLUMN `avgTempC` REAL")
            }
        }

        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `charge_events` ADD COLUMN `deliveredKwh` REAL")
                db.execSQL("ALTER TABLE `charge_events` ADD COLUMN `placeId` INTEGER")
                db.execSQL("ALTER TABLE `charge_events` ADD COLUMN `lat` REAL")
                db.execSQL("ALTER TABLE `charge_events` ADD COLUMN `lon` REAL")
                // Historical reclassification: sessions that have a valid time window and energy
                // are re-evaluated from their average power alone (ignoring the corrupt per-frame
                // samplesTotal/samplesAbove that the power bug miscalculated).
                db.execSQL(
                    """UPDATE charge_events
                       SET kind = CASE WHEN energyKwh * 3600000.0 / ((endTime - startTime) + 1) >= 10
                                       THEN 1 ELSE 0 END
                       WHERE kind IS NOT NULL AND endTime IS NOT NULL
                         AND endTime > startTime AND energyKwh > 0"""
                )
            }
        }

        const val NAME = "odograph.db"

        @Volatile
        private var instance: OdographDb? = null

        /**
         * Drops the singleton and the file behind it. Tests share one JVM, so without this a
         * previous test's rows leak into the next one and assertions quietly become meaningless.
         */
        @androidx.annotation.VisibleForTesting
        fun resetForTests(ctx: Context) = synchronized(this) {
            instance?.close()
            instance = null
            ctx.applicationContext.deleteDatabase(NAME)
        }

        fun get(ctx: Context): OdographDb = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                ctx.applicationContext, OdographDb::class.java, NAME
            )
                // The car cuts power without warning. Write-ahead logging means a torn write
                // costs one in-flight row, never the database.
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16, MIGRATION_16_17)
                .build()
                .also { instance = it }
        }

        /**
         * WAL-checkpointed copy of the live database. Call on IO; do not use while the service
         * writes. TRUNCATE folds the WAL into the main file so the copy is a single .db.
         */
        fun snapshotTo(ctx: Context, target: File) {
            // VACUUM INTO writes the whole database, write-ahead log included, from one read
            // transaction, so the copy is complete and cannot be torn by a write landing halfway
            // through. Copying the file instead left behind every row SQLite had not yet moved out
            // of its log: the backup of 18 Oct 2026 stopped at 10:28 while the box held drives
            // and a whole charge after it. SQLite before 3.27 has no VACUUM INTO, and falls back.
            target.delete()
            val vacuumed = runCatching {
                get(ctx).openHelper.writableDatabase.execSQL("VACUUM INTO ?", arrayOf(target.absolutePath))
            }.isSuccess
            if (!vacuumed) checkpointAndCopy(ctx, target)
        }

        /**
         * Moves the log into the main file, then copies the file.
         *
         * A PRAGMA sent through query() runs only when its cursor is read. This was closed unread,
         * so the checkpoint never ran at all. A checkpoint that reports itself busy has left rows
         * behind, and is refused rather than turned into a backup that silently lacks them.
         */
        fun checkpointAndCopy(ctx: Context, target: File) {
            val db = get(ctx).openHelper.writableDatabase
            val busy = db.query("PRAGMA wal_checkpoint(TRUNCATE)").use { c ->
                c.moveToFirst() && c.getInt(0) != 0
            }
            check(!busy) { "the database was busy mid-backup; try again" }
            ctx.getDatabasePath(NAME).copyTo(target, overwrite = true)
        }

        /**
         * Swaps the live database for a backup file. The original is kept as .prev for debugging.
         * Must be called while [in.odograph.tracker.record.TripRecorderService] is paused.
         * The swap is validated by reopening the database, so a corrupt upload fails here rather
         * than poisoning the next read.
         */
        fun replaceWith(ctx: Context, backup: File) {
            val bytes = backup.readBytes()
            require(bytes.size >= 16) { "not a SQLite database: ${backup.name}" }
            require(String(bytes, 0, 15, Charsets.US_ASCII) == "SQLite format 3") {
                "not a SQLite database: ${backup.name}"
            }
            val dbFile = ctx.getDatabasePath(NAME)
            val prev = File(dbFile.parentFile, NAME + ".prev")
            synchronized(this) {
                instance?.close()
                instance = null
                if (dbFile.exists()) dbFile.copyTo(prev, overwrite = true)
                backup.copyTo(dbFile, overwrite = true)
                File(dbFile.parentFile, NAME + "-wal").delete()
                File(dbFile.parentFile, NAME + "-shm").delete()
                val opened = get(ctx)
                opened
            }
        }
    }
}
