package `in`.odograph.tracker.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "trips")
data class TripEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val startedAt: Long,
    val endedAt: Long? = null,
    val distanceM: Double = 0.0,
    val durationS: Long = 0,
    val movingS: Long = 0,
    val maxSpeedMps: Float = 0f,
    val avgSpeedMps: Double = 0.0,
    val slowestKmMps: Double = 0.0,
    val startLat: Double? = null,
    val startLon: Double? = null,
    val endLat: Double? = null,
    val endLon: Double? = null,
    val clusterId: Long? = null,
    /** Resolved place this trip started from. Null until recovery assigns it. */
    val startPlaceId: Long? = null,
    /** Resolved place this trip ended at. */
    val endPlaceId: Long? = null,
    /** When this trip was accepted by the optional webhook. Null means never sent. */
    val syncedAt: Long? = null,
    // Reserved for v2 (OBD-II). Always null in v1 — a nullable column costs nothing today
    // and saves a migration later.
    val socStart: Double? = null,
    val socEnd: Double? = null,
    val energyKwh: Double? = null,
    /** Rupees the energy on this drive cost, from the weighted rate of its recent recharges. */
    val costInr: Double? = null,
    /** Metres climbed this drive, deadbanded against GNSS altitude noise. Battery consumption depends on it. */
    val elevGainM: Double = 0.0,
    /** Metres descended this drive. Always >= 0, so a there-and-back shows both directions. */
    val elevLossM: Double = 0.0,
    /**
     * Mean outside temperature over the drive, °C, from its own battery samples.
     *
     * Denormalised on purpose: every efficiency question asked of the history is "what did this
     * cost, and in what conditions", and rejoining thousands of samples to answer it is the shape
     * of query that stops being free once there are years of them.
     */
    val avgTempC: Double? = null,
    /**
     * Energy the car's own counter says this drive used, kW·h.
     *
     * Recorded beside our own figure rather than instead of it, because the two disagree and it
     * is not yet established which is right. Ours comes from the state of charge, which the car
     * reports in whole percent — one percent of this pack is 0.53 kW·h, so every drive energy in
     * the history is a multiple of it and a short errand is mostly quantisation. The car's counter
     * has no such floor, which would make it strictly better evidence if its meaning were certain.
     * It is not: the only captured frames available put it at 8.8 kW·h across 138.5 km, roughly
     * twice as efficient as this car can be, and those frames are from the 38 kW·h Windsor rather
     * than this one. Either the scale is wrong or the counter is not consumption at all — regen
     * would fit that number equally well.
     *
     * So both are kept, the comparison is shown, and the car decides the argument rather than me.
     */
    val carEnergyKwh: Double? = null,
    /** Distance the car's own counter says this drive covered, km. The other half of the check. */
    val carDistanceKm: Double? = null,
    /**
     * How much of this drive the climate control was running for, 0 to 1.
     *
     * A share rather than a flag, because the air conditioning is not a thing that is simply on or
     * off across half an hour: it cycles, it gets switched off once the cabin settles, it comes on
     * again at a traffic light. Null when no frame said either way.
     */
    val climateShare: Double? = null,
    /**
     * What this drive is reckoned to have cost in energy, when nothing measured it. Indicative.
     *
     * Deliberately not [energyKwh]. Six queries build the efficiency model by selecting rows where
     * `energyKwh IS NOT NULL`, and an estimate sitting in that column would be learned from — a
     * model trained on its own output agrees with itself ever more closely while getting no
     * better, and the error it reports falls as it does so. That failure cannot be seen from
     * inside the model, so the two are kept in different columns rather than one column and a
     * flag that somebody has to remember to filter on.
     */
    val estimatedEnergyKwh: Double? = null,
    /** What that estimated energy would have cost, at the same rates a measured drive is billed. */
    val estimatedCostInr: Double? = null,
    /**
     * Where [energyKwh] came from: `counter`, `soc`, or `backfill`. Null when nothing measured it.
     *
     * Backfill is in this list because it is measurement — the car's counter read either side of a
     * drive it had no signal during — and it is named because a driver looking at a drive that had
     * no link deserves to know the figure was recovered rather than watched.
     */
    val energySource: String? = null,
    /**
     * The coolest and warmest outside temperature seen during the drive, °C.
     *
     * The mean above says what the drive was like on average; these say how much it varied, and
     * a morning that started at 19° and ended at 34° is not a 26° drive. Null when no frame
     * carried a reading.
     */
    val minTempC: Double? = null,
    val maxTempC: Double? = null,
    /** The drive mode the driver was in (ECO+, ECO, DRIVE, SPORT), entered by hand — the car does
     *  not report it over telematics. Null until set; editable later. */
    val driveMode: String? = null
)

