package `in`.odograph.tracker.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import `in`.odograph.tracker.core.LiveCharge
import `in`.odograph.tracker.ui.theme.Direction
import `in`.odograph.tracker.ui.theme.paletteFor
import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.TimeZone

/**
 * The live charge panel: what its words say, and that it fits every viewport the head unit or a
 * split screen can hand it. Built from the 18 Oct 2026 fast charge at 10:44.
 */
@RunWith(RobolectricTestRunner::class)
class LiveChargePanelTest {

    @get:Rule
    val compose = createComposeRule()

    private val ist = TimeZone.getTimeZone("Asia/Kolkata")
    private val plugIn = 1_792_299_375_000L   // 10:26:15
    private val asOf = 1_792_300_449_000L     // 10:44:09
    private val min = 60_000L

    private val view = LiveCharge.View(
        sessionId = 22, startedAt = plugIn, startSoc = 21.0, soc = 46.0, asOf = asOf, stale = false,
        powerKw = 52.9, voltage = 335.0, current = 157.9, peakKw = 53.4, averageKw = 44.3,
        fast = true, addedKwh = 13.23, endsAt = asOf + 52 * min, endFromCar = true, minutesLeft = 52,
        ratePerKwhInr = 25.0, rateEntered = false, costSoFarInr = 330.6, costAtFullInr = 1044.8,
        carRangeKm = 196.0, rangeKmPerHour = 338.6,
        points = listOf(
            LiveCharge.Point(plugIn + 126_000L, 21.0, 52.9),
            LiveCharge.Point(plugIn + 758_000L, 38.0, 52.6),
            LiveCharge.Point(asOf, 46.0, 52.9)
        ),
        gaps = listOf(LiveCharge.Gap(plugIn + 126_000L, plugIn + 758_000L))
    )

    // ---------------------------------------------------------------- the words

    @Test
    fun `durations read in minutes, then hours and minutes`() {
        assertThat(durationText(0)).isEqualTo("0 min")
        assertThat(durationText(52)).isEqualTo("52 min")
        assertThat(durationText(65)).isEqualTo("1 h 05 min")
    }

    @Test
    fun `the end is a clock time, and says when it is the app's own guess`() {
        assertThat(liveChargeEndText(view, ist)).isEqualTo("ends ≈ 11:36")
        assertThat(liveChargeLeftText(view)).isEqualTo("52 min left")
        assertThat(liveChargeLeftText(view.copy(endFromCar = false))).isEqualTo("52 min left · estimate")
    }

    @Test
    fun `with no end known it says so rather than guessing`() {
        val unknown = view.copy(endsAt = null, minutesLeft = null)
        assertThat(liveChargeEndText(unknown, ist)).isEqualTo("end not known yet")
        assertThat(liveChargeLeftText(unknown)).isEqualTo("—")
    }

    @Test
    fun `the speed caption names the kind and the volts and amps`() {
        assertThat(liveChargeSpeedCaption(view)).isEqualTo("FAST · 335 V × 158 A")
        assertThat(liveChargeSpeedCaption(view.copy(fast = false, voltage = null))).isEqualTo("SLOW")
    }

    /** After the box was off the figures are a snapshot, and the panel must not pass them off as now. */
    @Test
    fun `a stale reading carries its time`() {
        assertThat(liveChargeAsOfText(view, ist)).isNull()
        assertThat(liveChargeAsOfText(view.copy(stale = true), ist))
            .isEqualTo("as of 10:44 · waiting for the car")
    }

    // ---------------------------------------------------------------- the panel

    private fun render(v: LiveCharge.View = view) {
        compose.setContent {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val m = rememberMetrics(maxWidth, maxHeight)
                LiveChargePanel(
                    v, ist, paletteFor(Direction.ION, night = true), m,
                    onPrice = {}, onHistory = {}
                )
            }
        }
    }

    private fun assertFits() =
        LayoutAssertions.assertNothingOverflows(compose.onRoot().fetchSemanticsNode(), "this viewport")

    @Test
    @Config(qualifiers = "w1291dp-h726dp-land")
    fun `the panel shows the charge on the box's full screen`() {
        render()
        compose.onNodeWithText("46%").assertExists()
        compose.onNodeWithText("ends ≈ 11:36").assertExists()
        assertFits()
    }

    @Test
    @Config(qualifiers = "w960dp-h360dp-land")
    fun `the panel fits a wide short head unit`() { render(); assertFits() }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land")
    fun `the panel fits a common 1280x720 viewport`() { render(); assertFits() }

    @Test
    @Config(qualifiers = "w533dp-h300dp-land")
    fun `the panel fits a small 800x480 viewport`() { render(); assertFits() }

    @Test
    @Config(qualifiers = "w427dp-h240dp-land")
    fun `the panel survives an extremely small viewport`() {
        render(view.copy(stale = true, endsAt = null, minutesLeft = null, costAtFullInr = 99_999.0))
        assertFits()
    }
}
