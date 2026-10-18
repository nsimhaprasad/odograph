package `in`.odograph.tracker.record

import `in`.odograph.tracker.core.LiveCharge
import `in`.odograph.tracker.data.OdographDao

/**
 * The charge in progress, read off disk for the CHARGE screen.
 *
 * Read from the database every time rather than held by the poller, because the database is the
 * one thing that survives the box going off and on mid-charge: a panel built from it shows the
 * same charge on every wake, before the first new frame has even arrived.
 */
object LiveChargeSource {

    /**
     * How far before the session's start to look for its frames, milliseconds.
     *
     * A frame is stamped with the last GPS fix, which can trail the poll that opened the session
     * by a little; ten minutes covers that without reaching back into an earlier charge.
     */
    private const val LOOKBACK_MS = 10 * 60_000L

    fun load(
        dao: OdographDao,
        now: Long,
        capacityKwh: Double,
        tariff: LiveCharge.Tariff,
        kmPerKwh: Double?
    ): LiveCharge.View? {
        val session = dao.openChargeEvent() ?: return null
        val frames = dao.batteryBetween(session.startTime - LOOKBACK_MS, now)
        return LiveCharge.build(session, frames, now, capacityKwh, tariff, kmPerKwh)
    }
}