@Entity(tableName = "points", indices = [Index(value = ["tripId", "t"])])
data class PointEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val tripId: Long,
    val t: Long,
    val lat: Double,
    val lon: Double,
    val speedMps: Float,
    val bearingDeg: Float?,
    val altitudeM: Double?,
    val accuracyM: Float,
    val interpolated: Boolean
)

/**
 * A battery/charge snapshot taken by the iSMART poller while a trip is open.
 *
 * The poller is best-effort and out of the GPS capture path, so these rows are allowed to be
 * sparse (roughly one per 30 s when the vehicle network responds within the poll budget) and a
 * sample can legitimately carry a null SOC when the charging frame does not arrive.
 */
@Entity(tableName = "battery", indices = [Index(value = ["tripId", "t"])])
data class BatteryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val tripId: Long,
    val t: Long,
    val socPercent: Double? = null,
    val charging: Boolean? = null,
    val rangeKm: Double? = null,
    val chargingPowerKw: Double? = null,
    val workingVoltage: Double? = null,
    val workingCurrent: Double? = null,
    /** Odometer the car quoted on this frame, km. The fill book's distance context. */
    val odometerKm: Double? = null,
    /** Energy stored in the traction battery per the car, kW·h — the charge-status cross-check. */
    val batteryEnergyKwh: Double? = null,
    /** Minutes until the car considers the session complete, when plug-in charging. */
    val chargeTimeRemainingMin: Int? = null,
    /** km driven since the last charge finished, per the car. Null while actually charging. */
    val distanceSinceLastChargeKm: Double? = null,
    /** kW·h used since the last charge, per the car. Null while actually charging. */
    val powerUsageSinceLastChargeKwh: Double? = null,
    /**
     * Outside air temperature the car reported with this frame, °C.
     *
     * The single strongest thing after speed for explaining why the same drive costs different
     * energy on different days — a cabin cooled from 38 °C spends a good deal of the pack doing
     * it. The car has been sending this on every frame all along; nothing was keeping it.
     */
    val exteriorTempC: Int? = null,
    /**
     * Whether the climate control was running when this frame was taken.
     *
     * The single largest thing the car does with energy that is not moving. In this climate the
     * air conditioning is on for most of the year, and a drive made with it fighting 38 °C costs
     * noticeably more than the same drive at night with it off — a difference that has been
     * landing in the efficiency history all along, unlabelled, as unexplained scatter.
     */
    val climateRunning: Boolean? = null,
    /** Cabin temperature, °C. With the exterior reading it says how hard the climate is working. */
    val interiorTempC: Int? = null,
    /**
     * What the car calls the charge it is taking: the AC/DC distinction, first hand.
     *
     * Worth more than it looks. Sessions are currently labelled fast or slow by a majority vote
     * over power samples, which is a careful inference from evidence the car did not need us to
     * infer from — it says so directly, and it is never confused by a charger that dips or spikes.
     */
    val chargingType: Int? = null,
    /** Plugged in, whether or not current is flowing: a finished charge is not an unplugged car. */
    val pluggedIn: Boolean? = null,
    /**
     * The pack size the car itself reports, kW·h.
     *
     * Everything energy-related is scaled by a capacity that is currently a constant typed into
     * the app. If the car ever sends its own, that is the authoritative figure — and watching it
     * fall over years is the most direct measure of battery health there is. Captured
     * opportunistically because the presence bit is clear in every frame captured so far, which
     * may mean this car does not send it, or may mean nobody has yet looked while it did.
     */
    val carCapacityKwh: Double? = null,
    /**
     * The 12 V battery's voltage.
     *
     * Nothing to do with range and one of the commonest ways an electric car strands somebody: the
     * traction pack can be full while a flat accessory battery leaves the car unable to wake up.
     * It is free to record and cannot be recovered after the fact.
     */
    val auxVoltage: Double? = null,
    /**
     * The car's own identifier for the journey this frame was taken on.
     *
     * The most valuable thing in the frame that nobody was reading. Every trip boundary in this
     * app is inferred from how long the car has been stationary, and every threshold in that
     * inference is a guess about traffic, parking and drop-offs — guesses that have cost real
     * bugs: drives ended at red lights, journeys split by a selector moved to P, an evening
     * shredded into three hundred fragments. The car numbers its journeys. A change here is a
     * boundary stated rather than deduced, and it is recorded now so the day that inference is
     * replaced there is already a history to check it against.
     */
    val carJourneyId: Int? = null,
    /** Distance on the car's current journey, in the units it sends. Scale unconfirmed. */
    val carJourneyDistanceRaw: Int? = null,
    /** The car's engine/ready byte. Raw: the enumeration behind it is not established. */
    val engineStatusRaw: Int? = null,
    /** The car's power-mode byte. Raw for the same reason. */
    val powerModeRaw: Int? = null,
    /** Handbrake, as the car reports it. Another parking signal, recorded rather than trusted. */
    val handbrake: Boolean? = null,
    /**
     * Tyre pressures, PSI, front-left to rear-right.
     *
     * Range and safety at once: a soft tyre costs measurable efficiency long before it is visible
     * to a driver walking past, and this is the only place the car ever says so.
     */
    val tyreFlPsi: Double? = null,
    val tyreFrPsi: Double? = null,
    val tyreRlPsi: Double? = null,
    val tyreRrPsi: Double? = null,
    /**
     * How good the car's own position fix was when this frame was taken.
     *
     * Directly relevant to a basement: the app has just learned to stop believing its own
     * speedometer when the receiver goes quiet, and this is the same question asked of the car's
     * receiver rather than the box's. A reading taken on two satellites is not a reading.
     */
    val carGpsSatellites: Int? = null,
    val carGpsStatus: String? = null,
    /** The speed the car itself reports, km/h — a second opinion that owes nothing to our GNSS. */
    val carSpeedKmh: Double? = null,
    /** Which charger this was, when the car names it. Would let public charging spots name themselves. */
    val chargerId: String? = null,
    val chargerSupplier: String? = null,
    /** Energy the pack held when the last charge ended, kW·h. A cross-check on consumption since. */
    val lastChargeEndKwh: Double? = null,
    /** The car's own standing-consumption counter. Vampire drain, first hand. Scale unconfirmed. */
    val staticDrainRaw: Int? = null,
    /** Seconds the current charge has been running, as the car counts it. */
    val chargeElapsedS: Int? = null,
    /** The car's own day counters. Raw: the scales are not established. */
    val dayDistanceRaw: Int? = null,
    val dayPowerRaw: Int? = null
)

