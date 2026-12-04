package `in`.odograph.tracker.ui

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import `in`.odograph.tracker.core.DriveTrace
import `in`.odograph.tracker.core.MgFixtures
import `in`.odograph.tracker.core.SpeedRange
import `in`.odograph.tracker.record.TripRecorderService.LiveState
import `in`.odograph.tracker.ui.theme.Direction
import `in`.odograph.tracker.ui.theme.paletteFor
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The views that turn in the dial's place, on the box's own window. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w1291dp-h726dp-land")
class DriveViewsScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private val highway = LiveState(
        hasFix = true, speedMps = 28.9f, distanceM = 62_000.0, elapsedS = 2_400, movingS = 2_300,
        tripId = 1, batterySocPercent = 73.0, batteryCharging = false, speedCurve = MgFixtures.SPEED_CURVE,
        driveStretches = listOf(13.5, 15.2, 17.8, 18.6, 16.4, 19.9, 18.9, 17.2, 18.3, 19.1, 17.5)
            .map { SpeedRange.Stretch(100.0, 5.0, 5.0 * it / 100.0) },
        driveTrace = listOf(DriveTrace.Point(0.0, 94.0), DriveTrace.Point(30.0, 85.0), DriveTrace.Point(55.0, 73.0))
    )

    private fun render(live: LiveState) {
        compose.setContent { DriverScreen(live, 104f, Direction.AUDI, paletteFor(Direction.AUDI, night = true)) }
        compose.waitForIdle()
    }

    @Test
    fun `a tap moves the dial on to the usage, and then to the charge`() {
        render(highway)
        compose.onNodeWithText("KM AT THIS SPEED").assertExists()

        compose.onNodeWithTag(DRIVE_VIEWS_TAG).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("USING NOW  ·  PER 5 KM").assertExists()

        compose.onNodeWithTag(DRIVE_VIEWS_TAG).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("CHARGE ON THIS DRIVE").assertExists()
    }

    @Test
    fun `a swipe moves it on too`() {
        render(highway)

        compose.onNodeWithTag(DRIVE_VIEWS_TAG).performTouchInput { swipeLeft() }
        compose.waitForIdle()

        compose.onNodeWithText("USING NOW  ·  PER 5 KM").assertExists()
    }

    /** Until the drive has given them a line, the other views have nothing to show. */
    @Test
    fun `the first kilometres are the dial alone`() {
        render(highway.copy(driveStretches = emptyList(), driveTrace = emptyList()))

        compose.onAllNodesWithTag(DRIVE_VIEWS_TAG).assertCountEquals(0)
        compose.onNodeWithText("KM AT THIS SPEED").assertExists()
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land")
    fun `on a small window the dial stays alone`() {
        render(highway)

        compose.onAllNodesWithTag(DRIVE_VIEWS_TAG).assertCountEquals(0)
        compose.onAllNodesWithText("USING NOW  ·  PER 5 KM").assertCountEquals(0)
    }

    /** Each view, on each window roomy enough to turn: nothing outside the glass, nothing squeezed. */
    private fun everyViewFits(where: String) {
        render(highway)
        repeat(3) { i ->
            val root = compose.onRoot().fetchSemanticsNode()
            LayoutAssertions.assertNothingOverflows(root, "$where / view ${i + 1}")
            LayoutAssertions.assertNoTextIsSqueezedAway(root, "$where / view ${i + 1}")
            compose.onNodeWithTag(DRIVE_VIEWS_TAG).performClick()
            compose.waitForIdle()
        }
    }

    @Test
    fun `every view fits the box window`() = everyViewFits("box 1291x726")

    @Test
    @Config(qualifiers = "w720dp-h1280dp-port")
    fun `every view fits the car's portrait screen`() = everyViewFits("windsor 720x1280")
}
