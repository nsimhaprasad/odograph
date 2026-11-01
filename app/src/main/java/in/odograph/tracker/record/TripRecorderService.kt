package `in`.odograph.tracker.record

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import `in`.odograph.tracker.alert.AlertConfig
import `in`.odograph.tracker.alert.AlertSound
import `in`.odograph.tracker.alert.SpeedAlert
import `in`.odograph.tracker.core.Fix
import `in`.odograph.tracker.data.OdographDao
import `in`.odograph.tracker.core.LiveTrack
import `in`.odograph.tracker.core.BatteryMath
import `in`.odograph.tracker.core.BatteryHealth
import `in`.odograph.tracker.data.OdographDb
import `in`.odograph.tracker.data.BatteryEntity
import `in`.odograph.tracker.data.PointEntity
import `in`.odograph.tracker.data.PriceReminderEntity
import `in`.odograph.tracker.diag.Diagnostics
import `in`.odograph.tracker.geocode.PlaceNamer
import `in`.odograph.tracker.server.DashboardServer
import `in`.odograph.tracker.server.RawFrames
import `in`.odograph.tracker.sync.Outbound
import `in`.odograph.tracker.sync.SheetsSync
import `in`.odograph.tracker.ui.theme.Settings
import `in`.odograph.tracker.core.Arrival
import `in`.odograph.tracker.core.ChargeReconciler
import `in`.odograph.tracker.core.Departure
import `in`.odograph.tracker.core.EfficiencyStats
import `in`.odograph.tracker.core.RangeCalibration
import `in`.odograph.tracker.core.RangeModel
import `in`.odograph.tracker.core.DriveTrace
import `in`.odograph.tracker.core.SpeedRange
import `in`.odograph.tracker.core.SpeedSanity
import `in`.odograph.tracker.core.TripStats
import `in`.odograph.tracker.core.TripRepair
import `in`.odograph.tracker.core.Telematics
import `in`.odograph.tracker.core.BatteryFrame
import `in`.odograph.tracker.core.EnergyRecovery
import `in`.odograph.tracker.core.FixWindow
import `in`.odograph.tracker.data.toSample
import `in`.odograph.tracker.core.TelematicsSchedule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class TripRecorderService : Service() {

    data class LiveState(
        val hasFix: Boolean = false,
        val speedMps: Float = 0f,
        val distanceM: Double = 0.0,
        val elapsedS: Long = 0,
        val maxSpeedMps: Float = 0f,
        val movingS: Long = 0,
        val tripId: Long = -1,
        val overLimit: Boolean = false,
        val speedLimitKmh: Int = 0,
        val batterySocPercent: Double? = null,
        /** Measured pack state of health, percent of nameplate. Slowly-changing, cached. */
        val batterySohPercent: Double? = null,
        val batteryCharging: Boolean? = null,
        /** The charger is plugged in, whether or not current is flowing yet. */
        val batteryPluggedIn: Boolean? = null,
        /** When the car last answered with a battery reading, wall-clock milliseconds. */
        val telematicsCheckedAt: Long? = null,
        /**
         * The MG telematics link. True after a poll round-trip (login + status) succeeded, false
         * after any step failed, null before the first attempt or while the poller is switched
         * off. This is what the corner indicator draws — a green tick, a red cross, or nothing.
         */
        val telematicsConnected: Boolean? = null,
        /** Real-world mileage this trip, km·kWh⁻¹. Null until the trip is long enough to trust. */
        val batteryMileageKmPerKwh: Double? = null,
        /** What a 100% charge would carry you, from real consumption (or the car's estimate). */
        val batteryRangeAtFullKm: Double? = null,
        /** A full pack in town, km, from what the car costs at town speeds. Null until learned. */
        val townRangeAtFullKm: Double? = null,
        /** A full pack on the highway as this car is driven there, km. Null without highway history. */
        val highwayRangeAtFullKm: Double? = null,
        /** The highway speed the range figures are quoted at, km/h; null while they are the town figure. */
        val rangeAtSpeedKmh: Double? = null,
        /**
         * What the car has cost at each speed, for the range dial to read the speedometer against.
         * Null until enough driving has been measured to learn it.
         */
        val speedCurve: SpeedRange.Curve? = null,
        /**
         * How far today's conditions move the range: what this drive has cost set against what its
         * speeds usually cost. 1 parked and for the first ten kilometres of a drive.
         */
        val todayRangeFactor: Double = 1.0,
        /** This drive in stretches of about five kilometres, for the usage view beside the dial. */
        val driveStretches: List<SpeedRange.Stretch> = emptyList(),
        /** This drive's charge, km by km, for the charge view beside the dial. */
        val driveTrace: List<DriveTrace.Point> = emptyList(),
        /** What the charger is putting in, kW, while charging; null otherwise. */
        val chargingPowerKw: Double? = null,
        /**
         * Range remaining at the current SOC, km, from the box's own consumption history. Null
         * until enough instrumented drives exist to trust real-world efficiency over the car.
         */
        val batteryRangeKm: Double? = null,
        /** Range remaining that the car itself quotes, km. The MG telematics cross-check. */
        val mgBatteryRangeKm: Double? = null,
        /**
         * Range remaining at this charge from what the drive in progress is costing, km.
         *
         * Deliberately volatile. A driver looking at this has just changed something — joined a
         * motorway, put the air conditioning on, started up a hill — and wants the consequence,
         * not an average that hides it.
         */
        val liveRangeKm: Double? = null,
        /** Energy this drive has consumed so far, kW·h. Null until a usable SOC swing is known. */
        val tripEnergyKwh: Double? = null,
        /**
         * What this drive's energy costs, billed the same way the closing trip will be: the
         * blended rate of the fills that began before it. Null when nothing has priced it yet.
         */
        val tripCostInr: Double? = null,
        /**
         * What this drive is reckoned to have used so far, when nothing has measured it. kW·h.
         *
         * Stands in for [tripEnergyKwh] only while that is null — a drive with no telematics link,
         * which on a box powered by the car is an ordinary drive. Distance times what the car has
         * been using, so it improves as the history does. Never stored: the closing trip is
         * estimated separately by the sweep, from the same rule, into a column the efficiency
         * model does not read.
         */
        val estimatedTripEnergyKwh: Double? = null,
        /** The reckoned figure priced at the same blended fill rate a measured drive would be. */
        val estimatedTripCostInr: Double? = null,
        /** Metres climbed this drive, deadbanded — the context battery consumption depends on. */
        val elevGainM: Double = 0.0,
        /** Metres descended this drive, never netted against the climb because descent regenerates. */
        val elevLossM: Double = 0.0,
        /**
         * Lifetime odometer, km: the seeded baseline plus every closed trip plus this drive so
         * far. Null until the baseline is set and the DB has been read once at boot.
         */
        val odoKm: Double? = null,
        /**
         * The car's own quoted odometer (telematics) minus ours, km. Zero means on track;
         * a persistent positive/negative value means GPS drift — the setup page's calibrate
         * button snaps ours back to the car's. Null until a telematics frame with an odo arrives.
         */
        val odoDriftKm: Double? = null,
        /**
         * A fast charge the driver should price, surfaced to the UI as a prompt. Set from the
         * poller when a fast session opens (pre-price) or closes (correct with the real bill);
         * the dialog that shows it clears it. A slow session never prompts — the home rate stands.
         */
        val pendingChargePrompt: ChargePrompt? = null,
        /**
         * Set when MG has asked for a verification code before it will sign the box in. The driving
         * screen shows a prompt; [submitOtp] carries the driver's answer back to the poller. Null
         * whenever no code is being asked for, which is almost always.
         */
        val pendingOtp: OtpPrompt? = null,
        /**
         * Where the car is, from the last fix. Carried on the live state so a screen can answer
         * "how far is that from here" without reaching into the recorder or re-reading the points
         * table. Null before the first fix.
         */
        val lat: Double? = null,
        val lon: Double? = null,
        /** Outside air temperature the car last reported, whole degrees C. */
        val exteriorTempC: Int? = null
    )

    /** MG wants a one-time verification code before it will sign in. */
    data class OtpPrompt(val message: String)

    /** What the charger the driver just used expects to be paid. */
    data class ChargePrompt(
        val sessionId: Long,
        val energyKwh: Double,
        val isOpen: Boolean,
        val currentCostInr: Double? = null
    )

    companion object {
        const val CHANNEL_ID = "odograph_recording"
        const val NOTIFICATION_ID = 1

        /** The "MG is offline" heads-up, separate from the ongoing recording notice. */
        private const val MG_ALERT_NOTIFICATION_ID = 2

        /** The "odometer drifted" heads-up; the setup page can recalibrate in one tap. */
        private const val ODO_ALERT_NOTIFICATION_ID = 3

        /** The "record the odometer, it's been a while" reminder. */
        private const val ODO_RECORD_NOTIFICATION_ID = 4

        /** A drift this big (km, car vs ours) is worth interrupting for — GPS error is normal below it. */
        const val ODO_DRIFT_FLAG_KM = 5.0

        /**
         * How long a single outage may keep nagging before another heads-up fires: one reminder
         * per sustained failure, never a bark on every failed poll.
         */
        private const val MG_LOST_NOTIFY_GAP_MS = 10 * 60_000L

        /**
         * How long the hotspot may be absent before the box says so, milliseconds.
         *
         * Two minutes. The box powers on with the car and the phone's hotspot takes a little while
         * to associate and validate; warning "MG link is down" in that ordinary gap cried wolf on
         * every single drive. A real outage lasts past this; the start-of-drive gap does not.
         */
        private const val MG_LOST_GRACE_MS = 2 * 60_000L
        private const val ACCURACY_LIMIT_M = 25f
        private const val SPEED_ACCURACY_LIMIT_M = 15f
        /**
         * Cadence while the driving screen is up, which is the whole drive. It was the 30 s floor:
         * about 700 requests an hour, most answered with the same whole-percent charge level, which
         * moves once per ~3.7 km on this pack. Two minutes still lands a reading every ~2 km at
         * city speed, inside the 3 km stretches the trip detail bins consumption into.
         */
        private const val TELEMATICS_POLL_MS = 2 * 60_000L

        /** Each driving interval is drawn from [TELEMATICS_POLL_MS] ± this, so calls keep no fixed beat. */
        private const val TELEMATICS_POLL_JITTER_MS = 30_000L

        /** Freshness floor when the MG screen is not visible: even idle, at most one call per 5 min. */
        private const val TELEMATICS_HEARTBEAT_MS = 5 * 60_000L

        /** The heartbeat's spread, as [TELEMATICS_POLL_JITTER_MS] is the driving cadence's. */
        private const val TELEMATICS_HEARTBEAT_JITTER_MS = 60_000L

        /**
         * The longest a run of failures stretches the wait between calls. Fifteen minutes still
         * notices a recovered link within a short drive, without a dead account being asked
         * hundreds of times a day.
         */
        private const val TELEMATICS_BACKOFF_CAP_MS = 15 * 60_000L

        /**
         * Hard floor between any two MG server calls. Every trigger — explicit refresh, screen
         * visible, heartbeat — funnels through here, so bursts of taps coalesce into at most one
         * request per floor. This is what keeps us from looking like a DoS source.
         */
        private const val TELEMATICS_MIN_INTERVAL_MS = 30_000L

        /** How often the guard re-evaluates. A local tick, no network involved. */
        private const val TELEMATICS_WAKE_MS = 1_000L

        /**
         * Frames older than this since the box last saw the car move are "parked": the parker is
         * still wearing the battery down overnight, so those frames meter the vampire drain a
         * parked window is made of. Shorter than a traffic-light wait survives this test.
         */
        private const val PARKED_MOVE_GAP_MS = 10 * 60_000L

        /**
         * A fix this fast counts as the car genuinely driving. A parked car plugged into a charger
         * never legitimately produces sustained speed, so once [DRIVE_START_CONFIRM_FIXES]
         * consecutive fixes exceed it, any open charge session is assumed over — see [endChargeForDriveStart].
         */
        private const val DRIVE_START_SPEED_MPS = 1.0f

        /** Consecutive driving fixes that confirm a real pull-away before a charge ends. */
        private const val DRIVE_START_CONFIRM_FIXES = 3

        /**
         * The revision of the stored-history repair this build carries.
         *
         * Bumped when a new correction is added, which reruns the pass over drives an earlier
         * revision already visited.
         */
        private const val REPAIR_REVISION = 12

        /**
         * The revision the track repairs reached: top speeds, stitched fragments, impossible
         * energies, stale starts, double-booked fills, thinned tracks. Everything past it is the
         * history audit's, gated on its own so those never run twice.
         */
        private const val TRACK_REPAIR_REVISION = 8

        /** The revision the 18 Oct 2026 history audit's corrections reached. */
        private const val HISTORY_REPAIR_REVISION = 9

        /** The revision that took the drives that went nowhere out of the history. */
        private const val FRAGMENT_REPAIR_REVISION = 10

        /** A single drive can never really run this long; past it the start is a clock-skew artefact. */
        private const val MAX_OPEN_TRIP_MS = 48 * 3_600_000L

        /** No trip is open. Battery frames recorded under it are parked readings, not a drive. */
        const val NO_TRIP = -1L

        /**
         * How much of the approach to a departure is kept while waiting to be sure of it.
         *
         * About a minute at one fix a second: long enough that a trip opened on the third moving
         * fix still starts from where the car was standing, short enough that a car parked for the
         * night does not hoard fixes or date its next departure to the previous evening.
         */
        private const val MAX_PENDING_FIXES = 60

        /** How far back the speed curve learns from, milliseconds. */
        private const val SPEED_CURVE_HISTORY_MS = 183L * 24 * 3_600_000L


        private val _state = MutableStateFlow(LiveState())
        val state: StateFlow<LiveState> = _state

        /** True while the trip's battery tile is visible, so polling may run at [TELEMATICS_POLL_MS]. */
        private val telematicsVisible = MutableStateFlow(false)

        /** A one-shot "go now" flag. Coalesced by the min-interval floor, so it can never burst. */
        private val telematicsRefresh = MutableStateFlow(false)

        /** A verification code the driver typed, waiting for the poller to complete the sign-in with. */
        private val telematicsOtpSubmit = MutableStateFlow<String?>(null)

        /** The driver screen is where the MG battery tile lives; being there justifies live data. */
        fun setTelematicsScreenVisible(visible: Boolean) {
            telematicsVisible.value = visible
        }

        /** User-triggered freshness (e.g. tapping the battery tile). Honours the min-interval floor. */
        fun requestTelematicsRefresh() {
            telematicsRefresh.value = true
        }

        /** The code the driver read off their phone. The poller completes the challenged sign-in with it. */
        fun submitOtp(code: String) {
            telematicsOtpSubmit.value = code.trim()
            telematicsRefresh.value = true
        }

        /** Dismiss the verification prompt without answering it. */
        fun clearOtpPrompt() {
            _state.update { it.copy(pendingOtp = null) }
        }

        /** The running service, for requests that must land on its own serialised recorder. */
        @Volatile private var running: TripRecorderService? = null

        /**
         * Ends the open drive now, as if the car had arrived.
         *
         * For the driver who knows the drive is over — the car is parked and the arrival timer
         * has twelve minutes still to run — or who wants a stop to be the end of one drive and the
         * start of another. Lands on the recorder's own thread, so it cannot race the fix pump.
         */
        fun requestTripEnd() {
            running?.let { svc -> svc.recorder.launch { svc.endTripNow() } }
        }

        /**
         * Bumped whenever the recorder changes stored history behind the UI's back — a merge, a
         * trip ended by hand. A list screen observes it and reloads, so what it shows never lags
         * what is on disk.
         */
        val dataChanged = MutableStateFlow(0)

        /**
         * Joins two drives into one, on the recorder's own thread so it cannot race the fix pump.
         *
         * Either drive may be the one being recorded right now: it is ended first, exactly as
         * arrival would end it, and then merged — so "join this stop back onto the last drive"
         * works while the car is still sitting in it. When the merge lands, [dataChanged] bumps.
         */
        fun requestMergeTrips(a: Long, b: Long) {
            running?.let { svc -> svc.recorder.launch { svc.mergeTripsNow(a, b) } }
        }

        /**
         * After a Setup-page calibration the stored factor/baseline changed, but the live state was
         * computed at boot. Recompute the odometer against the current settings so the driver
         * screen shows the corrected reading immediately instead of after the next reboot.
         */
        fun refreshCalibratedOdo(dao: `in`.odograph.tracker.data.OdographDao?, settings: Settings) {
            if (dao == null) return
            val base = `in`.odograph.tracker.core.Odometer.liveOdoKm(
                settings, dao.trackedDistanceM() / 1000.0
            )
            _state.update { it.copy(odoKm = base + it.distanceM / 1000.0 *
                `in`.odograph.tracker.core.Odometer.factor(settings)) }
        }

        @Volatile
        private var restoring = false

        fun isRestoring(): Boolean = restoring

        /** Pauses capture so a restore can swap the database. Refuses if a moving trip is open. */
        fun pauseForRestore(): Boolean {
            val state = _state.value
            if (state.tripId >= 0 && state.distanceM > 50.0) return false
            restoring = true
            return true
        }

        fun resumeAfterRestore() { restoring = false }

        /** The dialog that shows a charge prompt clears it once handled. */
        fun clearChargePrompt() {
            _state.update { it.copy(pendingChargePrompt = null) }
        }

        /**
         * Surfaces the newest unpriced fast charge, if the driver never priced or ignored it. The
         * live prompt is transient — this re-arms it from the durable reminder row the poller
         * left, so an ask dismissed at the car after a locked-door session comes back at the next
         * drive start or app open instead of silently dying.
         */
        fun raisePendingPriceReminder(dao: `in`.odograph.tracker.data.OdographDao?) {
            if (dao == null) return
            val state = _state.value
            if (state.pendingChargePrompt != null) return
            runCatching {
                val pending = dao.newestPendingReminder() ?: return
                val event = dao.chargeEvent(pending.eventId) ?: return
                _state.update {
                    if (it.pendingChargePrompt == null) {
                        it.copy(
                            pendingChargePrompt = ChargePrompt(
                                sessionId = event.id,
                                energyKwh = event.energyKwh,
                                isOpen = false,
                                currentCostInr = event.costInr
                            )
                        )
                    } else it
                }
            }
        }

        /** Accepted a persistent reminder: the session is priced, so the ask is answered. */
        fun acceptChargePrompt(sessionId: Long, dao: `in`.odograph.tracker.data.OdographDao?) {
            _state.update { it.copy(pendingChargePrompt = null) }
            if (dao == null) return
            io.launch {
                runCatching {
                    dao.deleteReminder(PriceReminderEntity(eventId = sessionId, raisedAt = 0L))
                }
            }
        }

        /** Declined a persistent reminder for now: it will not nag again. */
        fun ignoreChargePrompt(sessionId: Long, dao: `in`.odograph.tracker.data.OdographDao?) {
            _state.update { it.copy(pendingChargePrompt = null) }
            if (dao == null) return
            io.launch {
                runCatching { dao.ignoreReminder(sessionId, System.currentTimeMillis()) }
            }
        }

        private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    private lateinit var source: LocationSource
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Fixes are recorded one at a time, on one thread.
     *
     * [record] and everything it calls read and write a dozen unsynchronised fields — the open
     * trip id, the live track, the held departure window, the stillness clock — and were written
     * as if only one thread ever touched them. Launching each fix onto [Dispatchers.IO] made that
     * untrue: it is a pool, so two fixes arriving together ran the whole recording path
     * concurrently. Two of them got through the "no trip is open yet" check at once and opened two
     * trips for a single departure, milliseconds apart, with the points of one drive then split
     * between them. Serialising the pump restores the invariant the code already assumed, and is
     * free — fixes arrive about once a second and a fix takes microseconds to record.
     */
    private val recorder = CoroutineScope(
        SupervisorJob() + Dispatchers.IO.limitedParallelism(1)
    )
    /**
     * The drive being recorded, or [NO_TRIP].
     *
     * Volatile because two threads meet on it. It is only ever written by the fix pump, which is
     * serialised, but the telematics poller reads it on its own thread to decide which drive a
     * battery frame belongs to — and a stale read there files the frame under the previous trip
     * or under none at all. Frames are what a drive's energy is computed from, so a misfiled one
     * at a trip boundary quietly moves energy between two drives.
     */
    @Volatile
    private var tripId: Long = -1
    /** Last fix recorded. Volatile: written by the fix pump, read by the telematics poller. */
    @Volatile
    private var lastFix: Fix? = null
    private var startedAt: Long? = null
    /**
     * Wall-clock the car last moved over a fix. When stale, the car is parked and may be draining.
     *
     * Volatile for the same reason as [tripId]: the poller reads it to decide whether a battery
     * frame belongs to a parked car, and a stale read files an overnight drain reading against a
     * drive or the reverse.
     */
    @Volatile
    private var lastMovedAt = Long.MIN_VALUE

    /**
     * When the last fix arrived, on the monotonic clock.
     *
     * Deliberately not the fix's own timestamp. That is GNSS time and answers "when was the car
     * there", which is a different question from "how long since anything was heard from the
     * receiver" — and on a box with no SIM the two clocks can disagree by hours.
     */
    @Volatile
    private var lastFixAtElapsed = 0L

    /**
     * How much of the current stillness was spent with no fixes at all, milliseconds.
     *
     * Reset the moment the car is seen to move again, because it only ever describes the stretch
     * of stillness in progress. See [Arrival.stillForMs] for why a blind stretch cannot be counted
     * as a stationary one.
     */
    private var blindMs = 0L
    /** Consecutive driving fixes, so a single GPS blip can't end a real charge. */
    private var drivingFixStreak = 0
    /** True once the current drive has already ended whatever charge was open. */
    private var driveEndedCharge = false
    private var track = LiveTrack()
    /**
     * The last speed that passed the plausibility test, so a rejected spike never becomes the
     * reference the next reading is judged against.
     */
    private var lastAcceptedSpeedMps: Float? = null
    /**
     * Fixes seen before the car was judged to be moving.
     *
     * Held in memory rather than written, because until this window proves a departure there is no
     * trip for them to belong to. Bounded: a car parked overnight must not accumulate a night's
     * worth of fixes, and an origin a whole night old is worse than one a minute old.
     */
    private val pendingFixes = ArrayDeque<Fix>()
    /**
     * How wrong the range estimate has been lately, refreshed when a drive closes.
     *
     * Recomputed there rather than per fix because it replays the history to score itself, and the
     * answer cannot change until another drive has finished and been measured.
     */
    private var rangeAccuracy: RangeCalibration.Accuracy? = null

    /**
     * What a hundred kilometres has been costing, cached for the fix pump.
     *
     * The pump runs once a second and this figure needs the whole backtest to compute, so it is
     * refreshed where [rangeAccuracy] is — at boot, when a trip closes, when one opens — and read
     * from here in between. Volatile because the pump and the refresh run on different threads.
     */
    @Volatile private var learnedKwhPer100Km: Double? = null

    /**
     * What the car has cost at each speed, from the stretches of the last [SPEED_CURVE_HISTORY_MS].
     * Same cadence as [rangeAccuracy]: it cannot change until another drive has been measured.
     */
    @Volatile private var speedCurve: SpeedRange.Curve? = null

    /** The blended fill rate this drive would be billed at, ₹ per kW·h. Same cadence as above. */
    @Volatile private var blendedRateInr: Double? = null

    /** The pack's state of health, measured from near-full frames. Refreshed off the poll's hot path. */
    @Volatile private var cachedSohPercent: Double? = null

    /** What the last run left behind, held until there is a trip to attach it to. */
    private var recovery = TripRecovery.Recovery()

    /**
     * A trip the previous run left open, still undecided.
     *
     * True from startup until the first fix arrives and settles whether the recorder was
     * interrupted mid-drive or is booting after one ended.
     */
    private var pendingInterruption = false
    /** Lifetime odometer at boot: seeded baseline + every closed trip's distance. */
    private var odoBaseKm: Double = 0.0
    private lateinit var settings: Settings
    private lateinit var alertSound: AlertSound
    private var speedAlert = SpeedAlert(AlertConfig(limitKmh = 0f))
    private var configuredLimit = -1
    /** When the "MG link is down" reminder last went out. Null means it never has. */
    private var lastMgLostNotifyAt: Long? = null
    /**
     * When the hotspot first went missing this stretch, on the monotonic clock. Null while it is
     * present. Monotonic so a mid-boot clock correction cannot make a just-started outage look two
     * days old and fire the warning early.
     */
    private var noNetworkSinceElapsed: Long? = null

    override fun onCreate() {
        super.onCreate()
        running = this
        Diagnostics.crumb("service onCreate start")
        startInForeground()
        Diagnostics.crumb("startForeground ok")
        source = GnssLocationSource(this)
        settings = Settings(this)
        alertSound = AlertSound(this)
        Diagnostics.crumb("service deps built")
        runCatching { alertSound.prepare(settings.alertMode) }

        io.launch {
            val dao = OdographDb.get(this@TripRecorderService).dao()
            // startedAt is patched by the first real fix; GNSS time is the authority.
            Diagnostics.crumb("db opened")
            track = LiveTrack()
            // Closes whatever the last run left open, but opens nothing: a trip begins when the
            // car does. Booting into an open 0 km row is what put a dummy drive at the top of the
            // history every time the box powered up in a car that then sat still.
            // Whatever the last run left open is decided by the first fix, not here — see
            // TripRecovery.resumeOrClose. Closing it now would end a drive that may still be in
            // progress, which is what turned a process restart mid-drive into a trip that reset
            // itself, and what split one outing into two.
            pendingInterruption = dao.openTrip() != null
            tripId = NO_TRIP
            Diagnostics.crumb(
                if (pendingInterruption) "a trip was left open; the first fix decides it"
                else "recovery done, awaiting movement"
            )
            // The essentials for a cold boot, run before anything optional: the box powers on at
            // the start of a drive, so recording must begin from the first fix and the car must be
            // asked for its battery the instant the hotspot answers. The location listener and the
            // telematics poller start here; everything slow is deferred below.
            odoBaseKm = `in`.odograph.tracker.core.Odometer.liveOdoKm(settings, dao.trackedDistanceM() / 1000.0)
            _state.value = LiveState(tripId = tripId, odoKm = odoBaseKm)
            source.start { fix -> recorder.launch { record(fix) } }
            io.launch { fixWatchdog() }
            // Whole-dataset export to the Google Docs link, on its own clock so it can never
            // hold up telematics or recording.
            io.launch { sheetsSyncLoop() }

            // Everything below is best-effort and deliberately off the critical path. A history
            // backtest that grows with the archive, a one-off repair sweep, the local dashboard
            // server, and a rate-limited geocoder all used to run inline ahead of the location
            // listener and the poller — so a slow Nominatim call or a large history pushed the
            // first fix and the first MG login minutes past boot. None of it gates recording now.
            io.launch {
                // One-off, and only once: every drive recorded before the plausibility rules existed
                // kept whatever the worst single fix claimed. The points are still on disk, so the
                // honest figure can be worked out again. Guarded by a revision so a later correction
                // can run over the same drives without a second flag, and so this does not walk the
                // whole history on every boot.
                if (settings.repairRevision < TRACK_REPAIR_REVISION) {
                    val outcome = runCatching { TripRepair.repairMaxSpeeds(dao) }.getOrNull()
                    // Putting back together the drives a restarting recorder tore apart rides the
                    // same revision: both are one-off corrections of history, and neither should walk
                    // the table again on every boot for the rest of the box's life.
                    val stitched = runCatching { TripRepair.stitchShreddedDrives(dao) }.getOrNull()
                    // Energies the car cannot have produced, written before the ceiling existed.
                    // Cleared rather than corrected: the sweep reckons them from the distance next.
                    val cleared = runCatching { TripRepair.repairImplausibleEnergies(dao) }.getOrNull()
                    // Drives begun from the location source's stale cached fix — a start months
                    // before the drive, and a trip timer that read 7508:59.
                    val reanchored = runCatching { TripRepair.repairStaleStarts(dao) }.getOrNull()
                    // A fill booked twice: once watched by the ledger, once reconstructed from the
                    // charge level by a reconciler that ran on the frame that had just closed it.
                    val deduped = runCatching { TripRepair.repairDuplicateReconstructions(dao) }.getOrNull()
                    // Every old track down to one point per five seconds. The totals were measured
                    // from the full tracks when the drives closed; only the rows go.
                    val thinned = runCatching { TripRepair.thinAllTracks(dao) }.getOrNull()
                    if (outcome != null && stitched != null && cleared != null && reanchored != null && deduped != null && thinned != null) {
                        settings.repairRevision = TRACK_REPAIR_REVISION
                        Diagnostics.crumb(
                            "repair: thinned ${thinned.drives} tracks by ${thinned.pointsRemoved} points; " +
                            "repair: removed ${deduped.removed} duplicate reconstructed fills; " +
                            "repair: re-anchored ${reanchored.reanchored} drives begun from a stale fix " +
                                "(worst %.0f days); ".format(reanchored.worstDays) +
                                "cleared ${cleared.cleared} impossible energies of ${cleared.examined}; " +
                                "examined ${outcome.examined} drives, corrected ${outcome.corrected}" +
                                (if (outcome.corrected > 0)
                                    ", worst was %.0f km/h".format(outcome.worstBeforeMps * 3.6f)
                                else "") +
                                "; stitched ${stitched.fragmentsAbsorbed} fragments back into " +
                                "${stitched.drivesRecovered} drives, recovering " +
                                "%.1f km".format(stitched.metresRecovered / 1000.0)
                        )
                    }
                }
                // A separate gate from the track repairs above, so a box that has run those does
                // not run them again: they rebuild figures from the stored track, which they then
                // thin, and over the thinned track a re-run lowered ten drives' top speeds.
                if (settings.repairRevision in TRACK_REPAIR_REVISION until HISTORY_REPAIR_REVISION) {
                    // What the 18 Oct 2026 audit of the box's own database found: "0 km" drives
                    // the boot clock invented, fills the box woke into booked from where it woke,
                    // and drives recorded on through the night. Then every drive is priced again,
                    // last, from the fills as they now stand.
                    val phantoms = runCatching { TripRepair.removeBootClockPhantoms(dao) }.getOrNull()
                    val fills = runCatching {
                        TripRepair.restoreFillStarts(
                            dao, settings.batteryCapacityKwh, settings.homeRateInr, settings.outsideRateInr
                        )
                    }.getOrNull()
                    val dwells = runCatching {
                        TripRepair.trimOvernightDwells(dao, settings.batteryCapacityKwh)
                    }.getOrNull()
                    val remeasured = runCatching {
                        TripRepair.remeasureChargerEndedDrives(dao, settings.batteryCapacityKwh)
                    }.getOrNull()
                    val rebilled = runCatching { TripRecovery.rebillDrives(dao) }.getOrNull()
                    if (phantoms != null && fills != null && dwells != null && remeasured != null && rebilled != null) {
                        settings.repairRevision = HISTORY_REPAIR_REVISION
                        Diagnostics.crumb(
                            "repair: removed $phantoms boot-clock phantoms; re-anchored $fills fills; " +
                                "trimmed $dwells overnight dwells; re-measured $remeasured charger-ended drives; " +
                                "re-priced $rebilled drives"
                        )
                    }
                }
                // The drives that went nowhere: the box switching on in a parked car, and the
                // parking manoeuvre split off the end of a drive. The export no longer sends them;
                // this takes the ones already recorded out of the history too.
                if (settings.repairRevision in HISTORY_REPAIR_REVISION until FRAGMENT_REPAIR_REVISION) {
                    val fragments = runCatching { TripRepair.removeFragments(dao) }.getOrNull()
                    if (fragments != null) {
                        settings.repairRevision = FRAGMENT_REPAIR_REVISION
                        Diagnostics.crumb("repair: removed $fragments drives that went nowhere")
                    }
                }
                // Charges booked as two because the car stopped charging for a moment and started
                // again where it stood — the 1 Nov 2026 fast charge, billed ₹617 for ₹437. Then the
                // drives are priced again, since the fills they are priced from have changed.
                // Revision 11 ran this and joined nothing: the second half's first frame is stamped
                // a moment after its session opened, and the reading was looked for before it. 12
                // runs the corrected join again; joining is idempotent.
                if (settings.repairRevision in FRAGMENT_REPAIR_REVISION until REPAIR_REVISION) {
                    val joined = runCatching {
                        TripRepair.joinInterruptedCharges(
                            dao, settings.batteryCapacityKwh, settings.homeRateInr, settings.outsideRateInr
                        )
                    }.getOrNull()
                    val rebilled = if (joined == 0) 0 else runCatching { TripRecovery.rebillDrives(dao) }.getOrNull()
                    if (joined != null && rebilled != null) {
                        settings.repairRevision = REPAIR_REVISION
                        Diagnostics.crumb("repair: joined $joined interrupted charges; re-priced $rebilled drives")
                    }
                }

                // Range accuracy, learned efficiency, blended rate and SOH for the readout. After
                // the repair, so it scores against the corrected history.
                refreshRangeAccuracy(dao)
                // A charge owed an answer is the first thing a boot should ask again.
                raisePendingPriceReminder(dao)

                Diagnostics.crumb("starting dashboard server")
                runCatching { DashboardServer.start(this@TripRecorderService) }
                    .onFailure { Diagnostics.crumb("dashboard server FAILED: $it") }
                Diagnostics.crumb("dashboard server step done")
                // Give any new places a readable default name. Best-effort, rate-limited, and a
                // user's own label always wins over whatever comes back.
                runCatching { PlaceNamer.nameMissing(dao) }
                    .onFailure { Diagnostics.crumb("place naming failed: $it") }
            }

            telematicsLoop()
        }
    }

    /**
     * Best-effort MG iSMART battery poller. Entirely out of the capture path: a network outage,
     * expired credentials, or the vehicle being out of range must never affect recording. It
     * calls the real MG servers over the hotspot, so it also fails quietly on purpose.
     *
     * These servers belong to someone else, so we must not hammer them, or our login looks like
     * an attack and the account gets blocked. A status call only goes out when at least one of
     * these holds:
     *   1. the MG battery screen is visible (up to once every [TELEMATICS_POLL_MS]),
     *   2. an explicit refresh was requested (coalesced by the floor below),
     *   3. [TELEMATICS_HEARTBEAT_MS] elapsed without any call (freshness floor in the background).
     * Whatever the trigger, no two calls happen closer than [TELEMATICS_MIN_INTERVAL_MS].
     *
     * Credentials are re-read every round so the box can be reconfigured over the dashboard
     * without a restart; a blank phone disables the poller entirely.
     */
    private suspend fun telematicsLoop() {
        val dao = OdographDb.get(this).dao()
        var client: VehicleLink? = null
        var creds: List<String>? = null
        // Null is "never", and it stays null rather than becoming a sentinel. The sentinel this
        // replaces was subtracted from the clock, overflowed, and left the box unable to make its
        // own first call for months — it connected only when somebody opened the MG screen.
        var lastCallElapsed: Long? = null
        var lastAttemptElapsed: Long? = null
        // Rounds in a row that failed; each one doubles the wait before the next.
        var consecutiveFailures = 0
        // Credentials MG refused during this run. Held in memory only, so the next drive (a fresh
        // process) earns them one more try, and new credentials earn one at once.
        var refusedCreds: List<String>? = null
        // Drawn afresh after every call, so the calls do not land on a fixed beat.
        var drivingIntervalMs = TELEMATICS_POLL_MS
        var heartbeatMs = TELEMATICS_HEARTBEAT_MS

        // What a failed round means for the next one, wherever in the round it failed.
        fun noteFailure(e: Throwable, afterTypedCode: Boolean = false) {
            consecutiveFailures++
            when (Telematics.failureAction(e, afterTypedCode)) {
                Telematics.FailureAction.STOP_UNTIL_NEW_CREDENTIALS -> {
                    refusedCreds = creds
                    Diagnostics.crumb("telematics: MG refused these credentials; waiting for new ones")
                }
                Telematics.FailureAction.ASK_FOR_CODE -> raiseOtpPrompt(e)
                else -> Unit
            }
        }

        while (true) {
            delay(TELEMATICS_WAKE_MS)

            // Monotonic, and named so it cannot be confused with the wall-clock `now` further in.
            // The two measure different things: this one survives a clock correction, that one is
            // what battery frames and fixes are stamped with.
            val nowElapsed = SystemClock.elapsedRealtime()
            val shouldAttempt = TelematicsSchedule.shouldAttempt(
                sinceLastCallMs = lastCallElapsed?.let { nowElapsed - it },
                sinceLastAttemptMs = lastAttemptElapsed?.let { nowElapsed - it },
                screenVisible = telematicsVisible.value,
                refreshRequested = telematicsRefresh.value,
                heartbeatMs = heartbeatMs,
                minIntervalMs = TELEMATICS_MIN_INTERVAL_MS,
                visibleIntervalMs = drivingIntervalMs,
                // A code the driver has just typed goes straight out; waiting would let it expire.
                backoffMs = if (telematicsOtpSubmit.value != null) 0L else TelematicsSchedule.backoffMs(
                    consecutiveFailures, TELEMATICS_MIN_INTERVAL_MS, TELEMATICS_BACKOFF_CAP_MS
                )
            )
            if (!shouldAttempt) continue

            val settings = Settings(this)
            val phone = settings.telematicsPhone
            val password = settings.telematicsPassword
            // The on/off switch is authoritative: off means no MG calls at all and no stale
            // battery data on the driving screen, even if credentials exist.
            if (!settings.telematicsEnabled || phone.isBlank() || password.isBlank()) {
                client = null
                creds = null
                _state.value = _state.value.copy(batterySocPercent = null, batteryCharging = null, batteryPluggedIn = null, telematicsConnected = null, odoDriftKm = null)
                // Deliberately off is not an outage; drop any reminder so it cannot nag on.
                clearMgLostNotification()
                noNetworkSinceElapsed = null
                continue
            }
            val want = listOf(phone, password, settings.telematicsVin, settings.telematicsApi)
            // Nothing to gain from asking again: MG refused these exact credentials this run, or it
            // is waiting on a code the driver has not typed yet. Local, so no floor is stamped.
            val waitingOnCode = _state.value.pendingOtp != null && telematicsOtpSubmit.value == null
            if (want == refusedCreds || waitingOnCode) {
                _state.update { it.copy(telematicsConnected = false) }
                continue
            }
            // No point calling a car server on a dead link, and it would cost us the account:
            // a box blocked for hammering is a box with no range numbers at all. This is a local
            // check with no server traffic, so it is NOT stamped against the retry floor — at a
            // cold boot the hotspot takes seconds to associate, and holding the first real call
            // back by the 30s floor every time it did was exactly the start-of-drive lag the box
            // could least afford. Re-checked every wake instead, and the "link down" warning waits
            // out a grace period so it never barks on the ordinary power-on gap.
            if (!hasValidatedNetwork()) {
                if (noNetworkSinceElapsed == null) noNetworkSinceElapsed = nowElapsed
                Diagnostics.crumb("mg: no validated network, poll skipped")
                _state.update { it.copy(telematicsConnected = false) }
                if (nowElapsed - (noNetworkSinceElapsed ?: nowElapsed) >= MG_LOST_GRACE_MS) notifyMgLost()
                continue
            }
            noNetworkSinceElapsed = null
            // Committing to a real round-trip now, so the retry floor applies from here: a genuine
            // outage past this point cannot spin the loop against MG's servers once a second.
            lastAttemptElapsed = nowElapsed
            telematicsRefresh.value = false
            if (client == null || creds != want) {
                val framesDir = RawFrames.directory(this)
                // Seed the saved session, so a box that restarts every drive does not sign in
                // every drive. With a session the first status() below validates it; a sign-in
                // happens only when there is none, or when the server rejects the token.
                client = VehicleLink.create(
                    settings.telematicsApi,
                    phone, password, settings.telematicsVin.takeIf { it.isNotBlank() },
                    savedSession = settings.telematicsSession,
                    onRawResponse = { label, hex ->
                        val kind = when (label) {
                            "Status" -> "status.raw"
                            "Charge status" -> "charge.raw"
                            else -> label
                        }
                        RawFrames.record(framesDir, kind, hex)
                    },
                )
                creds = want
            }
            val c = client!!
            // Sign in when there is no session to try, or a code the driver just typed is waiting
            // to complete one. A failed sign-in ends the round: the status call would only sign in
            // again inside itself and be refused the same way.
            if (settings.telematicsSession == null || telematicsOtpSubmit.value != null) {
                val typedCode = telematicsOtpSubmit.value != null
                val failed = signInTelematics(c, settings)
                if (failed != null) {
                    noteFailure(failed, afterTypedCode = typedCode)
                    lastCallElapsed = SystemClock.elapsedRealtime()
                    continue
                }
            }

            runCatching {
                val status = c.status(includeCharge = true)
                val framesDir = RawFrames.directory(this)
                RawFrames.record(framesDir, "status.decoded", status.toString())
                status.charge?.let { RawFrames.record(framesDir, "charge.decoded", it.toString()) }
                val ch = status.charge
                val now = System.currentTimeMillis()
                // The box boots with the firmware's build date for a clock and GNSS corrects it
                // seconds into the drive. Charge bookkeeping is the one thing that must not run on
                // the uncorrected clock: a frame stamped weeks ago opens a charge event weeks ago,
                // and when the clock jumps mid-poll the session closes in the present — a row
                // spanning months, or a negative duration. Hold that bookkeeping until the clock is
                // trustworthy; nothing is lost, because reconcileWithSoc books any charge that
                // completed in the gap the moment a real clock arrives, from the state of charge
                // alone. The live readout below still runs, so the driver sees the battery at once.
                val clockOk = TripRepair.clockSynced(now)
                // What the car says about being shut down. Only the CAN bus: a locked car is not a
                // parked one, because the doors lock themselves above walking pace.
                val powerKw = Telematics.chargePowerKw(ch)
                // A snapshot without a SOC reading is not charge data — it is noise that would
                // make a battery-less trip look instrumented. The car can cut power any moment,
                // so every frame that does carry a SOC is written to disk immediately and never
                // held in memory. It also never lingers under the wrong owner: while the car is
                // moving it lands under the open trip, and once it has been parked (unplugged,
                // no motion for [PARKED_MOVE_GAP_MS]) it carries trip -1 instead — invisible to
                // every trip-scoped query but never lost, and source of the overnight drain read.
                // What the app knew about the pack before this frame is written, because in a
                // moment it will not be able to tell: the frame below goes straight into the
                // battery table, and anything asking afterwards for "the last reading" would get
                // this one back and compare it against itself.
                val socBeforeThisFrame = runCatching {
                    dao.lastSocBefore(now)?.let { row ->
                        row.socPercent?.let { ChargeReconciler.Reading(it, row.t) }
                    }
                }.getOrNull()

                if (Telematics.hasBatteryReading(ch) && ch != null) {
                    val t = lastFix?.t ?: now
                    // Guarded against the sentinel: `now - Long.MIN_VALUE` overflows negative, so
                    // before the first movement this compared -9.2e18 against the gap and came out
                    // "not parked". That happened to be harmless only because NO_TRIP and the
                    // parked bucket are both -1 — the same bug that broke the telematics
                    // scheduler, saved by a coincidence rather than a check.
                    val parked = ch.isCharging == false &&
                        lastMovedAt != Long.MIN_VALUE &&
                        (now - lastMovedAt) > PARKED_MOVE_GAP_MS
                    dao.insertBattery(
                        BatteryFrame.from(
                            status, ch, tripId = if (parked) -1 else tripId, t = t, powerKw = powerKw
                        )
                    )
                }

                // Charging sessions survive the drives they happened under. Whatever this frame
                // says, the ledger lands it in charge_events or closes the session it ends, and
                // fast sessions surface a prompt so the driver can price the kWh they actually
                // paid for. A slow session never prompts — the home rate stands.
                val capacity = settings.batteryCapacityKwh
                val ledger = ChargeLedger(dao, capacity, settings.homeRateInr, settings.outsideRateInr)
                if (clockOk) {
                    applyChargeChange(
                        dao,
                        ledger.observe(
                            ch?.isCharging, ch?.soc, powerKw, now, socBeforeThisFrame?.socPercent,
                            odometerKm = Telematics.carOdometerKm(status)
                        )
                    )
                }

                // Then the same question from the other direction: does the ledger explain the
                // pack? Almost all of this car's charging happens with the box switched off — it
                // is powered by the vehicle, so it dies at the moment the vehicle is plugged in —
                // and a fill nobody watched still has to appear in the history. Anything the
                // sessions cannot account for is booked here from the state of charge itself.
                val reconciled = if (clockOk) runCatching {
                    ledger.reconcileWithSoc(socBeforeThisFrame, ch?.soc, ch?.isCharging, now)
                }.getOrElse { ChargeLedger.Change.None } else ChargeLedger.Change.None
                // Both halves of the decision, whenever the pack moved. The trigger for this runs
                // only against the real car — there is no way to produce a telematics frame on a
                // desk — so the box has to be able to say for itself what it compared and what it
                // concluded. Silence here on a car that has plainly been charged is the symptom
                // to look for.
                val previousSoc = socBeforeThisFrame?.socPercent
                if (ch?.soc != null && previousSoc != null && previousSoc != ch.soc) {
                    Diagnostics.crumb(
                        "charge check: %.0f%% → %.0f%% (charging=%s) → %s".format(
                            previousSoc, ch.soc, ch.isCharging,
                            if (reconciled is ChargeLedger.Change.None) "nothing to book" else reconciled
                        )
                    )
                }
                applyChargeChange(dao, reconciled)

                // Coverage honesty: note that the poller ran at all, so the dashboard can show
                // the days it did not. Only on a real clock — a stale one would mark 15 Nov 2025
                // covered and leave today looking dark.
                if (clockOk) recordDailyCoverage(dao, settings.zone, now)

                // The car quotes its own odometer on telematics frames; the dash is ground truth,
                // so adopt it as the odometer anchor. Existing trips are never rewritten — the gap
                // between a car that had already covered 18k km before tracking began and the app's
                // count is an offset, not a measurement error, so it is absorbed here in one number.
                val carOdoKm = Telematics.carOdometerKm(status)
                adoptMgOdometerAnchor(carOdoKm, dao)
                // Anything ours counts up against that is drift (GNSS distance error, a wrong seed,
                // a wheel-off). Compare live so the setup page can offer a one-tap recalibrate, and
                // nag once a day when the mismatch grows past the noise floor.
                checkOdoDrift(carOdoKm, settings)

                // If a long stretch has gone by without a dash reading, the odometer window keeps
                // stretching uncalibrated — ask the driver to record one (at most once a day).
                checkOdoRecordDue(dao, settings)

                // Per-trip energy and the live efficiency readouts the drive screen shows.
                // Not the frame's word alone. A frame that says the pack filled itself while
                // driving is recorded above as evidence, but the readout, the trip's charge
                // summary and every range figure carry on from the previous level instead.
                val soc = BatteryMath.plausibleLiveSoc(
                    ch?.soc, socBeforeThisFrame?.socPercent, ch?.isCharging,
                    // How long since the reading we are comparing against. A wide gap means the car
                    // was parked — possibly on charge — between the two, so a big rise is real and
                    // the guard must not clamp the first post-charge frame back to last night.
                    gapMs = socBeforeThisFrame?.let { now - it.at } ?: 0L
                )
                if (soc != null && ch != null) {
                    val state = _state.value
                    if (tripId >= 0) {
                        val samples = dao.batteryRangeFor(tripId)
                        // The same rule the finished drive uses: the car's own counter first, the
                        // charge level only when it cannot answer. This was left on the charge
                        // level while the stored figure moved to the counter, and the live screen
                        // is where that hurts most — a drive six kilometres in has usually moved
                        // the state of charge by exactly one percent, so the mileage readout was
                        // dividing six kilometres by 0.53 kW·h and reporting 12.8 km/kW·h for a
                        // car that does eight. Worse, that figure is fed back into the rolling
                        // window, so the range at full climbed through the drive: 431 km at the
                        // start, 447 twenty minutes later, while the car's own estimate fell.
                        val energy = BatteryMath.driveEnergyKwh(samples, capacity, state.distanceM)
                        if (samples.isNotEmpty()) {
                            dao.setChargeSummary(tripId, samples.first().socPercent, soc, energy)
                        }
                        val readout = LiveRangeReadout.compute(
                            dao, tripId, state.distanceM, soc, ch, capacity, rangeAccuracy, energy, speedCurve
                        )
                        _state.value = state.copy(
                            batterySocPercent = soc,
                            batterySohPercent = cachedSohPercent,
                            batteryCharging = ch.isCharging,
                            batteryPluggedIn = ch.isPluggedIn,
                            telematicsCheckedAt = now,
                            batteryMileageKmPerKwh = readout.kmPerKwh,
                            batteryRangeAtFullKm = readout.rangeAtFullKm,
                            townRangeAtFullKm = readout.townAtFullKm,
                            highwayRangeAtFullKm = readout.highwayAtFullKm,
                            rangeAtSpeedKmh = readout.atSpeedKmh,
                            todayRangeFactor = readout.todayFactor,
                            driveStretches = readout.stretches,
                            driveTrace = readout.trace,
                            chargingPowerKw = powerKw.takeIf { ch.isCharging == true },
                            batteryRangeKm = readout.smartRangeKm,
                            mgBatteryRangeKm = ch.rangeKm,
                            liveRangeKm = readout.liveRangeKm,
                            tripEnergyKwh = energy,
                            tripCostInr = readout.tripCostInr,
                            exteriorTempC = status.exteriorTemperature
                        )
                    } else {
                        // No drive open — parked, or the departure not yet confirmed — but the
                        // charge level is known and the history is what it is, so the prediction
                        // is still ours to make. Dropping it here was what put the car's own
                        // quote on the glass between trips, and the driver saw the range jump
                        // from 200 to 400 and back at every stop.
                        val readout = LiveRangeReadout.compute(
                            dao, NO_TRIP, 0.0, soc, ch, capacity, rangeAccuracy, energy = null, curve = speedCurve
                        )
                        _state.value = _state.value.copy(
                            batterySocPercent = soc,
                            batteryCharging = ch.isCharging,
                            batteryPluggedIn = ch.isPluggedIn,
                            telematicsCheckedAt = now,
                            tripEnergyKwh = null,
                            tripCostInr = null,
                            batteryMileageKmPerKwh = null,
                            batteryRangeAtFullKm = readout.rangeAtFullKm,
                            townRangeAtFullKm = readout.townAtFullKm,
                            highwayRangeAtFullKm = readout.highwayAtFullKm,
                            rangeAtSpeedKmh = readout.atSpeedKmh,
                            todayRangeFactor = 1.0,
                            driveStretches = emptyList(),
                            driveTrace = emptyList(),
                            chargingPowerKw = powerKw.takeIf { ch.isCharging == true },
                            batteryRangeKm = readout.smartRangeKm,
                            mgBatteryRangeKm = ch.rangeKm,
                            liveRangeKm = null,
                            exteriorTempC = status.exteriorTemperature
                        )
                    }
                } else {
                    _state.value = _state.value.copy(
                        batterySocPercent = null, batteryCharging = null, batteryPluggedIn = null,
                        batteryRangeAtFullKm = null, batteryRangeKm = null, mgBatteryRangeKm = null,
                        townRangeAtFullKm = null, highwayRangeAtFullKm = null, rangeAtSpeedKmh = null,
                        todayRangeFactor = 1.0, driveStretches = emptyList(), driveTrace = emptyList(),
                        chargingPowerKw = null, odoDriftKm = null
                    )
                }

                // Whatever the frame carried, a round-trip that returned without throwing means
                // the MG link is up — the corner indicator can go green, and any "MG is offline"
                // reminder is cancelled: the connection it was nagging about is back.
                _state.update { it.copy(telematicsConnected = true) }
                clearMgLostNotification()

                // A fresh frame is exactly what a drive that had no link may have been waiting
                // for: the reading that closes a bracket around it. Run the sweep here rather
                // than on a timer of its own, because this is the only moment new evidence
                // arrives, and it cannot throw into the poll — its own failure is its own.
                runCatching { EnergySweep.run(dao, settings.zone) }
                    .onSuccess {
                        if (it.backfilled > 0 || it.estimated > 0) {
                            Diagnostics.crumb(
                                "energy sweep: ${it.backfilled} backfilled, ${it.estimated} estimated"
                            )
                        }
                    }
                    .onFailure { Diagnostics.crumb("energy sweep failed: $it") }

                // The library renews an expired token by itself. Keep what it renewed, or every
                // later start seeds the dead one and signs in afresh — once per drive, which is
                // exactly the repeated sign-in a verification-code challenge is built to trip.
                c.session()?.takeIf { it != settings.telematicsSession }?.let {
                    settings.telematicsSession = it
                    Diagnostics.crumb("telematics: saved a renewed sign-in")
                }
                consecutiveFailures = 0
            }.onFailure { e ->
                Diagnostics.crumb("telematics poll failed: $e")
                _state.update { it.copy(telematicsConnected = false) }
                noteFailure(e)
                // Re-authenticate only when the server actually refused the token. Clearing a valid
                // session on any failure — which is what this did — threw the token away on every
                // timeout or 5xx and signed in afresh, and it is repeated logins that make MG start
                // demanding a verification code a headless box cannot answer. A passing outage keeps
                // the session and simply retries after the backoff.
                if (Telematics.failureAction(e) == Telematics.FailureAction.SIGN_IN_AGAIN) {
                    Diagnostics.crumb("telematics: session rejected, signing in afresh")
                    c.clearSession()
                    settings.telematicsSession = null
                    val failed = signInTelematics(c, settings)
                    // Signed back in: fetch at the floor rather than a whole driving interval later.
                    if (failed == null) telematicsRefresh.value = true else noteFailure(failed)
                }
            }
            lastCallElapsed = SystemClock.elapsedRealtime()
            drivingIntervalMs = TelematicsSchedule.jittered(TELEMATICS_POLL_MS, TELEMATICS_POLL_JITTER_MS, kotlin.random.Random)
            heartbeatMs = TelematicsSchedule.jittered(TELEMATICS_HEARTBEAT_MS, TELEMATICS_HEARTBEAT_JITTER_MS, kotlin.random.Random)
        }
    }

    /**
     * Signs the box in, using a verification code if the driver has just supplied one.
     *
     * On success the session is persisted, so the next restart skips signing in, and any
     * verification prompt is cleared. Returns what went wrong, or null once signed in; the caller
     * decides what a refusal means for the next round (see [Telematics.failureAction]).
     */
    private suspend fun signInTelematics(link: VehicleLink, settings: Settings): Throwable? {
        val submitted = telematicsOtpSubmit.value
        val outcome = runCatching {
            if (submitted != null) link.loginWithOtp(submitted) else link.login()
        }
        telematicsOtpSubmit.value = null
        outcome.onSuccess {
            settings.telematicsSession = link.session()
            _state.update { it.copy(pendingOtp = null) }
            Diagnostics.crumb("telematics: signed in" + if (submitted != null) " with a code" else "")
        }.onFailure { e ->
            _state.update { it.copy(telematicsConnected = false) }
            Diagnostics.crumb("telematics sign-in failed: $e")
        }
        return outcome.exceptionOrNull()
    }

    /**
     * Puts the verification prompt on the driving screen — the moment MG has started asking for
     * a code, which a headless box cannot answer on its own. A refused code asks for the next one.
     */
    private fun raiseOtpPrompt(e: Throwable) {
        Diagnostics.crumb("telematics: MG asked for a verification code")
        val text = if (e is io.windsor.telematics.OtpRequiredException) {
            e.message ?: "MG wants the verification code it texted to your phone."
        } else {
            "MG did not accept that code. Enter the one it texted to your phone."
        }
        _state.update { it.copy(pendingOtp = OtpPrompt(text)) }
    }

    /**
     * Scheduled incremental export to the Google Docs link, on a selectable hourly cadence
     * (default: every hour).
     *
     * Only what has appeared since the last successful export is uploaded, so the payload stays
     * constant-sized no matter how much history the workbook holds; the workbook is the archive,
     * not a mirror that must be re-uploaded to keep existing. A run is due when none has succeeded
     * for the configured period; a failed run (no network, script not deployed yet) simply retries
     * the same delta on the next loop.
     */
    private suspend fun sheetsSyncLoop() {
        // Once, shortly after waking, whatever the clock says.
        //
        // The schedule below was written for a recorder that runs all day. This one does not: it
        // is powered by the car, so it is alive for the length of a journey and dead until the
        // next. A period measured in hours can pass entirely while the box is off, and then the
        // hour it is awake is the one hour that does not qualify — the backup never runs, and the
        // only place the history exists is the device most likely to be lost.
        //
        // Waking is also the moment there is most to say: recovery has just closed the drive the
        // ignition cut short, so the previous journey becomes exportable at exactly the point the
        // box comes back for the next one.
        delay(45_000L)
        backupNow("woke up")

        while (true) {
            delay(2 * 60_000L)
            val s = Settings(this)
            val periodMs = s.docsSyncHours * 3_600_000L
            if (s.webhookUrl.isBlank()) continue
            if (System.currentTimeMillis() - s.lastDocsSyncAt < periodMs) continue
            backupNow("on schedule")
        }
    }

    /**
     * One backup attempt, with the outcome kept where somebody can see it.
     *
     * The result used to go to a breadcrumb and nowhere else, which on a box nobody watches is the
     * same as nowhere. A link that has been refused on every attempt for weeks looks exactly like
     * one that is working, and the difference only shows up on the day the box is replaced.
     */
    private fun backupNow(why: String): Boolean {
        val s = Settings(this)
        if (s.webhookUrl.isBlank()) return false
        // Adopt any place names the driver typed into the sheet before pushing, so the export
        // writes those names back instead of overwriting them.
        runCatching { SheetsSync.importPlaceLabels(this, s.webhookUrl) }
            .onSuccess { if (it > 0) Diagnostics.crumb("adopted $it place name(s) from the sheet") }
        val r = runCatching { SheetsSync.exportDocs(this, s.webhookUrl, s.deviceId) }
            .getOrElse { Outbound.Result(0, 0, it.message ?: it::class.java.simpleName) }
        Diagnostics.crumb("backup ($why): " + (r.error ?: "${r.delivered}/${r.attempted} rows"))
        s.lastDocsError = r.error
        if (r.error == null) {
            s.lastDocsSyncAt = System.currentTimeMillis()
            if (r.delivered > 0) s.lastDocsRows = r.delivered
        }
        return r.error == null
    }

    /**
     * Marks today as a day the poller reached the MG servers, widening the captured window from
     * the first poll of the day to the latest. Any local day without a row was simply not
     * captured — which is exactly the honesty the archive's coverage display needs.
     */
    private fun recordDailyCoverage(dao: `in`.odograph.tracker.data.OdographDao, zone: java.util.TimeZone, now: Long) {
        val cal = java.util.Calendar.getInstance(zone)
        val day = cal.get(java.util.Calendar.YEAR) * 10_000 +
            (cal.get(java.util.Calendar.MONTH) + 1) * 100 +
            cal.get(java.util.Calendar.DAY_OF_MONTH)
        if (dao.telemetryDay(day) == null) {
            dao.insertTelemetryDayIfAbsent(day, first = now, last = now)
        } else {
            dao.setTelemetryDayLast(day, now)
        }
        // Parked frames are meter records, not history: anything past 60 days is unneeded for a
        // drain read and would otherwise pile up forever under trip -1. Indexed, so this is cheap.
        runCatching { dao.pruneParkedFrames(now - 60L * 24 * 3_600_000L) }
    }

    /**
     * Settles what the previous run left open, using the first fix as the clock.
     *
     * On resume the whole live readout is rebuilt from the points the drive already wrote, not
     * started from zero. Without that the trip would carry on in the database while the screen
     * showed 0.0 km — and the odometer, which adds the live figure to the lifetime total, would
     * quietly lose the distance covered before the interruption.
     */
    private fun resolveInterruption(dao: OdographDao, fix: Fix) {
        pendingInterruption = false
        val outcome = runCatching {
            TripRecovery.resumeOrClose(dao, fix, capacityKwh = settings.batteryCapacityKwh)
        }.getOrElse { TripRecovery.Interrupted.Closed(TripRecovery.Recovery()) }

        when (outcome) {
            is TripRecovery.Interrupted.Closed -> {
                recovery = outcome.recovery
                // The orphan has only now joined the closed trips, so the lifetime base it
                // contributes to was computed without it at startup.
                odoBaseKm = `in`.odograph.tracker.core.Odometer.liveOdoKm(
                    settings, dao.trackedDistanceM() / 1000.0
                )
                _state.value = _state.value.copy(tripId = NO_TRIP, odoKm = odoBaseKm)
            }

            is TripRecovery.Interrupted.Resume -> {
                tripId = outcome.tripId
                startedAt = outcome.startedAt
                pendingFixes.clear()
                track = LiveTrack().also { t -> outcome.fixes.forEach(t::add) }

                val stats = TripStats.compute(outcome.fixes)
                // The last moment the car was actually seen moving, so a drive that was already
                // sitting still when the recorder died can still arrive on schedule instead of
                // having its stillness clock reset by the restart.
                lastMovedAt = outcome.fixes.lastOrNull { it.speedMps >= Arrival.STILL_SPEED_MPS }?.t
                    ?: outcome.fixes.firstOrNull()?.t ?: fix.t
                lastAcceptedSpeedMps = outcome.fixes.lastOrNull()?.speedMps
                // The recorder was not watching while it was dead, so that stretch is blind time
                // rather than a car standing still — exactly the distinction a tunnel needs.
                blindMs = (fix.t - (outcome.fixes.lastOrNull()?.t ?: fix.t)).coerceAtLeast(0L)
                _state.value = _state.value.copy(
                    tripId = tripId,
                    distanceM = track.distanceM,
                    movingS = stats.movingS,
                    maxSpeedMps = stats.maxSpeedMps,
                    elevGainM = track.elevGainM,
                    elevLossM = track.elevLossM
                )
                Diagnostics.crumb(
                    "resumed trip=$tripId at %.2f km after a %.0fs gap".format(
                        track.distanceM / 1000.0, (fix.t - (outcome.fixes.lastOrNull()?.t ?: fix.t)) / 1000.0
                    )
                )
            }
        }
    }

    /**
     * Has the car actually set off?
     *
     * Two ways to say yes, matching [TripStats.moved] so that what opens a trip and what keeps one
     * cannot disagree: a sustained speed, or simply having ended up somewhere else. The streak is
     * what stops a single GPS blip from opening a drive at a parked car, and the displacement is
     * what stops a slow crawl out of a car park from being dismissed as one.
     */
    private fun departed(): Boolean = Departure.departed(pendingFixes.toList(), track.speedMps)

    /**
     * Opens the trip the held fixes turned out to belong to, and writes them into it.
     *
     * Back-dated to the first held fix so the drive starts where the car was standing rather than
     * wherever it had got to by the time three fixes agreed it was moving.
     */
    private fun openTripFromPending(dao: OdographDao) {
        val first = pendingFixes.first()
        tripId = TripRecovery.startOnMove(dao, first.t, first.lat, first.lon, recovery)
        // A drive that sets off with no link needs the estimate ready from its first kilometre,
        // and the rate is priced from the fills before *this* drive, so both are refreshed here.
        refreshRangeAccuracy(dao)
        recovery = TripRecovery.Recovery()
        startedAt = first.t
        // Any telematics frame that arrived in the open-on-movement window was written before this
        // trip existed and so carries the parked bucket though the car was already driving. Claim
        // those frames onto the drive now — otherwise its opening, the fullest frame where the
        // energy count should begin, stays lost in the parked pile. See claimParkedFramesSince.
        val claimedFrames = dao.claimParkedFramesSince(tripId, first.t)
        Diagnostics.crumb(
            "trip opened on movement trip=$tripId" +
                if (claimedFrames > 0) " (claimed $claimedFrames opening frame(s))" else ""
        )

        // All but the last: the caller writes that one itself, and a point written twice would
        // put a zero-length segment into the middle of the departure.
        pendingFixes.dropLast(1).forEach {
            dao.appendPoint(
                PointEntity(
                    tripId = tripId, t = it.t, lat = it.lat, lon = it.lon,
                    speedMps = it.speedMps, bearingDeg = null, altitudeM = it.altitudeM,
                    accuracyM = it.accuracyM, interpolated = it.interpolated
                )
            )
        }
        pendingFixes.clear()
    }

    /**
     * Ends the open drive and returns the recorder to waiting for the next one.
     *
     * The trip is written through the same path a boot would have used, so a drive closed by
     * parking and a drive closed by a power cut are recorded identically — and one that turns out
     * not to have moved is discarded by that path rather than surfacing as a 0 km row.
     */
    /** The driver's own "this drive is over". Same close as arrival; the reason is what differs. */
    private fun mergeTripsNow(a: Long, b: Long) {
        val dao = OdographDb.get(this).dao()
        val live = tripId
        val survivor = if (live != NO_TRIP && (a == live || b == live)) {
            // One of them is the drive being recorded. It stays open and keeps recording: the
            // other drive is folded into it and the start back-dated, so a stop that got split
            // off rejoins the drive in progress rather than ending it. Closing it here — which is
            // what the first version did — ended the live drive and let a new one start on the
            // next fix, which is precisely what the driver did not want.
            mergeIntoLiveTrip(dao, other = if (a == live) b else a)
        } else {
            runCatching { TripRecovery.mergeTrips(dao, a, b, settings.batteryCapacityKwh) }.getOrNull()
        }
        Diagnostics.crumb("merge $a + $b -> ${survivor ?: "no change"}")
        dataChanged.value = dataChanged.value + 1
    }

    /**
     * Folds a finished drive into the one being recorded, and keeps recording.
     *
     * The live drive's row is kept — same [tripId], so the fix pump carries straight on. The other
     * drive's points and frames move onto it, its row is deleted, and if it began earlier the live
     * drive's start and origin are back-dated to it. The in-memory track is rebuilt from the
     * combined points so the distance and time on the glass jump to the whole drive and go on
     * climbing. Energy and cost are left for the eventual close, exactly as for any open drive.
     *
     * Returns the live trip id, or null if the other drive is missing or somehow still open.
     */
    private fun mergeIntoLiveTrip(dao: OdographDao, other: Long): Long? {
        if (other == tripId) return null

        // The data move is shared with the two-closed-drives path's sibling and is tested there;
        // here we add only what is live — the recorder's own start clock and in-memory track.
        TripRecovery.foldIntoOpenTrip(dao, openId = tripId, closedId = other) ?: return null
        dao.tripById(tripId)?.let { startedAt = it.startedAt }

        // Rebuild the live track from every point now under this drive, in time order, so the
        // readout reflects the combined drive and the next fix keeps accumulating onto it.
        val fixes = dao.pointsFor(tripId).map {
            Fix(it.t, it.lat, it.lon, it.speedMps, it.accuracyM, it.interpolated, it.altitudeM)
        }
        track = LiveTrack().also { t -> fixes.forEach(t::add) }
        // Reseed the moving-time counter from the combined track, or the screen keeps the tiny
        // moving time of the live portion against the whole drive's distance — the very thing
        // that made 30 km look like it cost too much because it seemed to happen in ten minutes.
        // Distance follows the rebuilt track; elapsed follows the back-dated start; both on the
        // next publish. The stored trip recomputes all three at close regardless.
        val moved = TripStats.compute(fixes).movingS
        _state.update { it.copy(movingS = moved) }
        lastFix?.let { publishLiveState(it, it.speedMps, moving = true) }
        return tripId
    }

    /**
     * Corrects an open drive's start the instant the box's clock does, without losing the opening.
     *
     * The box wakes with the firmware's build date for a clock and GNSS/NTP corrects it minutes
     * into the drive; until then every fix is stamped weeks in the past, so the moment the clock
     * jumps the screen would read a duration of weeks. This is the same correction the closed-trip
     * repair applies ([TripRepair.correctStaleOpening]), run live against the just-corrected clock:
     * the stale opening is carried bodily onto the true clock — its kilometres kept — and the start
     * and in-memory track are rebuilt from the whole, correctly-timed drive.
     */
    private fun reanchorLiveStart(dao: OdographDao, nowOnCorrectedClock: Long) {
        val id = tripId
        if (id < 0) return
        val corrected = TripRepair.correctStaleOpening(dao, id, nowOnCorrectedClock) ?: return
        dao.setStartedAt(id, corrected.startedAt)
        startedAt = corrected.startedAt
        track = LiveTrack().also { t ->
            dao.pointsFor(id).forEach { p ->
                t.add(Fix(p.t, p.lat, p.lon, p.speedMps, p.accuracyM, p.interpolated, p.altitudeM))
            }
        }
        // The stillness clock was ticking on the old timeline; left alone it would read the whole
        // clock jump as time parked and close the drive on the spot. Pull it onto the corrected
        // clock so arrival is judged from here, not from weeks ago.
        if (lastMovedAt == Long.MIN_VALUE || lastMovedAt < corrected.startedAt) lastMovedAt = nowOnCorrectedClock
        Diagnostics.crumb("live start re-anchored past clock skew trip=$id (%.0fd)".format(corrected.offsetMs / 86_400_000.0))
    }

    private fun endTripNow() {
        if (tripId == NO_TRIP) return
        val dao = OdographDb.get(this).dao()
        Diagnostics.crumb("closing trip=$tripId: ended by the driver")
        closeTripOnArrival(dao)
        lastFix?.let { publishLiveState(it, 0f, moving = false) }
    }

    private fun closeTripOnArrival(dao: OdographDao) {
        val closed = tripId
        // Pricing is not passed in: a closing drive is billed from the fills that preceded it,
        // by driveCost, and the flat rates that used to travel here were read by nothing.
        recovery = TripRecovery.close(dao, closed, capacityKwh = settings.batteryCapacityKwh, placeCaptureRadiusM = settings.placeCaptureRadiusM)
        tripId = NO_TRIP
        startedAt = null
        pendingFixes.clear()
        track = LiveTrack()
        refreshRangeAccuracy(dao)
        Diagnostics.crumb("trip closed on arrival trip=$closed")
        // Tell any open list screen that history just changed, exactly as a merge does. Without
        // this a hand-ended drive is written to disk but the detail pane keeps showing the drive's
        // pre-close snapshot — no end time, stale distance and duration — until the driver leaves
        // the screen and comes back.
        dataChanged.value = dataChanged.value + 1
        // Back it up now rather than at the next scheduled hour. The drive has just become
        // exportable and the ignition may be seconds from cutting: on this box "later" is a
        // promise the hardware cannot keep.
        io.launch { backupNow("drive finished") }
    }

    /**
     * Re-scores the range estimate against the drives it has now seen.
     *
     * Every score is out of sample by construction — a drive is predicted by a model built only
     * from the drives before it — because scoring a model against its own training data reports a
     * perfect estimate for any model at all.
     */
    private fun refreshRangeAccuracy(dao: OdographDao) {
        runCatching {
            val samples = dao.efficiencySamples().map { it.toSample() }
            rangeAccuracy = RangeCalibration.accuracy(
                RangeCalibration.backtest(samples, settings.zone)
            )
            // The same two figures the sweep uses to estimate a closed drive, so what the screen
            // shows live and what the archive shows afterwards come from one rule.
            learnedKwhPer100Km = EnergySweep.learnedKwhPer100Km(dao, settings.zone)
            // Six months: long enough that a speed driven once a month still has a figure, short
            // enough that a summer of air conditioning gives way to the cooler months.
            speedCurve = SpeedRange.learn(
                SpeedRange.stretches(dao.drivingFrames(System.currentTimeMillis() - SPEED_CURVE_HISTORY_MS))
            )
            // The dial reads the speedometer against it every frame, so the screen holds it too.
            _state.update { it.copy(speedCurve = speedCurve) }
            // The cost of one kilowatt-hour *is* the blended rate: asking the real billing
            // function for it keeps this from ever disagreeing with how a measured drive is priced.
            blendedRateInr = TripRecovery.driveCost(dao, 1.0, startedAt ?: System.currentTimeMillis())
            // State of health, measured against nameplate from the near-full frames.
            cachedSohPercent = BatteryHealth.measure(
                dao.highSocBattery(BatteryHealth.MIN_SOC_PERCENT)
            )?.sohPercent
        }
    }

    /**
     * How long the receiver may go quiet before the screen admits it, milliseconds.
     *
     * Fixes arrive about once a second. Six is long enough that ordinary jitter never trips it and
     * short enough that the driver is not lied to for meaningful time — and it matches the gap
     * after which [LiveTrack] already stops believing its own derived speed.
     */
    private val fixStaleMs = 6_000L

    /**
     * Tells the screen when the car has stopped being visible.
     *
     * Everything on the driving screen is published from [record], which only runs when a fix
     * arrives. So when the signal goes — a basement, a tunnel, a multi-storey — nothing publishes
     * anything, and the last frame simply stays on the glass: `hasFix` true, the needle wherever
     * it was. A driver parked two floors underground watches the car apparently doing ten or
     * twelve km/h, and the one reading on the screen that is always supposed to be true, the
     * speedometer, is the one that is lying.
     *
     * Nothing else changes. The drive is not ended — losing sight of a car is not the same as the
     * car stopping, which is what [Arrival.stillForMs]'s blind time is for — and no distance or
     * duration is touched, because none of it is known. Only the two things that would otherwise
     * be false are corrected: the speed, and the claim to have a fix at all.
     */
    private suspend fun fixWatchdog() {
        while (true) {
            delay(1_000L)
            val last = lastFixAtElapsed
            if (last == 0L) continue
            val quietFor = SystemClock.elapsedRealtime() - last
            val state = _state.value
            if (quietFor >= fixStaleMs && (state.hasFix || state.speedMps != 0f)) {
                _state.value = state.copy(hasFix = false, speedMps = 0f, overLimit = false)
                Diagnostics.crumb("no fix for ${quietFor / 1000}s — speedometer zeroed, drive left open")
            }
        }
    }

    /** Gap since the previous fix, seconds. Zero when this is the first one. */
    private fun secondsSinceLastFix(fix: Fix): Float =
        lastFix?.let { (fix.t - it.t) / 1000f } ?: 0f

    /** The live readout, which a parked car still gets — it just is not recording a drive. */
    private fun publishLiveState(
        fix: Fix,
        speedMps: Float,
        moving: Boolean,
        overLimit: Boolean = false,
        speedLimitKmh: Int = settings.speedLimitKmh
    ) {
        val cur = _state.value
        _state.value = cur.copy(
            hasFix = true,
            speedMps = speedMps,
            distanceM = if (moving) track.distanceM else 0.0,
            elapsedS = if (moving) (fix.t - (startedAt ?: fix.t)) / 1000 else 0,
            // Reckoned only while nothing has measured the drive. The moment a telematics frame
            // gives a real figure the MG poll fills tripEnergyKwh, the screen switches to it, and
            // this is ignored — a measurement is never overwritten by a guess of the same thing.
            estimatedTripEnergyKwh = if (moving && cur.tripEnergyKwh == null) {
                EnergyRecovery.estimatedKwh(track.distanceM / 1000.0, learnedKwhPer100Km)
            } else null,
            estimatedTripCostInr = if (moving && cur.tripEnergyKwh == null) {
                val kwh = EnergyRecovery.estimatedKwh(track.distanceM / 1000.0, learnedKwhPer100Km)
                val rate = blendedRateInr
                if (kwh != null && rate != null) BatteryMath.round2(kwh * rate) else null
            } else null,
            // The same test the stored trip applies, so the live readout and the saved figure
            // cannot disagree about what the car was doing — and a spike cannot park itself at the
            // top of the screen for the rest of the drive.
            maxSpeedMps = when {
                !moving -> 0f
                SpeedSanity.isPlausible(lastAcceptedSpeedMps, speedMps, secondsSinceLastFix(fix)) ->
                    maxOf(cur.maxSpeedMps, speedMps).also { lastAcceptedSpeedMps = speedMps }
                else -> cur.maxSpeedMps
            },
            // Real elapsed time between fixes, not one second per fix: the receiver delivers up
            // to five fixes a second, and counting each as a second made MOVING run five times
            // fast. The stored trip already measures this from the points; the live figure now
            // agrees with it.
            movingS = when {
                !moving -> 0
                speedMps > 0.5f -> cur.movingS + secondsSinceLastFix(fix).toLong().coerceIn(0L, 10L)
                else -> cur.movingS
            },
            elevGainM = if (moving) track.elevGainM else 0.0,
            elevLossM = if (moving) track.elevLossM else 0.0,
            tripId = tripId,
            overLimit = overLimit,
            speedLimitKmh = speedLimitKmh,
            odoKm = odoBaseKm + liveTripKm() * `in`.odograph.tracker.core.Odometer.factor(settings),
            lat = fix.lat,
            lon = fix.lon
        )
    }

    private fun record(fix: Fix) {
        if (restoring) return
        val dao = OdographDb.get(this).dao()

        if (pendingInterruption) resolveInterruption(dao, fix)

        if (tripId == NO_TRIP) {
            // No trip yet, so nothing to write these against. They are held instead, and the
            // window is rebuilt into the track each time so a car standing still under GPS jitter
            // accumulates at most a minute of wander rather than a whole night of it.
            // Time-bounded, not just count-bounded: the oldest held fix becomes the drive's
            // start, and the location source's cached "last known" position — months old on a
            // box with no SIM — used to arrive first and sit there. See FixWindow.
            val window = FixWindow.admit(pendingFixes.toList(), fix)
            pendingFixes.clear()
            pendingFixes.addAll(window)
            track = LiveTrack().also { t -> pendingFixes.forEach(t::add) }

            if (departed()) {
                openTripFromPending(dao)
            } else {
                // The instrument still works while parked; it just is not recording a drive.
                publishLiveState(fix, track.speedMps, moving = false)
                lastFix = fix
                return
            }
        } else {
            // Anchor-based distance and derived speed, shared with the stored-trip maths so the
            // live readout and the saved totals cannot disagree. The network provider supplies no
            // speed at all, so without derivation the gauge sits at zero for an entire drive.
            track.add(fix)
        }

        dao.appendPoint(
            PointEntity(
                tripId = tripId, t = fix.t, lat = fix.lat, lon = fix.lon,
                speedMps = fix.speedMps, bearingDeg = null, altitudeM = fix.altitudeM,
                accuracyM = fix.accuracyM, interpolated = fix.interpolated
            )
        )

        // The box can boot with a wall clock months in the past and correct it once GPS answers,
        // which back-dates the drive's start to a stale fix and blows the elapsed time up to
        // thousands of hours. When this fix lands implausibly far after the recorded start, the
        // start is that artefact — re-anchor past the leading gap so the time is right and the
        // drive files under today rather than vanishing under a bad date.
        if (tripId >= 0 && startedAt?.let { fix.t - it > MAX_OPEN_TRIP_MS } == true) {
            reanchorLiveStart(dao, nowOnCorrectedClock = fix.t)
        }

        lastFixAtElapsed = SystemClock.elapsedRealtime()
        val effectiveSpeedMps = track.speedMps

        val speedKmh = effectiveSpeedMps * 3.6f

        // A moving car cannot be charging. The plug is unavoidably out the moment a real drive
        // begins, so end any open charge on confirmed motion even if the MG "goodbye" frame never
        // arrives (network down, API stale). A single GPS blip must not end a charge, hence the
        // streak confirm; a fresh movement streak after parking re-arms the guard for the next drive.
        if (effectiveSpeedMps >= DRIVE_START_SPEED_MPS) {
            drivingFixStreak++
            if (drivingFixStreak >= DRIVE_START_CONFIRM_FIXES && !driveEndedCharge) {
                driveEndedCharge = true
                endChargeForDriveStart(dao, fix.t)
            }
        } else {
            drivingFixStreak = 0
            driveEndedCharge = false
        }

        // A gap in the fixes is time nobody can account for. Counted here so the stillness test
        // below measures how long the car has been seen to be stationary, not how long it has been
        // since anything was seen at all.
        val gapMs = lastFix?.let { fix.t - it.t }?.coerceAtLeast(0L) ?: 0L
        if (gapMs >= Arrival.BLIND_GAP_MS) {
            blindMs += gapMs
            Diagnostics.crumb("no fixes for ${gapMs / 1000}s — not counting it as the car standing still")
        }
        if (effectiveSpeedMps >= Arrival.STILL_SPEED_MPS) {
            lastMovedAt = fix.t
            blindMs = 0L
        }

        // A drive that has arrived is written now rather than at the next boot, so an outing with
        // a stop in the middle is two trips rather than one that begins and ends at home.
        val stillForMs = Arrival.stillForMs(lastMovedAt, fix.t, blindMs)
        if (tripId != NO_TRIP && Arrival.arrived(stillForMs)) {
            // Why, not just that. "I don't know how the trip got ended" is not a question the
            // driver should have to ask twice, and a closed drive leaves no other trace of what
            // convinced the recorder the car had parked.
            Diagnostics.crumb(
                "closing trip=%d: still for %ds (the %d-minute limit)".format(
                    tripId, stillForMs / 1000, Arrival.STILL_MS / 60_000
                )
            )
            closeTripOnArrival(dao)
            publishLiveState(fix, effectiveSpeedMps, moving = false)
            lastFix = fix
            return
        }
        val limit = settings.speedLimitKmh
        if (limit != configuredLimit) {
            configuredLimit = limit
            speedAlert.reconfigure(AlertConfig(limitKmh = limit.toFloat()))
        }
        val alert = speedAlert.update(speedKmh, fix.t)
        if (alert.sound) runCatching { alertSound.play(settings.alertMode) }

        publishLiveState(
            fix, effectiveSpeedMps, moving = true,
            overLimit = alert.overLimit, speedLimitKmh = limit
        )
        lastFix = fix
    }

    /**
     * Routes a ChargeLedger outcome to wherever the driver should see it: a fresh fast session
     * prompts for a price at close, a fast session that closed unpriced leaves a durable reminder
     * so the ask survives the car door, and a slow charge never interrupts. Shared by the
     * telematics frame path and the drive-start close so both end a session identically.
     */
    private fun applyChargeChange(dao: `in`.odograph.tracker.data.OdographDao, change: ChargeLedger.Change) {
        when (change) {
            is ChargeLedger.Change.Opened -> {
                val e = change.event
                // Every session earns a charge location: the driveway it was plugged into,
                // whether that is a labelled home or a nameless public spot. Resolved at
                // session start so the Charging screen can group fills by where they
                // happened and report the per-location kWh.
                lastFix?.let { fix ->
                    if (fix.lat.isFinite() && fix.lon.isFinite()) {
                        val placeId = PlaceResolver(dao, labeledRadiusM = settings.placeCaptureRadiusM).resolve(fix.lat, fix.lon)
                        dao.setChargePlace(e.id, placeId, fix.lat, fix.lon)
                    }
                }
                val fastLooking = (e.peakPowerKw ?: 0.0) >= `in`.odograph.tracker.core.BatteryMath.FAST_CHARGE_KW
                if (fastLooking) {
                    _state.update {
                        if (it.pendingChargePrompt == null) {
                            it.copy(pendingChargePrompt = ChargePrompt(e.id, 0.0, isOpen = true))
                        } else it
                    }
                }
            }
            is ChargeLedger.Change.Closed -> {
                val e = change.event
                if (e.kind == `in`.odograph.tracker.core.BatteryMath.ChargeKind.FAST.ordinal) {
                    // Never silence the ask twice: a fast session that closes unpriced gets
                    // a durable reminder row the moment it closes, so a charge made after
                    // locking the car can surface at the next drive instead of vanishing.
                    if (e.enteredRateInr == null && e.enteredBillInr == null) {
                        dao.upsertReminder(
                            PriceReminderEntity(
                                eventId = e.id, raisedAt = System.currentTimeMillis()
                            )
                        )
                    }
                    _state.update {
                        if (it.pendingChargePrompt == null) {
                            it.copy(
                                pendingChargePrompt = ChargePrompt(
                                    e.id, e.energyKwh, isOpen = false, currentCostInr = e.costInr
                                )
                            )
                        } else it
                    }
                }
            }
            // The same charge carrying on: its place, its price and any reminder are already its own.
            is ChargeLedger.Change.Resumed ->
                Diagnostics.crumb("charge: #${change.event.id} carried on at %.0f%%".format(change.event.endSoc ?: 0.0))
            ChargeLedger.Change.None -> {}
        }
    }

    /**
     * Closes an open charge session because the car demonstrably started driving. A moving car is
     * physically not plugged in, so motion is as authoritative an end as the telematics "goodbye"
     * frame — and works when the MG link is down or the frame stale. It books energy from the last
     * SOC the car reported and prices the session normally, so nothing is lost except the "in
     * progress" limbo.
     */
    private fun endChargeForDriveStart(dao: `in`.odograph.tracker.data.OdographDao, at: Long) {
        val capacity = settings.batteryCapacityKwh
        val change = ChargeLedger(dao, capacity, settings.homeRateInr, settings.outsideRateInr)
            .endByDriving(at)
        applyChargeChange(dao, change)
    }

    private fun startInForeground() {
        val n = buildNotification()
        // The 3-arg overload only exists from API 29; minSdk is 26.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } else {
            startForeground(NOTIFICATION_ID, n)
        }
    }

    /**
     * True when the device currently has an internet link the OS has validated — the exact test
     * for "is the hotspot actually up". A network that is up but unvalidated (e.g. a captive
     * portal) would burn a login attempt and could block the account, so it counts as down.
     */
    private fun hasValidatedNetwork(): Boolean = runCatching {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }.getOrDefault(false)

    /**
     * One heads-up per sustained outage that the MG link is down, never a bark every poll. The
     * driver's reminder: the car is fine, the hotspot just needs reconnecting. Deliberately
     * silent when credentials are missing or telemetry is switched off — that is a choice, not
     * an outage, and the corner pill already shows it.
     */
    private fun notifyMgLost() {
        val now = System.currentTimeMillis()
        // Null is "never notified". It used to be Long.MIN_VALUE, and `now - Long.MIN_VALUE`
        // overflows to about -9.2e18 — which is below any gap, so this returned early every time
        // and the stamp below was never reached. The warning that the car link was down could
        // therefore never appear, which is precisely why the link being down went unnoticed.
        val since = lastMgLostNotifyAt?.let { now - it }
        if (since != null && since < MG_LOST_NOTIFY_GAP_MS) return
        lastMgLostNotifyAt = now
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(
                MG_ALERT_NOTIFICATION_ID,
                Notification.Builder(this, CHANNEL_ID)
                    .setContentTitle("Odograph")
                    .setContentText("MG link is down — reconnect the hotspot")
                    .setSmallIcon(android.R.drawable.ic_menu_compass)
                    .setAutoCancel(true)
                    .build()
            )
        }
    }

    /**
     * Adopts the car's own dash odometer (reported over MG telematics) as the authoritative source.
     * The 18,000 km a car carried before the app started counting is a baseline offset — it must not
     * be distributed across the recorded trips, which are real travelled kilometres. So instead of
     * calibrating (which would rescale a window of trips), this snapshots the anchor: the car's dash
     * number plus however much the app has measured since that quote. The base shifts once, live;
     * trips are untouched.
     */
    /**
     * The open drive's distance, as the odometer readout counts it.
     *
     * One definition, used by both the anchor and the screen. They used to have their own: the
     * anchor read the live state's distance, which is zero whenever no trip is open, while the
     * screen added the track's. A telematics frame landing in that window anchored as though the
     * drive had not happened, and the screen then added it a second time — the odometer ran ahead
     * of the dash by exactly the distance of the trip in progress.
     */
    private fun liveTripKm(): Double =
        if (tripId == NO_TRIP) 0.0 else track.distanceM / 1000.0

    private fun adoptMgOdometerAnchor(carOdoKm: Double?, dao: `in`.odograph.tracker.data.OdographDao) {
        if (carOdoKm == null || carOdoKm <= 0.0) return
        val tripKm = liveTripKm()
        val measuredNow = dao.trackedDistanceM() / 1000.0 + tripKm
        if (!`in`.odograph.tracker.core.Odometer.adoptCarOdo(settings, carOdoKm, measuredNow)) return
        // Run the screen's own arithmetic backwards, so the reading it produces is the car's dash.
        val factor = `in`.odograph.tracker.core.Odometer.factor(settings)
        odoBaseKm = `in`.odograph.tracker.core.Odometer.baseForCarOdo(carOdoKm, tripKm, factor)
        _state.update { it.copy(odoKm = odoBaseKm + tripKm * factor) }
    }

    /**
     * Compares the car's own odometer against the app's computed one and surfaces the result.
     *
     * The car is ground truth: its dash reading ticks up with real wheel revolutions, while ours
     * is a GNSS count-up from a seeded 20,000 km baseline. A small |drift| is normal — GPS
     * distance error lives in the low single digits of kilometres. A persistent mismatch past
     * [ODO_DRIFT_FLAG_KM] is worth a once-a-day heads-up (never a bark on every poll), and the
     * setup page offers a one-tap recalibrate that snaps our baseline to the car's number.
     */
    private fun checkOdoDrift(carOdoKm: Double?, settings: Settings) {
        if (carOdoKm == null || carOdoKm <= 0.0) return
        val ours = _state.value.odoKm ?: return
        val drift = carOdoKm - ours
        _state.update { it.copy(odoDriftKm = drift) }
        if (kotlin.math.abs(drift) >= ODO_DRIFT_FLAG_KM) {
            val now = System.currentTimeMillis()
            if (now - settings.odoDriftNaggedAt < 24 * 60 * 60_000L) return
            settings.odoDriftNaggedAt = now
            runCatching {
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(
                    ODO_ALERT_NOTIFICATION_ID,
                    Notification.Builder(this, CHANNEL_ID)
                        .setContentTitle("Odograph")
                        .setContentText(
                            "Odometer drift %+.1f km vs the car — recalibrate in Settings".format(drift)
                        )
                        .setSmallIcon(android.R.drawable.ic_menu_compass)
                        .setAutoCancel(true)
                        .build()
                )
            }
        }
    }

    private fun clearMgLostNotification() {
        runCatching {
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .cancel(MG_ALERT_NOTIFICATION_ID)
        }
    }

    /**
     * Nags the driver to type in the current dash reading when a long stretch of tracking has
     * gone without one. The odometer window grows uncalibrated in the meantime, so a single
     * prompt a day is the difference between a tiny correction and a big one.
     */
    private fun checkOdoRecordDue(dao: `in`.odograph.tracker.data.OdographDao?, settings: Settings) {
        if (dao == null) return
        // The car reports its own dash read over telematics, so once it has been quoted the
        // odometer self-corrects and there is nothing left for the driver to type in.
        if (`in`.odograph.tracker.core.Odometer.anchored(settings)) return
        val freshKm = `in`.odograph.tracker.core.Odometer.recordDueAt(
            settings, dao.trackedDistanceM() / 1000.0
        ) ?: return
        val now = System.currentTimeMillis()
        if (now - settings.odoRecordDueNaggedAt < 24 * 60 * 60_000L) return
        settings.odoRecordDueNaggedAt = now
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(
                ODO_RECORD_NOTIFICATION_ID,
                Notification.Builder(this, CHANNEL_ID)
                    .setContentTitle("Odograph")
                    .setContentText(
                        "%.0f km since the last odometer reading — record it in Settings".format(freshKm)
                    )
                    .setSmallIcon(android.R.drawable.ic_menu_compass)
                    .setAutoCancel(true)
                    .build()
            )
        }
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Recording", NotificationManager.IMPORTANCE_LOW)
            )
        }
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Odograph")
            .setContentText("Recording this drive")
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setOngoing(true)
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        running = null
        runCatching { DashboardServer.stop() }
        if (this::alertSound.isInitialized) runCatching { alertSound.release() }
        if (this::source.isInitialized) source.stop()
        io.cancel()
        recorder.cancel()
        super.onDestroy()
    }
}
