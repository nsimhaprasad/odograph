package `in`.odograph.tracker.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface OdographDao {

    @Insert
    fun insertTrip(trip: TripEntity): Long

    fun startTrip(startedAt: Long): Long = insertTrip(TripEntity(startedAt = startedAt))

    @Insert
    fun appendPoint(point: PointEntity): Long

    @Query("SELECT * FROM trips WHERE endedAt IS NULL ORDER BY startedAt DESC LIMIT 1")
    fun openTrip(): TripEntity?

    /**
     * One page of drives, newest first.
     *
     * The list screen reads this rather than the whole table. Rendering was always lazy, but the
     * loading was not: every drive ever made came into memory to show the dozen that fit on the
     * glass, which is fine for a year and not for a decade.
     */
    @Query("SELECT * FROM trips ORDER BY startedAt DESC LIMIT :limit OFFSET :offset")
    fun tripsPage(limit: Int, offset: Int): List<TripEntity>

    @Query("SELECT COUNT(*) FROM trips")
    fun tripCount(): Int

    @Query("SELECT * FROM trips ORDER BY startedAt DESC")
    fun allTrips(): List<TripEntity>

    /** Every metre every finished trip covered — the app's own lifetime odometer, plus the baseline. */
    @Query("SELECT COALESCE(SUM(distanceM), 0) FROM trips WHERE endedAt IS NOT NULL")
    fun trackedDistanceM(): Double

    /** The most recent odometer the car itself quoted, km — the ground truth for drift checks. */
    @Query("SELECT odometerKm FROM battery WHERE odometerKm IS NOT NULL ORDER BY t DESC LIMIT 1")
    fun latestCarOdoKm(): Double?

    @Query("SELECT * FROM trips WHERE id = :id")
    fun tripById(id: Long): TripEntity?

    /**
     * Closed rows short enough to be fragments of a drive rather than drives.
     *
     * Oldest first, because they are only meaningful in sequence: what identifies a shredded
     * journey is a run of these following each other within seconds.
     *
     * Open trips are excluded by `endedAt IS NOT NULL`, which matters more than it looks — a drive
     * in progress has no distance written yet, so without that clause the journey the car is
     * currently on would look like the smallest fragment of all.
     */
    @Query(
        """SELECT * FROM trips
           WHERE endedAt IS NOT NULL AND energyKwh IS NULL
             AND distanceM < :metres AND durationS < :seconds
           ORDER BY startedAt ASC"""
    )
    fun driveFragments(metres: Double, seconds: Long): List<TripEntity>

    /** Hands a fragment's points to the drive it is being stitched back into. */
    @Query("UPDATE points SET tripId = :into WHERE tripId = :from")
    fun movePointsTo(from: Long, into: Long)

    /** And its battery frames, so nothing is left pointing at a row that is about to go. */
    @Query("UPDATE battery SET tripId = :into WHERE tripId = :from")
    fun moveBatteryTo(from: Long, into: Long)

    /**
     * Carries a drive's early battery frames onto the corrected clock, the twin of [shiftPointTimes].
     *
     * A frame is stamped with the current fix's time, so when telematics connects before GNSS has
     * corrected the boot clock — exactly what immediate-on-boot polling invites — its frames land
     * in the same stale window the opening points did. The one offset the clock jump revealed moves
     * them onto the true clock too, so a drive's energy readings line up in time with its track.
     */
    @Query("UPDATE battery SET t = t + :offsetMs WHERE tripId = :tripId AND t <= :throughMs")
    fun shiftBatteryTimes(tripId: Long, offsetMs: Long, throughMs: Long)

    /** How many points a drive has, without reading a single one of them. */
    @Query("SELECT COUNT(*) FROM points WHERE tripId = :tripId")
    fun pointCountFor(tripId: Long): Int

    @Query("SELECT * FROM points WHERE tripId = :tripId ORDER BY t ASC")
    fun pointsFor(tripId: Long): List<PointEntity>

    @Query("SELECT * FROM points WHERE tripId = :tripId ORDER BY t DESC LIMIT 1")
    fun lastPointOf(tripId: Long): PointEntity?

    // ---- battery snapshots ----

    @Insert
    fun insertBattery(sample: BatteryEntity): Long

    @Query("SELECT * FROM battery WHERE tripId = :tripId ORDER BY t DESC LIMIT 1")
    fun lastBatteryOf(tripId: Long): BatteryEntity?

    @Query("SELECT * FROM battery WHERE tripId = :tripId ORDER BY t ASC")
    fun batteryRangeFor(tripId: Long): List<BatteryEntity>

    /**
     * Frames taken on drives since [since] that carry both of the car's counters, drive by drive.
     * What [in.odograph.tracker.core.SpeedRange] learns the cost of each speed from.
     */
    @Query(
        """SELECT * FROM battery WHERE tripId >= 0 AND t >= :since
           AND odometerKm IS NOT NULL AND powerUsageSinceLastChargeKwh IS NOT NULL
           ORDER BY tripId ASC, t ASC"""
    )
    fun drivingFrames(since: Long): List<BatteryEntity>

    /**
     * Writes the trip-level charge summary. Each value is only ever replaced with a real reading:
     * COALESCE keeps whatever is stored when the argument is null, so a trip that produced no
     * charge data keeps nulls (meaning "no data"), never a fabricated zero.
     */
    @Query(
        "UPDATE trips SET socStart = COALESCE(:socStart, socStart), socEnd = COALESCE(:socEnd, socEnd), " +
            "energyKwh = COALESCE(:energyKwh, energyKwh) WHERE id = :id"
    )
    fun setChargeSummary(id: Long, socStart: Double?, socEnd: Double?, energyKwh: Double?)

    @Query("UPDATE trips SET costInr = :costInr WHERE id = :id")
    fun setTripCost(id: Long, costInr: Double?)

    /**
     * Forgets a drive's energy and what was billed for it, so the sweep can reckon it afresh.
     *
     * The one deliberate route to a null energy on a closed drive. [setChargeSummary] refuses
     * nulls on purpose; this exists for the repair pass, which has found a figure the car cannot
     * physically have produced and would rather say "unknown" than keep it.
     */
    @Query("UPDATE trips SET energyKwh = NULL, costInr = NULL, energySource = NULL WHERE id = :id")
    fun clearEnergy(id: Long)

    /** Drops a drive's points from before [beforeMs]: the stale cached fix a drive was wrongly begun from. */
    @Query("DELETE FROM points WHERE tripId = :tripId AND t < :beforeMs")
    fun deletePointsBefore(tripId: Long, beforeMs: Long)

    /**
     * Carries a drive's stale opening points onto the corrected clock, through [throughMs].
     *
     * When the box wakes with the firmware's build date for a clock and GNSS or NTP corrects it
     * mid-drive, every point stamped before the correction holds the right position at the wrong
     * time. Adding the one offset the jump revealed to all of them keeps their real spacing — and
     * so the drive's real distance and duration — while moving the whole opening onto the true
     * clock. Scoped to `t <= throughMs` so it touches only the stale block, never the good tail.
     */
    @Query("UPDATE points SET t = t + :offsetMs WHERE tripId = :tripId AND t <= :throughMs")
    fun shiftPointTimes(tripId: Long, offsetMs: Long, throughMs: Long)

    /** Removes exactly these points. Called in chunks: SQLite takes at most 999 bound values. */
    @Query("DELETE FROM points WHERE id IN (:ids)")
    fun deletePointsByIds(ids: List<Long>)

    /**
     * Recent instrumented drives, newest first, for the rolling efficiency figure.
     *
     * Bounded because the consumer only ever looks at the last handful — BatteryMath's window is
     * ten — while this query would otherwise return every instrumented drive the car has ever
     * made, growing without limit for the life of the app to answer a question about ten of them.
     */
    @Query(
        """SELECT distanceM, energyKwh FROM trips
           WHERE endedAt IS NOT NULL AND energyKwh IS NOT NULL
           ORDER BY startedAt DESC LIMIT :limit"""
    )
    fun tripEnergies(limit: Int = RECENT_EFFICIENCY_TRIPS): List<TripEnergy>

    /** Sum of every known drive cost — a trip never billed (unknown rate) contributes nothing. */
    @Query("SELECT COALESCE(SUM(costInr), 0) FROM trips")
    fun totalCostInr(): Double

    @Query("DELETE FROM battery WHERE tripId = :id")
    fun deleteBatteryFor(id: Long)

    // ---- parked battery frames (the drain window's source) ----

    /**
     * SOC snapshots taken while no trip was open, so a drive never owns them. These are what a
     * parked-night vampire-drain reading is computed from; charging frames are excluded upstream.
     */
    @Query("SELECT t, socPercent FROM battery WHERE tripId = -1 ORDER BY t ASC")
    fun parkedBatteryFrames(): List<ParkedBatteryRow>

    /** The -1 parked frames are meter records, not history: rows older than this are unneeded. */
    @Query("DELETE FROM battery WHERE tripId = -1 AND t < :olderThanMs")
    fun pruneParkedFrames(olderThanMs: Long)

    /**
     * Re-files parked frames stamped at [fromMs] or later onto [tripId], returning how many moved.
     *
     * A drive opens only once movement is confirmed — a short window of fixes after the wheels
     * first turned. A telematics frame that lands in that window is written while no trip is open
     * yet, so it carries the parked bucket (-1) though the car is plainly driving. Left there it is
     * lost to the drive: the opening frame, the fullest one, missing from the energy sum, and it
     * quietly inflates the overnight-drain reading on top. When the trip opens it claims back every
     * parked frame from the window's first fix onward — frames from the genuine park before the
     * drive are older than that and stay put.
     */
    @Query("UPDATE battery SET tripId = :tripId WHERE tripId = -1 AND t >= :fromMs")
    fun claimParkedFramesSince(tripId: Long, fromMs: Long): Int

    // ---- price reminders ----

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertReminder(reminder: PriceReminderEntity)

    /** The newest fast charge still owed an answer, oldest ask down to the newest one. */
    @Query("SELECT * FROM price_reminders WHERE ignoredAt IS NULL ORDER BY raisedAt DESC LIMIT 1")
    fun newestPendingReminder(): PriceReminderEntity?

    /** Marks the driver's decline; the reminder stops resurfacing. */
    @Query("UPDATE price_reminders SET ignoredAt = :at WHERE eventId = :eventId AND ignoredAt IS NULL")
    fun ignoreReminder(eventId: Long, at: Long)

    /** The driver priced it: the ask is answered, so the durable row goes away. */
    @Delete
    fun deleteReminder(reminder: PriceReminderEntity)

    /** The session it asked about is gone, so the ask goes with it. */
    @Query("DELETE FROM price_reminders WHERE eventId = :eventId")
    fun deleteReminderFor(eventId: Long)

    // ---- charge sessions ----

    @Insert
    fun insertChargeEvent(event: ChargeEventEntity): Long

    /** The charge still awaiting more frames, i.e. not yet closed and priced. */
    @Query("SELECT * FROM charge_events WHERE kind IS NULL ORDER BY startTime DESC LIMIT 1")
    fun openChargeEvent(): ChargeEventEntity?

    @Query(
        "UPDATE charge_events SET endTime = :endTime, endSoc = :endSoc, " +
            "energyKwh = :energyKwh, peakPowerKw = :peakPowerKw, " +
            "samplesTotal = :samplesTotal, samplesAbove = :samplesAbove WHERE id = :id"
    )
    fun advanceChargeEvent(
        id: Long, endTime: Long, endSoc: Double?, energyKwh: Double,
        peakPowerKw: Double?, samplesTotal: Int, samplesAbove: Int
    )

    @Query("UPDATE charge_events SET kind = :kind, costInr = :costInr WHERE id = :id")
    fun closeChargeEvent(id: Long, kind: Int, costInr: Double)

    /** Opens a closed session again, for a charge that turned out not to be over. */
    @Query("UPDATE charge_events SET kind = NULL, costInr = NULL WHERE id = :id")
    fun reopenChargeEvent(id: Long)

    /** The odometer the car quoted at or before [t], km; null when no frame up to then carried one. */
    @Query("SELECT odometerKm FROM battery WHERE odometerKm IS NOT NULL AND t <= :t ORDER BY t DESC LIMIT 1")
    fun carOdoKmAt(t: Long): Double?

    /** The last odometer the car quoted after [after] and up to [upTo], km; null when none did. */
    @Query(
        """SELECT odometerKm FROM battery WHERE odometerKm IS NOT NULL AND t > :after AND t <= :upTo
           ORDER BY t DESC LIMIT 1"""
    )
    fun carOdoKmBetween(after: Long, upTo: Long): Double?

    /**
     * Records what the driver actually paid for a (closed) session — a tariff with GST added on
     * top, or a total bill — and rewrites the session's price from it. Kind is left untouched:
     * pricing a session never re-labels it.
     */
    @Query(
        "UPDATE charge_events SET enteredRateInr = :enteredRateInr, enteredBillInr = :enteredBillInr, " +
            "gstRatePct = :gstRatePct, costInr = :costInr WHERE id = :id"
    )
    fun setChargeCost(
        id: Long, enteredRateInr: Double?, enteredBillInr: Double?,
        gstRatePct: Double?, costInr: Double?
    )

    /** Marks a still-open session as driver-priced so its close applies the entered cost. */
    @Query(
        "UPDATE charge_events SET enteredRateInr = :enteredRateInr, enteredBillInr = :enteredBillInr, " +
            "gstRatePct = :gstRatePct WHERE id = :id"
    )
    fun setChargeCostLedger(id: Long, enteredRateInr: Double?, enteredBillInr: Double?, gstRatePct: Double?)

    @Query("SELECT * FROM charge_events WHERE id = :id")
    fun chargeEvent(id: Long): ChargeEventEntity?

    /** Attaches the resolved charge location to a session the moment it opens. */
    @Query(
        "UPDATE charge_events SET placeId = :placeId, lat = :lat, lon = :lon WHERE id = :id"
    )
    fun setChargePlace(id: Long, placeId: Long, lat: Double, lon: Double)

    /** The driver's wall-meter kWh for a session; null clears it. */
    @Query("UPDATE charge_events SET deliveredKwh = :deliveredKwh WHERE id = :id")
    fun setChargeDelivered(id: Long, deliveredKwh: Double?)

    /**
     * Driver-corrections to a closed session, written wholesale when the edit dialog is applied:
     * the battery-side kWh, the wall-meter kWh, a price (tariff + frozen GST, or a total bill —
     * bill wins), and an explicit FAST/SLOW re-labelling. Cost is recomputed by the caller.
     */
    @Query(
        "UPDATE charge_events SET energyKwh = :energyKwh, deliveredKwh = :deliveredKwh, " +
            "kind = :kind, enteredRateInr = :enteredRateInr, enteredBillInr = :enteredBillInr, " +
            "gstRatePct = :gstRatePct, costInr = :costInr WHERE id = :id"
    )
    fun setChargeEdit(
        id: Long, energyKwh: Double, deliveredKwh: Double?, kind: Int,
        enteredRateInr: Double?, enteredBillInr: Double?, gstRatePct: Double?, costInr: Double?
    )

    /**
     * Corrects the charge levels a session ran between.
     *
     * The driver thinks in percent — "it went from 25 to 60" — and for an unwatched fill those two
     * numbers are the only facts there are. Everything else about such a session is derived from
     * them, so they have to be editable rather than frozen at whatever the last frame happened to
     * catch.
     */
    @Query("UPDATE charge_events SET startSoc = :startSoc, endSoc = :endSoc WHERE id = :id")
    fun setChargeSoc(id: Long, startSoc: Double?, endSoc: Double?)

    /**
     * The most recent completed charge sessions that began before [ms] — the fills this drive
     * burned through. Priced-only, newest first, so a road trip where some refills were home and
     * some were fast gets both voices heard.
     */
    @Query("SELECT * FROM charge_events WHERE kind IS NOT NULL AND startTime < :ms ORDER BY startTime DESC LIMIT :limit")
    fun fillsBefore(ms: Long, limit: Int = 5): List<ChargeEventEntity>

    @Query("SELECT * FROM charge_events ORDER BY startTime ASC")
    fun allChargeEvents(): List<ChargeEventEntity>

    /** Removes one session. For the repair pass, which deletes a reconstruction that duplicates a watched fill. */
    @Query("DELETE FROM charge_events WHERE id = :id")
    fun deleteChargeEvent(id: Long)

    // ---- keeping the ledger honest against the state of charge ----

    /**
     * The newest state-of-charge reading on record, from any source.
     *
     * Drive frames and parked frames alike: what matters is the last thing the car said about its
     * pack, not which row it happens to live under. This is the baseline a later reading is
     * compared against to find energy that arrived with nobody watching.
     */
    @Query(
        "SELECT * FROM battery WHERE socPercent IS NOT NULL AND t < :before ORDER BY t DESC LIMIT 1"
    )
    fun lastSocBefore(before: Long): BatteryEntity?

    /**
     * The last charge level read while the car was not charging, before [before].
     *
     * Where a fill began, when the box only woke into it: the frames of the fill itself are
     * charging frames, so they cannot be mistaken for the level the plug went in at.
     */
    @Query(
        """SELECT * FROM battery WHERE socPercent IS NOT NULL AND (charging IS NULL OR charging = 0)
           AND t < :before ORDER BY t DESC LIMIT 1"""
    )
    fun lastRestingSocBefore(before: Long): BatteryEntity?

    /**
     * Every frame in a window, whatever trip it was filed under, oldest first.
     *
     * A charge's frames land under the drive that just arrived until the car has stood long
     * enough to count as parked, and under no trip after that, so the charge screen finds them by
     * time. Unindexed on `t` alone; the window is one charge and the table is small.
     */
    @Query("SELECT * FROM battery WHERE t >= :from AND t <= :to ORDER BY t")
    fun batteryBetween(from: Long, to: Long): List<BatteryEntity>

    @Query("SELECT * FROM charge_events WHERE id = :id")
    fun chargeEventById(id: Long): ChargeEventEntity?

    /**
     * Near-full frames that carry both the charge level and the energy held, newest first.
     *
     * Dividing one by the other gives the pack size the car is implicitly claiming, which is the
     * only capacity figure this vehicle ever offers — it does not send totalBatteryCapacityKwh at
     * all, as a live poll confirmed. Near full because the division's error grows as the
     * denominator falls: at 20% a single rounded percent moves the answer by five.
     */
    @Query(
        """SELECT socPercent, batteryEnergyKwh FROM battery
           WHERE socPercent >= :minSoc AND batteryEnergyKwh IS NOT NULL AND socPercent IS NOT NULL
           ORDER BY t DESC LIMIT :limit"""
    )
    fun capacityClues(minSoc: Double, limit: Int = 40): List<CapacityClue>

    /** The most recent session in the ledger, open or closed. */
    @Query("SELECT * FROM charge_events ORDER BY startTime DESC LIMIT 1")
    fun latestChargeEvent(): ChargeEventEntity?

    /**
     * How far the car travelled between two moments.
     *
     * A window containing a drive cannot have its endpoints read as a pure charge: the pack was
     * being emptied at the same time, so whatever rise survives is a floor on what went in rather
     * than the whole of it.
     */
    @Query(
        """SELECT COALESCE(SUM(distanceM), 0) FROM trips
           WHERE startedAt >= :from AND startedAt <= :to"""
    )
    fun distanceBetween(from: Long, to: Long): Double

    /** Writes a session the app worked out afterwards rather than watched happening. */
    @Query(
        """UPDATE charge_events SET endTime = :endTime, endSoc = :endSoc,
           energyKwh = :energyKwh, reconstructed = 1 WHERE id = :id"""
    )
    fun extendReconstructed(id: Long, endTime: Long, endSoc: Double, energyKwh: Double)

    @Query("SELECT * FROM charge_events WHERE startTime >= :fromMs AND startTime < :toMs ORDER BY startTime DESC")
    fun chargeEventsBetween(fromMs: Long, toMs: Long): List<ChargeEventEntity>

    // ---- daily coverage ----

    /** The day's row exists in three flavours: absent, fresh, or already widened. */
    @Query("INSERT OR IGNORE INTO daily_telemetry(day, firstPollAt, lastPollAt) VALUES(:day, :first, :last)")
    fun insertTelemetryDayIfAbsent(day: Int, first: Long, last: Long)

    @Query("UPDATE daily_telemetry SET lastPollAt = :last WHERE day = :day")
    fun setTelemetryDayLast(day: Int, last: Long)

    @Query("SELECT * FROM daily_telemetry ORDER BY day ASC")
    fun allTelemetryDays(): List<DailyTelemetryEntity>

    @Query("SELECT * FROM daily_telemetry WHERE day = :day")
    fun telemetryDay(day: Int): DailyTelemetryEntity?

    @Query("SELECT COUNT(*) FROM points WHERE tripId = :tripId")
    fun pointCount(tripId: Long): Int

    @Query(
        """UPDATE trips SET endedAt = :endedAt, distanceM = :distanceM,
           durationS = :durationS, movingS = :movingS, maxSpeedMps = :maxSpeedMps,
           avgSpeedMps = :avgSpeedMps, slowestKmMps = :slowestKmMps,
           elevGainM = :elevGainM, elevLossM = :elevLossM WHERE id = :id"""
    )
    fun finishTrip(
        id: Long, endedAt: Long, distanceM: Double, durationS: Long,
        movingS: Long, maxSpeedMps: Float, avgSpeedMps: Double, slowestKmMps: Double,
        elevGainM: Double, elevLossM: Double
    )

    @Query("UPDATE trips SET startLat = :lat, startLon = :lon WHERE id = :id")
    fun setOrigin(id: Long, lat: Double, lon: Double)

    @Query("UPDATE trips SET endLat = :lat, endLon = :lon WHERE id = :id")
    fun setDestination(id: Long, lat: Double, lon: Double)

    @Query("UPDATE trips SET startedAt = :startedAt WHERE id = :id")
    fun setStartedAt(id: Long, startedAt: Long)

    /**
     * Corrects one stored top speed, leaving everything else about the trip alone.
     *
     * Surgical on purpose: recomputing a whole finished trip would also move its distance, its
     * energy and its cost, and a repair that quietly rewrites what a drive cost is not a repair.
     */
    @Query("UPDATE trips SET maxSpeedMps = :maxSpeedMps WHERE id = :id")
    fun setMaxSpeed(id: Long, maxSpeedMps: Float)

    /** Closed drives, oldest first, for a pass that has to look at each one's points. */
    @Query("SELECT * FROM trips WHERE endedAt IS NOT NULL ORDER BY startedAt ASC")
    fun closedTrips(): List<TripEntity>

    @Query("UPDATE trips SET clusterId = :clusterId WHERE id = :id")
    fun setCluster(id: Long, clusterId: Long)

    @Query("SELECT * FROM trips WHERE endedAt IS NOT NULL AND syncedAt IS NULL ORDER BY startedAt")
    fun unsyncedTrips(): List<TripEntity>

    @Query("UPDATE trips SET syncedAt = :at WHERE id = :id")
    fun markSynced(id: Long, at: Long)

    @Query("DELETE FROM trips WHERE id = :id")
    fun deleteTrip(id: Long)

    /** Points and charge samples only matter while their trip exists. */
    @Query("DELETE FROM points WHERE tripId = :id")
    fun deletePointsFor(id: Long)

    // ---- docs export deltas ----

    /**
     * Every closed drive that has had time to settle, for the export to compare with what the
     * sheet was last sent. Read whole on purpose: a correction can reach a drive of any age, and
     * a few hundred rows a year is nothing to read once a run. [beforeMs] is the settle grace: a
     * trip's energy and cost are finalised a moment after it closes, and sending it mid-settle
     * would only mean sending it twice.
     */
    @Query("SELECT * FROM trips WHERE endedAt IS NOT NULL AND endedAt < :beforeMs ORDER BY id ASC")
    fun docsSettledTrips(beforeMs: Long): List<TripEntity>

    /** Every closed charge session, for the same comparison. Closed means it has a kind. */
    @Query("SELECT * FROM charge_events WHERE kind IS NOT NULL ORDER BY id ASC")
    fun docsClosedCharges(): List<ChargeEventEntity>

    /** What the sheet was last sent for each row of one table. */
    @Query("SELECT * FROM docs_sent WHERE kind = :kind")
    fun docsSent(kind: String): List<DocsSentEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun recordDocsSent(rows: List<DocsSentEntity>)

    /** Forgets what the sheet holds, so the next export sends every row again. */
    @Query("DELETE FROM docs_sent")
    fun forgetDocsSent()

    /**
     * Battery frames the backup has not yet sent, oldest first.
     *
     * Bounded per sync so one upload cannot grow without limit after a long gap; the watermark
     * simply advances and the rest follows on the next run. Parked frames are included — they
     * carry the overnight drain and the near-full readings the pack is measured from, so a backup
     * without them restores a car with no battery history.
     */
    @Query("SELECT * FROM battery WHERE id > :fromId ORDER BY id ASC LIMIT :limit")
    fun docsNewBattery(fromId: Long, limit: Int = 2_000): List<BatteryEntity>

    /** Coverage days newer than the watermark, oldest first (today's mutable row included). */
    @Query("SELECT * FROM daily_telemetry WHERE day > :fromDay ORDER BY day ASC")
    fun telemetryDaysAfter(fromDay: Int): List<DailyTelemetryEntity>

    // ---- places ----

    @Insert
    fun insertPlace(place: PlaceEntity): Long

    @Query("SELECT * FROM places")
    fun allPlaces(): List<PlaceEntity>

    @Query("SELECT * FROM places WHERE id = :id")
    fun placeById(id: Long): PlaceEntity?

    @Query("SELECT * FROM places WHERE autoName IS NULL AND label IS NULL")
    fun placesNeedingNames(): List<PlaceEntity>

    @Query("UPDATE places SET lat = :lat, lon = :lon, visits = :visits WHERE id = :id")
    fun updatePlacePosition(id: Long, lat: Double, lon: Double, visits: Int)

    @Query("UPDATE places SET label = :label WHERE id = :id")
    fun setPlaceLabel(id: Long, label: String?)

    @Query("UPDATE places SET autoName = :autoName, geocodedAt = :at WHERE id = :id")
    fun setPlaceAutoName(id: Long, autoName: String?, at: Long)

    @Query("UPDATE trips SET startPlaceId = :startId, endPlaceId = :endId WHERE id = :id")
    fun setTripPlaces(id: Long, startId: Long?, endId: Long?)

    /** Re-points every trip that began or ended at [from] to [to]. For absorbing a place into a named one. */
    @Query("UPDATE trips SET startPlaceId = :to WHERE startPlaceId = :from")
    fun repointTripStarts(from: Long, to: Long)

    @Query("UPDATE trips SET endPlaceId = :to WHERE endPlaceId = :from")
    fun repointTripEnds(from: Long, to: Long)

    /** Re-points charge sessions filed at a place too, so an absorbed place leaves nothing pointing at it. */
    @Query("UPDATE charge_events SET placeId = :to WHERE placeId = :from")
    fun repointChargePlaces(from: Long, to: Long)

    @Query("DELETE FROM places WHERE id = :id")
    fun deletePlace(id: Long)

    /**
     * Per-place charge totals for the locations section: how many sessions, and the kWh and cost
     * they carried, grouped by the place the session charged at. The join resolves the label the
     * driver gave the spot; fallback coordinates live… on the charge row's own lat/lon.
     */
    @Query(
        """SELECT c.placeId AS placeId, p.label AS label, p.autoName AS autoName,
                  COUNT(*) AS sessions, COALESCE(SUM(c.energyKwh), 0) AS kwh,
                  COALESCE(SUM(c.costInr), 0) AS costInr
           FROM charge_events c
           LEFT JOIN places p ON p.id = c.placeId
           WHERE c.placeId IS NOT NULL
           GROUP BY c.placeId
           ORDER BY kwh DESC"""
    )
    fun chargePlaceStats(): List<ChargePlaceStatsRow>

    /** Most repeated origin-to-destination pairs. Direction matters: the return leg is its own route. */
    @Query(
        """SELECT startPlaceId AS startId, endPlaceId AS endId, COUNT(*) AS drives,
                  AVG(distanceM) AS avgDistanceM, AVG(durationS) AS avgDurationS,
                  AVG(movingS) AS avgMovingS, MAX(maxSpeedMps) AS bestMaxSpeedMps,
                  SUM(distanceM) AS totalDistanceM
           FROM trips
           WHERE endedAt IS NOT NULL AND startPlaceId IS NOT NULL AND endPlaceId IS NOT NULL
           GROUP BY startPlaceId, endPlaceId
           ORDER BY drives DESC, totalDistanceM DESC"""
    )
    fun routeSummaries(): List<RouteSummary>

    @Query(
        """SELECT startPlaceId AS startId, endPlaceId AS endId, COUNT(*) AS drives,
                  AVG(distanceM) AS avgDistanceM, AVG(durationS) AS avgDurationS,
                  AVG(movingS) AS avgMovingS, MAX(maxSpeedMps) AS bestMaxSpeedMps,
                  SUM(distanceM) AS totalDistanceM
           FROM trips
           WHERE endedAt IS NOT NULL AND startPlaceId IS NOT NULL AND endPlaceId IS NOT NULL
             AND startedAt >= :fromMs AND startedAt < :toMs
           GROUP BY startPlaceId, endPlaceId
           ORDER BY drives DESC, totalDistanceM DESC"""
    )
    fun routeSummariesBetween(fromMs: Long, toMs: Long): List<RouteSummary>

    @Query(
        """SELECT COUNT(*) AS drives,
                  COALESCE(SUM(distanceM), 0) AS distanceM,
                  COALESCE(SUM(durationS), 0) AS durationS,
                  COALESCE(SUM(movingS), 0) AS movingS,
                  COALESCE(MAX(maxSpeedMps), 0) AS bestMaxSpeedMps
           FROM trips
           WHERE endedAt IS NOT NULL AND startedAt >= :fromMs AND startedAt < :toMs"""
    )
    fun periodTotals(fromMs: Long, toMs: Long): PeriodTotals

    /** Calendar months in the device's own timezone, newest first. */
    @Query(
        """SELECT strftime('%Y-%m', startedAt / 1000, 'unixepoch', 'localtime') AS month,
                  COUNT(*) AS drives,
                  COALESCE(SUM(distanceM), 0) AS distanceM,
                  COALESCE(SUM(durationS), 0) AS durationS
           FROM trips
           WHERE endedAt IS NOT NULL
           GROUP BY month
           ORDER BY month DESC"""
    )
    fun monthlyTotals(): List<MonthTotal>

    // ---- cost buckets ----

    /** Drive side of a cost bucket: distance, energy, paid money and drive count since [fromMs]. */
    @Query(
        """SELECT COUNT(*) AS drives,
                  COALESCE(SUM(distanceM), 0) AS distanceM,
                  COALESCE(SUM(energyKwh), 0) AS energyKwh,
                  COALESCE(SUM(costInr), 0) AS costInr
           FROM trips
           WHERE endedAt IS NOT NULL AND startedAt >= :fromMs"""
    )
    fun periodCost(fromMs: Long): PeriodCost

    /** Recharge side of a cost bucket: sessions, energy and paid money since [fromMs]. */
    @Query(
        """SELECT COUNT(*) AS sessions,
                  COALESCE(SUM(energyKwh), 0) AS energyKwh,
                  COALESCE(SUM(costInr), 0) AS costInr
           FROM charge_events
           WHERE kind IS NOT NULL AND startTime >= :fromMs"""
    )
    fun periodCharges(fromMs: Long): PeriodCharges

    // ---- range@100 ----

    /** Per calendar day: distance and energy for closed, instrumented drives. RANGE@100 source. */
    @Query(
        """SELECT CAST(strftime('%Y%m%d', startedAt / 1000, 'unixepoch', 'localtime') AS INTEGER) AS day,
                  COUNT(*) AS drives,
                  COALESCE(SUM(distanceM), 0) AS distanceM,
                  COALESCE(SUM(energyKwh), 0) AS energyKwh
           FROM trips
           WHERE endedAt IS NOT NULL AND energyKwh IS NOT NULL AND startedAt >= :fromMs
           GROUP BY day
           ORDER BY day ASC"""
    )
    fun dailyEfficiency(fromMs: Long): List<DailyEffRow>

    /**
     * Closed, instrumented drives with the conditions they were made in.
     *
     * One row per drive rather than a join over its samples: every efficiency question asked of
     * the history is "what did this cost, and in what conditions", and rejoining thousands of
     * battery rows to answer it is the shape of query that stops being free once there are years
     * of them. Bounded, newest first.
     */
    @Query(
        """SELECT startedAt, distanceM, movingS, energyKwh, avgTempC, climateShare FROM trips
           WHERE endedAt IS NOT NULL AND energyKwh IS NOT NULL AND distanceM > 0
           ORDER BY startedAt DESC LIMIT :limit"""
    )
    fun efficiencySamples(limit: Int = EFFICIENCY_SAMPLE_LIMIT): List<EfficiencySampleRow>

    /**
     * The same rows, but only for drives that started before a given moment. Newest first.
     *
     * What a single drive has to be scored against. Asking "how did the estimate do on this
     * drive" with the drive itself in the sample is not a question — a model containing the
     * answer predicts it perfectly however wrong it is about everything else, which is the same
     * circularity the backtest exists to avoid, applied to one row instead of the history.
     */
    @Query(
        """SELECT startedAt, distanceM, movingS, energyKwh, avgTempC, climateShare FROM trips
           WHERE endedAt IS NOT NULL AND energyKwh IS NOT NULL AND distanceM > 0
             AND startedAt < :before
           ORDER BY startedAt DESC LIMIT :limit"""
    )
    fun efficiencySamplesBefore(
        before: Long,
        limit: Int = EFFICIENCY_SAMPLE_LIMIT
    ): List<EfficiencySampleRow>

    /**
     * Recent battery frames taken near a full charge, for measuring what the pack holds.
     *
     * Near full because the capacity sum divides by the state of charge, so its error grows as
     * that figure falls. Parked frames count: a car sitting on a charger is exactly where a
     * near-full reading comes from.
     */
    @Query(
        """SELECT * FROM battery
           WHERE socPercent >= :minSoc AND batteryEnergyKwh IS NOT NULL
           ORDER BY t DESC LIMIT :limit"""
    )
    fun highSocBattery(minSoc: Double, limit: Int = 200): List<BatteryEntity>

    /** The mean outside temperature a drive was made in, from its own frames. */
    @Query("SELECT AVG(exteriorTempC) FROM battery WHERE tripId = :tripId AND exteriorTempC IS NOT NULL")
    fun avgTempFor(tripId: Long): Double?

    @Query("UPDATE trips SET avgTempC = :avgTempC WHERE id = :id")
    fun setAvgTemp(id: Long, avgTempC: Double?)

    @Query("SELECT MIN(exteriorTempC) FROM battery WHERE tripId = :tripId AND exteriorTempC IS NOT NULL")
    fun minTempFor(tripId: Long): Double?

    @Query("SELECT MAX(exteriorTempC) FROM battery WHERE tripId = :tripId AND exteriorTempC IS NOT NULL")
    fun maxTempFor(tripId: Long): Double?

    @Query("UPDATE trips SET minTempC = :minTempC, maxTempC = :maxTempC WHERE id = :id")
    fun setTempRange(id: Long, minTempC: Double?, maxTempC: Double?)

    /**
     * The share of this drive's frames that reported the climate control running, 0 to 1.
     *
     * AVG over a boolean column does exactly this in SQLite, and frames that said nothing either
     * way are excluded rather than counted as "off" — an unrecorded reading is not a reading.
     */
    @Query(
        """SELECT AVG(climateRunning) FROM battery
           WHERE tripId = :tripId AND climateRunning IS NOT NULL"""
    )
    fun climateShareFor(tripId: Long): Double?

    @Query("UPDATE trips SET climateShare = :share WHERE id = :id")
    fun setClimateShare(id: Long, share: Double?)

    @Query("UPDATE trips SET driveMode = :mode WHERE id = :id")
    fun setDriveMode(id: Long, mode: String?)

    /**
     * The car's own journey identifiers seen during a drive, oldest first.
     *
     * The evidence for whether the app's inferred trip boundaries agree with the car's. One value
     * across a drive means both agree it was one journey; two or more means the car ended a
     * journey where the app did not, and a boundary the app invented shows up as two drives
     * sharing an identifier.
     */
    @Query(
        """SELECT DISTINCT carJourneyId FROM battery
           WHERE tripId = :tripId AND carJourneyId IS NOT NULL ORDER BY t ASC"""
    )
    fun journeyIdsFor(tripId: Long): List<Int>

    /**
     * How many of the car's journeys each drive carried, for every drive that carried any.
     *
     * One grouped query rather than [journeyIdsFor] per drive, because the aggregate figure is
     * over the whole history and this history is years long.
     *
     * Drives the car said nothing about produce no row at all — there is nothing to group. The
     * caller has to count those separately against [tripCount], and it matters that it does: a
     * telematics link that is failing more often would otherwise look like rising agreement.
     */
    @Query(
        """SELECT tripId AS tripId, COUNT(DISTINCT carJourneyId) AS journeys FROM battery
           WHERE tripId IS NOT NULL AND carJourneyId IS NOT NULL
           GROUP BY tripId"""
    )
    fun journeyCountsPerTrip(): List<TripJourneyCount>

    /** Stamps what the car's own counters made of the drive, for comparison with our own figure. */
    @Query("UPDATE trips SET carEnergyKwh = :energyKwh, carDistanceKm = :distanceKm WHERE id = :id")
    fun setCarCounters(id: Long, energyKwh: Double?, distanceKm: Double?)

    // ---- recovering drives the telematics link was down for ----

    /**
     * The last frame carrying the car's running counters at or before [atMs], whatever drive it
     * belonged to.
     *
     * Deliberately not restricted to one trip. The whole point is to find a reading from *outside*
     * a drive that has none of its own — the parked poll before it set off, or the tail of the
     * previous drive.
     */
    @Query(
        """SELECT t, powerUsageSinceLastChargeKwh, distanceSinceLastChargeKm FROM battery
           WHERE t <= :atMs AND powerUsageSinceLastChargeKwh IS NOT NULL
           ORDER BY t DESC LIMIT 1"""
    )
    fun counterAtOrBefore(atMs: Long): CounterReading?

    /** The first frame carrying the running counters at or after [atMs]. The other bracket. */
    @Query(
        """SELECT t, powerUsageSinceLastChargeKwh, distanceSinceLastChargeKm FROM battery
           WHERE t >= :atMs AND powerUsageSinceLastChargeKwh IS NOT NULL
           ORDER BY t ASC LIMIT 1"""
    )
    fun counterAtOrAfter(atMs: Long): CounterReading?

    /**
     * Finished drives with no measured energy — the ones worth revisiting.
     *
     * A drive is only listed while it has nothing measured. Once a backfill succeeds it writes
     * [TripEntity.energyKwh] and drops out of this list for good, so the sweep does not keep
     * reworking the same drives every time the box wakes up.
     *
     * Drives with no estimate either come first, then newest first. An estimated drive stays on
     * this list, so ordering by date alone handed every sweep the same newest fifty and the older
     * drives behind them never got a figure of any kind.
     */
    @Query(
        """SELECT * FROM trips
           WHERE endedAt IS NOT NULL AND energyKwh IS NULL AND distanceM > 0
           ORDER BY (estimatedEnergyKwh IS NOT NULL), startedAt DESC LIMIT :limit"""
    )
    fun tripsMissingEnergy(limit: Int = 50): List<TripEntity>

    /** Records energy recovered from counters read either side of a drive. Measurement, so it lands in energyKwh. */
    @Query("UPDATE trips SET energyKwh = :energyKwh, costInr = :costInr, energySource = 'backfill' WHERE id = :id")
    fun setBackfilledEnergy(id: Long, energyKwh: Double?, costInr: Double?)

    /** Records the indicative figure, which is kept well away from the column the model reads. */
    @Query("UPDATE trips SET estimatedEnergyKwh = :energyKwh, estimatedCostInr = :costInr WHERE id = :id")
    fun setEstimatedEnergy(id: Long, energyKwh: Double?, costInr: Double?)

    /** Notes how a measured figure was arrived at: `counter` or `soc`. */
    @Query("UPDATE trips SET energySource = :source WHERE id = :id")
    fun setEnergySource(id: Long, source: String?)

    // ---- route efficiency ----

    /**
     * Every placed, energy-instrumented closed drive, newest first. The BEST/WORST ROUTES table
     * is computed from these in Analytics, where the per-trip quality bars live next to the math.
     */
    @Query(
        """SELECT startPlaceId AS startId, endPlaceId AS endId, distanceM, energyKwh
           FROM trips
           WHERE endedAt IS NOT NULL AND startPlaceId IS NOT NULL AND endPlaceId IS NOT NULL
             AND energyKwh IS NOT NULL
           ORDER BY startedAt DESC"""
    )
    fun routeTripsForEfficiency(): List<RouteTripEff>
}

