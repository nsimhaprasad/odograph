package `in`.odograph.tracker.ui

import org.assertj.core.api.Assertions.assertThat
import org.junit.Test
import java.util.TimeZone

/**
 * The charge screen comes to the driver, rather than waiting to be found.
 *
 * 23 Oct 2026, 19:45: the box saw the slow charger start (63%, 2.4 kW) within a minute of the plug
 * going in, and opened the session. Nobody saw it. The box was showing the driving screen, the
 * charge was on a tab nobody opened, and two minutes later the car was locked and the box was off.
 */
class ChargeFocusTest {

    private val ist = TimeZone.getTimeZone("Asia/Kolkata")

    // 19:45 IST on 23 Oct 2026.
    private val at = 1_792_764_900_000L

    @Test
    fun `the plug state is read from the car's two flags`() {
        assertThat(plugState(charging = true, pluggedIn = true)).isEqualTo(PlugState.CHARGING)
        assertThat(plugState(charging = false, pluggedIn = true)).isEqualTo(PlugState.PLUGGED)
        assertThat(plugState(charging = false, pluggedIn = false)).isEqualTo(PlugState.UNPLUGGED)
        assertThat(plugState(charging = false, pluggedIn = null)).isEqualTo(PlugState.UNPLUGGED)
        assertThat(plugState(charging = null, pluggedIn = null)).isNull()
    }

    /** MG reports the plug a minute before the current: on 22 Sep it was 57 seconds. */
    @Test
    fun `plugging in opens the charge screen, before the charge has even started`() {
        assertThat(chargeTabMove(PlugState.UNPLUGGED, PlugState.PLUGGED, openedByCharge = false))
            .isEqualTo(ChargeTabMove.OPEN_CHARGE)
        assertThat(chargeTabMove(PlugState.UNPLUGGED, PlugState.CHARGING, openedByCharge = false))
            .isEqualTo(ChargeTabMove.OPEN_CHARGE)
    }

    /** Somebody got into a car that was already charging: the box wakes to the charge. */
    @Test
    fun `waking to a charge already under way opens the charge screen`() {
        assertThat(chargeTabMove(null, PlugState.CHARGING, openedByCharge = false))
            .isEqualTo(ChargeTabMove.OPEN_CHARGE)
    }

    /** Once it is open the driver may go elsewhere, and is not dragged back on every frame. */
    @Test
    fun `the charge going on as it was moves nothing`() {
        assertThat(chargeTabMove(PlugState.PLUGGED, PlugState.CHARGING, openedByCharge = true))
            .isEqualTo(ChargeTabMove.STAY)
        assertThat(chargeTabMove(PlugState.CHARGING, PlugState.CHARGING, openedByCharge = false))
            .isEqualTo(ChargeTabMove.STAY)
    }

    @Test
    fun `unplugging goes back to driving only if the charge was what opened the screen`() {
        assertThat(chargeTabMove(PlugState.CHARGING, PlugState.UNPLUGGED, openedByCharge = true))
            .isEqualTo(ChargeTabMove.BACK_TO_DRIVE)
        assertThat(chargeTabMove(PlugState.CHARGING, PlugState.UNPLUGGED, openedByCharge = false))
            .isEqualTo(ChargeTabMove.STAY)
    }

    /** A poll that failed says nothing about the plug, and must not read as it coming out. */
    @Test
    fun `a frame that says nothing moves nothing`() {
        assertThat(chargeTabMove(PlugState.CHARGING, null, openedByCharge = true)).isEqualTo(ChargeTabMove.STAY)
        assertThat(chargeTabMove(PlugState.UNPLUGGED, PlugState.UNPLUGGED, openedByCharge = false))
            .isEqualTo(ChargeTabMove.STAY)
    }

    /** MG can still be quoting the charge as the car pulls away; a moving car is not on a charger. */
    @Test
    fun `a moving car is never taken to the charge screen`() {
        assertThat(chargeTabMove(PlugState.UNPLUGGED, PlugState.CHARGING, openedByCharge = false, moving = true))
            .isEqualTo(ChargeTabMove.STAY)
    }

    @Test
    fun `the charge screen polls at the live cadence while the car is plugged in`() {
        assertThat(chargeWantsLivePolling(PlugState.PLUGGED)).isTrue()
        assertThat(chargeWantsLivePolling(PlugState.CHARGING)).isTrue()
        assertThat(chargeWantsLivePolling(PlugState.UNPLUGGED)).isFalse()
        assertThat(chargeWantsLivePolling(null)).isFalse()
    }

    @Test
    fun `plugged in but not yet charging says it is waiting for the car`() {
        assertThat(chargeStatusLine(PlugState.PLUGGED, connected = true, checkedAt = at, zone = ist))
            .isEqualTo("PLUGGED IN · WAITING FOR THE CAR TO START CHARGING · CHECKED 19:45")
    }

    @Test
    fun `charging before the session is on disk says the live view is coming`() {
        assertThat(chargeStatusLine(PlugState.CHARGING, connected = true, checkedAt = at, zone = ist))
            .isEqualTo("CHARGING · OPENING THE LIVE VIEW · CHECKED 19:45")
    }

    @Test
    fun `an empty charge screen says the car is not plugged in, and when it was asked`() {
        assertThat(chargeStatusLine(PlugState.UNPLUGGED, connected = true, checkedAt = at, zone = ist))
            .isEqualTo("NOT PLUGGED IN · CHECKED 19:45")
    }

    /** No internet, or MG signed the box out: the screen cannot know about a charge, and says so. */
    @Test
    fun `an empty charge screen says when MG cannot be reached`() {
        assertThat(chargeStatusLine(PlugState.UNPLUGGED, connected = false, checkedAt = at, zone = ist))
            .isEqualTo("CAN'T REACH MG · LAST READING 19:45")
        assertThat(chargeStatusLine(null, connected = false, checkedAt = null, zone = ist))
            .isEqualTo("CAN'T REACH MG · NO READING YET")
    }

    @Test
    fun `with the MG link switched off there is nothing to say`() {
        assertThat(chargeStatusLine(null, connected = null, checkedAt = null, zone = ist)).isNull()
    }
}
