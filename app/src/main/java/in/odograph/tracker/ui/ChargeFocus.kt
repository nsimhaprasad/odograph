package `in`.odograph.tracker.ui

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * When the charge screen comes forward, and what it says while there is no charge to show.
 *
 * A charge with the box switched on is a window of a few minutes: the plug goes in, the car is
 * locked, the box goes off. On 23 Oct 2026 the box caught the start of a slow charge within a
 * minute and opened the session, and none of it was seen, because the box was on the driving
 * screen and the charge was on a tab nobody opened. So the screen goes to the charge as soon as
 * the car reports the plug, and returns to driving when the plug comes out, unless the driver
 * chose the charge screen themselves.
 */

/** What the car says about the charger. */
enum class PlugState { UNPLUGGED, PLUGGED, CHARGING }

/**
 * The plug state from the car's two flags; null when the car said nothing (no reading, a failed
 * poll), which must never be taken for the plug coming out.
 */
fun plugState(charging: Boolean?, pluggedIn: Boolean?): PlugState? = when {
    charging == null -> null
    charging -> PlugState.CHARGING
    pluggedIn == true -> PlugState.PLUGGED
    else -> PlugState.UNPLUGGED
}

enum class ChargeTabMove { STAY, OPEN_CHARGE, BACK_TO_DRIVE }

/**
 * What a change in the plug from [before] (the last state known, null before the first) to
 * [after] does to the screen. [openedByCharge] is whether the charge screen is up because a charge
 * put it there, rather than because the driver went to it. A [moving] car is never taken to the
 * charge screen: MG can still be quoting the charge as the car pulls away.
 *
 * Plugged in rather than charging, because MG reports the plug a minute before the current flows,
 * and that minute is often all there is before the car is locked.
 */
fun chargeTabMove(
    before: PlugState?,
    after: PlugState?,
    openedByCharge: Boolean,
    moving: Boolean = false
): ChargeTabMove {
    if (after == null) return ChargeTabMove.STAY
    val wasIn = before == PlugState.PLUGGED || before == PlugState.CHARGING
    val isIn = after == PlugState.PLUGGED || after == PlugState.CHARGING
    return when {
        isIn && !wasIn -> if (moving) ChargeTabMove.STAY else ChargeTabMove.OPEN_CHARGE
        wasIn && !isIn && openedByCharge -> ChargeTabMove.BACK_TO_DRIVE
        else -> ChargeTabMove.STAY
    }
}

/**
 * Whether the charge screen earns the live polling cadence: while a charger is plugged in, not
 * only once it is charging, so the start of the charge is caught within one poll rather than at
 * the next five-minute heartbeat.
 */
fun chargeWantsLivePolling(state: PlugState?): Boolean =
    state == PlugState.PLUGGED || state == PlugState.CHARGING

/**
 * The line the charge screen shows while there is no charge on disk to draw, so an empty screen is
 * never silent about why. Null with the MG link switched off: there is nothing it could know.
 */
fun chargeStatusLine(state: PlugState?, connected: Boolean?, checkedAt: Long?, zone: TimeZone): String? {
    val time = checkedAt?.let {
        SimpleDateFormat("HH:mm", Locale.US).apply { timeZone = zone }.format(Date(it))
    }
    if (connected == false) {
        return "CAN'T REACH MG · " + (time?.let { "LAST READING $it" } ?: "NO READING YET")
    }
    val checked = time?.let { " · CHECKED $it" } ?: ""
    return when (state) {
        PlugState.PLUGGED -> "PLUGGED IN · WAITING FOR THE CAR TO START CHARGING$checked"
        PlugState.CHARGING -> "CHARGING · OPENING THE LIVE VIEW$checked"
        PlugState.UNPLUGGED -> "NOT PLUGGED IN$checked"
        null -> null
    }
}