/**
 * How many recent drives the conditioned efficiency figures look at.
 *
 * Generous, because these split into buckets — day against night, city against highway — and each
 * bucket needs enough drives of its own to say anything. Still bounded, so a decade of history
 * costs the same as a year.
 */
const val EFFICIENCY_SAMPLE_LIMIT = 400

/** How many recent drives the rolling efficiency figure is allowed to consider. */
const val RECENT_EFFICIENCY_TRIPS = 50

/** Drives per page in the trip list. Comfortably more than fills any window the box can give us. */
const val TRIP_PAGE_SIZE = 40

data class RouteSummary(
    val startId: Long,
    val endId: Long,
    val drives: Int,
    val avgDistanceM: Double,
    val avgDurationS: Double,
    val avgMovingS: Double,
    val bestMaxSpeedMps: Float,
    val totalDistanceM: Double
)

data class PeriodTotals(
    val drives: Int,
    val distanceM: Double,
    val durationS: Long,
    val movingS: Long,
    val bestMaxSpeedMps: Float
)

data class TripEnergy(
    val distanceM: Double,
    val energyKwh: Double
)

data class MonthTotal(
    val month: String,
    val drives: Int,
    val distanceM: Double,
    val durationS: Long
)

/** A parked (no open drive) battery frame, source of the overnight vampire-drain window. */
data class ParkedBatteryRow(
    val t: Long,
    val socPercent: Double?
)

