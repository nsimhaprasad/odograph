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

    /** Where there is no room for the rows, out of the green the tip is under the battery. */
    @Test
    @Config(qualifiers = "w640dp-h360dp-land")
    fun `on a small window, out of the green the tip is under the dial`() {
        render(driving, 120f)

        compose.onNodeWithText(dial(driving, 120.0).tip!!).assertExists()
    }

    /** Asked for on 1 Nov 2026: in town, what the highway would leave, on this charge. */
    @Test
    fun `on the box, town, 80 and 100 on this charge sit under the battery`() {
        render(driving.copy(speedMps = 9f), 32f)
        val rows = planRows(60.0, 32.0, driving = true, curve = MgFixtures.SPEED_CURVE, capacityKwh = capacity)

        compose.onNodeWithText("ON THIS CHARGE").assertExists()
        rows.forEach {
            compose.onNodeWithText(it.label).assertExists()
            compose.onNodeWithText("${it.km.roundToInt()} km").assertExists()
        }
    }

    /** The rows say what the tip would, so where they show the tip does not. */
    @Test
    fun `on the box, the rows stand in for the tip`() {
        render(driving, 120f)

        compose.onAllNodesWithText(dial(driving, 120.0).tip!!).assertCountEquals(0)
        compose.onNodeWithText("At 100 km/h").assertExists()
    }

    @Test
    fun `a heavy day is named over the rows and taken off the dial`() {
        val heavy = driving.copy(todayRangeFactor = 0.9)
        render(heavy, 104f)

        compose.onNodeWithText("ON THIS CHARGE  ·  TODAY \u221210%").assertExists()
        compose.onNodeWithText("${(dial(driving, 104.0).km * 0.9).roundToInt()}").assertExists()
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
