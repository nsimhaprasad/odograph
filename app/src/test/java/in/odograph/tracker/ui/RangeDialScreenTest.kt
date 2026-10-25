package `in`.odograph.tracker.ui

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import `in`.odograph.tracker.core.MgFixtures
import `in`.odograph.tracker.record.TripRecorderService.LiveState
import `in`.odograph.tracker.ui.theme.Direction
import `in`.odograph.tracker.ui.theme.paletteFor
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.roundToInt

/** The range dial as the driving screen draws it, on the box's own window. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w1291dp-h726dp-land")
class RangeDialScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private val capacity = 52.9

    private val driving = LiveState(
        hasFix = true, speedMps = 29f, distanceM = 42_600.0, elapsedS = 2_280, movingS = 2_100,
        tripId = 1, batterySocPercent = 60.0, batteryCharging = false, batteryRangeKm = 183.0,
        mgBatteryRangeKm = 214.0, speedCurve = MgFixtures.SPEED_CURVE
    )

    private fun render(live: LiveState, kmh: Float) {
        compose.setContent { DriverScreen(live, kmh, Direction.ION, paletteFor(Direction.ION, night = true)) }
        compose.waitForIdle()
    }

    private fun dial(live: LiveState, kmh: Double) =
        rangeDial(live.batterySocPercent, kmh, live.tripId >= 0, live.speedCurve, capacity)!!

    @Test
    fun `on the open road the dial shows the range at this speed, against the best`() {
        render(driving, 104f)
        val d = dial(driving, 104.0)

        compose.onNodeWithText("KM AT THIS SPEED").assertExists()
        compose.onNodeWithText("${d.km.roundToInt()}").assertExists()
        compose.onNodeWithText("BEST ${d.bestKm.roundToInt()}").assertExists()
    }

    @Test
    fun `out of the green the tip is under the dial`() {
        render(driving, 120f)

        compose.onNodeWithText(dial(driving, 120.0).tip!!).assertExists()
    }

    @Test
    fun `parked, the dial reads the range`() {
        render(driving.copy(tripId = -1, speedMps = 0f), 0f)

        compose.onNodeWithText("KM RANGE").assertExists()
        compose.onAllNodesWithText("KM AT THIS SPEED").assertCountEquals(0)
    }

    /** Before a curve is learned the screen is exactly what it was: the plain number and its caption. */
    @Test
    fun `without a learned curve the plain range number stands`() {
        render(driving.copy(speedCurve = null), 104f)

        compose.onNodeWithText("183").assertExists()
        compose.onAllNodesWithText("KM AT THIS SPEED").assertCountEquals(0)
        compose.onAllNodesWithText("BEST", substring = true).assertCountEquals(0)
    }
}