/** Drive totals for a cost bucket. */
data class PeriodCost(
    val drives: Int,
    val distanceM: Double,
    val energyKwh: Double,
    val costInr: Double
)

/** Recharge totals for a cost bucket. */
data class PeriodCharges(
    val sessions: Int,
    val energyKwh: Double,
    val costInr: Double
)

/** One calendar day's closeable drive totals, feeding the RANGE@100 regression of efficiency. */
data class DailyEffRow(
    val day: Int,
    val drives: Int,
    val distanceM: Double,
    val energyKwh: Double
)

/** One closeable, placed drive with the raw ingredients of route efficiency. */
/** One drive, and the conditions it was made in. */
/** One frame's charge level against the energy it says the pack holds. */
data class CapacityClue(val socPercent: Double, val batteryEnergyKwh: Double)

/** One drive, and how many journeys of its own the car counted inside it. */
data class TripJourneyCount(val tripId: Long, val journeys: Int)

/** One frame's running counters, used to bracket a drive the link was down for. */
data class CounterReading(
    val t: Long,
    val powerUsageSinceLastChargeKwh: Double?,
    val distanceSinceLastChargeKm: Double?
)

data class EfficiencySampleRow(
    val startedAt: Long,
    val distanceM: Double,
    val movingS: Long,
    val energyKwh: Double,
    val avgTempC: Double?,
    val climateShare: Double? = null
)

/**
 * The row as the efficiency model wants it. One mapping, because the same six fields were being
 * copied by hand in five places, and a sixth would have been the one that forgot climateShare.
 */
fun EfficiencySampleRow.toSample() = `in`.odograph.tracker.core.EfficiencyStats.Sample(
    startedAt, distanceM, movingS, energyKwh, avgTempC, climateShare
)

data class RouteTripEff(
    val startId: Long,
    val endId: Long,
    val distanceM: Double,
    val energyKwh: Double
)

/** One charge location's totals: sessions, kWh delivered to the battery, and its cost. */
data class ChargePlaceStatsRow(
    val placeId: Long,
    val label: String?,
    val autoName: String?,
    val sessions: Int,
    val kwh: Double,
    val costInr: Double
)