/**
 * A place the car repeatedly starts from or ends at.
 *
 * Clustering finds these; naming them is a separate, human step. A user [label] always wins over
 * the reverse-geocoded [autoName], because "Office" is more useful than "Koramangala 5th Block".
 */
@Entity(tableName = "places")
data class PlaceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val lat: Double,
    val lon: Double,
    val visits: Int = 0,
    val label: String? = null,
    val autoName: String? = null,
    val geocodedAt: Long? = null
) {
    val displayName: String
        get() = label?.takeIf { it.isNotBlank() }
            ?: autoName?.takeIf { it.isNotBlank() }
            ?: "%.4f, %.4f".format(lat, lon)
}

/**
 * One plug-in charging session, aggregated by the poller from consecutive charging frames.
 *
 * Independent of trips on purpose: a parked charge belongs to no drive, and its frames live under
 * whichever open (and later discarded) trip the box had at the time, so the session has to carry
 * its own record or it dies with that trip.
 *
 * A row is "open" (awaiting more frames) while [kind] is null; the first non-charging frame, or a
 * gap longer than the session threshold, closes it by classifying it (SLOW/FAST) and pricing it.
 */
@Entity(tableName = "charge_events", indices = [Index(value = ["startTime"])])
data class ChargeEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val startTime: Long,
    val startSoc: Double? = null,
    /** Timestamp of the last charging frame seen, i.e. the session end while open. */
    val endTime: Long? = null,
    val endSoc: Double? = null,
    /** kW·h added this session, derived from the SOC swing so slept-though nights cost nothing fake. */
    val energyKwh: Double = 0.0,
    val peakPowerKw: Double? = null,
    /** How many charging frames reported a power reading this session; the evidence for a kind. */
    val samplesTotal: Int = 0,
    /** How many of those readings sat at or above the fast threshold; the consistent majority. */
    val samplesAbove: Int = 0,
    /** Driver-entered fast-charger tariff, ₹/kW·h before GST. Null until they price the session. */
    val enteredRateInr: Double? = null,
    /** Driver-entered total bill in ₹, GST already included. Overrides the per-kWh tariff. */
    val enteredBillInr: Double? = null,
    /** GST percent applied on top of [enteredRateInr], frozen at entry time. */
    val gstRatePct: Double? = null,
    /** Ordinal of BatteryMath.ChargeKind. Null while the session is still open. */
    val kind: Int? = null,
    /** Rupees for the session's energy, snapshot at close with the rates then configured. */
    val costInr: Double? = null,
    /**
     * kW·h the wall meter actually delivered (charger company app, Qubo smart-plug, grid meter).
     * Driver-entered from the external app after the fact; null until entered. Cost is billed on
     * this when present because you pay for what the wall delivered, not what the battery
     * absorbed; the gap to [energyKwh] is the charging loss the driver references.
     */
    val deliveredKwh: Double? = null,
    /** The place this session charged at, resolved at session start. Null when unassigned. */
    val placeId: Long? = null,
    /** Latitude the box saw when the session opened; kept raw for a nameless public spot. */
    val lat: Double? = null,
    /** Longitude the box saw when the session opened; kept raw for a nameless public spot. */
    val lon: Double? = null,
    /**
     * True when the session was worked out from the state of charge rather than watched happening.
     *
     * The box is powered by the car, so most charging happens with the recorder switched off and
     * no frames to build a session from. Those fills are reconstructed from the SOC either side
     * of them, which recovers the energy but not the middle: no power readings, so no honest
     * classification of how fast it was, and no real start and end time — only the window it must
     * have happened inside. Flagged rather than silently mixed in, because a driver correcting a
     * bill needs to know which rows the app saw and which it inferred.
     */
    val reconstructed: Boolean = false
)

/**
 * One row per local day the box was alive and the poller reached the MG servers.
 *
 * Records the captured window, so the dashboard can be honest about what it did not see (a night
 * the box slept through is a gap between two rows, and a day with no row is a day no polling
 * happened at all).
 */
@Entity(tableName = "daily_telemetry")
data class DailyTelemetryEntity(
    @PrimaryKey val day: Int,
    val firstPollAt: Long,
    val lastPollAt: Long
)

/**
 * A fast charge the driver never priced, carried until they APPLY (priced → the row is deleted)
 * or IGNORE (ignoredAt is set).
 *
 * The live prompt only exists while the app is open; a charge the car locked and nobody priced
 * would otherwise be lost forever the moment the prompt is dismissed. This row is the durable
 * form of that ask: it resurfaces at the next drive start or app open, until one verdict is made.
 */
@Entity(tableName = "price_reminders")
data class PriceReminderEntity(
    /** The closed charge session this reminder asks the driver to price. */
    @PrimaryKey val eventId: Long,
    val raisedAt: Long,
    /** Set when the driver declines (IGNORE); null means still owed an answer. */
    val ignoredAt: Long? = null
)

/**
 * What the sheet was last sent for one row, so the backup can follow the box's corrections.
 *
 * The export used to send each drive and charge once, behind an id watermark, and nothing the box
 * learned afterwards ever followed: a repair, an estimate filled in, a charge priced and every
 * drive re-billed from it all stayed on the box. Keeping a digest of each row as it went up lets
 * an export send exactly the rows whose sheet copy no longer matches, however old they are.
 */
@Entity(tableName = "docs_sent", primaryKeys = ["kind", "rowId"])
data class DocsSentEntity(
    /** Which table the row is from: [TRIP] or [CHARGE]. */
    val kind: String,
    val rowId: Long,
    /** A digest of the row exactly as it was uploaded. */
    val fingerprint: Long
) {
    companion object {
        const val TRIP = "trip"
        const val CHARGE = "charge"
    }
}
