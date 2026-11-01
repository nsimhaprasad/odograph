package `in`.odograph.tracker.ui

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithTag
import `in`.odograph.tracker.core.LiveCharge
import `in`.odograph.tracker.record.TripRecorderService
import `in`.odograph.tracker.ui.theme.Direction
import `in`.odograph.tracker.ui.theme.ThemeMode
import `in`.odograph.tracker.ui.theme.paletteFor
import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.TimeZone

/**
 * Renders the real composables to PNGs so the UI can be reviewed without a device.
 *
 * Robolectric stubs graphics by default, which is why a bounds-based layout check can pass while
 * the pixels are nonsense. NATIVE graphics mode swaps in a real Skia backend, so what comes out
 * here is the shipping Gauge.kt drawing, not an approximation of it.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreenshotTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val outDir = File("build/screenshots").apply { mkdirs() }

    private val live = TripRecorderService.LiveState(
        hasFix = true, speedMps = 24.6f, distanceM = 18_432.0,
        elapsedS = 1_484, maxSpeedMps = 31.9f, movingS = 1_219, tripId = 1
    )

    /**
     * Everything the drive screen can show, all at once: SOC, both range estimates, the odometer
     * with drift, this ride's energy and cost, and a climb. The sparse fixture
     * above leaves all of these null, so it renders perhaps a third of the shipping screen —
     * a screenshot of it cannot show a crowding or overflow problem in the stat rows.
     */
    private val liveFull = live.copy(
        batterySocPercent = 63.0,
        batteryCharging = false,
        telematicsConnected = true,
        batteryMileageKmPerKwh = 6.42,
        batteryRangeAtFullKm = 331.0,
        batteryRangeKm = 208.0,
        mgBatteryRangeKm = 214.0,
        tripEnergyKwh = 2.87,
        tripCostInr = 23.40,
        elevGainM = 184.0,
        elevLossM = 142.0,
        odoKm = 20_431.0,
        odoDriftKm = 1.8,
        speedLimitKmh = 80,
        townRangeAtFullKm = 367.0,
        highwayRangeAtFullKm = 338.0,
        speedCurve = `in`.odograph.tracker.core.MgFixtures.SPEED_CURVE
    )

    private val route = List(140) { i ->
        val t = i / 18.0
        (12.9716 + t * 0.010 + kotlin.math.sin(t * 2.1) * 0.004) to
            (77.5946 + t * 0.016 + kotlin.math.cos(t * 1.6) * 0.005)
    }

    /**
     * captureToImage() goes through PixelCopy, which needs a real window Robolectric does not
     * have. Drawing the decor view into a software canvas sidesteps that and still exercises the
     * genuine Compose draw path.
     */
    private fun shoot(name: String) {
        compose.waitForIdle()
        val view: View = compose.activity.window.decorView
        val metrics = compose.activity.resources.displayMetrics
        val w = metrics.widthPixels
        val h = metrics.heightPixels
        view.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        view.layout(0, 0, w, h)
        compose.waitForIdle()

        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))

        val f = File(outDir, "$name.png")
        f.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertThat(f.length()).`as`("$name.png should not be empty").isGreaterThan(1_000L)
        println("SHOT ${f.absolutePath} ${w}x$h ${f.length()}b")
    }

    /**
     * For a screen with a looping animation (the Horizon battery's ions): idle never arrives, so
     * waitForIdle would hang. The caller sets mainClock.autoAdvance = false before setContent; this
     * advances the clock a fixed amount — enough to settle the finite fill/colour animations and
     * catch the ions mid-rise — and draws that frame without ever waiting for idle.
     */
    private fun shootStill(name: String) {
        compose.mainClock.advanceTimeBy(1_200)
        val view: View = compose.activity.window.decorView
        val metrics = compose.activity.resources.displayMetrics
        val w = metrics.widthPixels
        val h = metrics.heightPixels
        view.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        view.layout(0, 0, w, h)
        compose.mainClock.advanceTimeBy(60)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        val f = File(outDir, "$name.png")
        f.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertThat(f.length()).`as`("$name.png should not be empty").isGreaterThan(1_000L)
        println("SHOT ${f.absolutePath} ${w}x$h ${f.length()}b")
    }

    /** The range dial on the box's own window: 60% charge, as the driver saw it mocked up. */
    private val dialDrive = liveFull.copy(batterySocPercent = 60.0, speedMps = 28.9f, mgBatteryRangeKm = 214.0)

    @Test
    @Config(qualifiers = "w1291dp-h726dp-land")
    fun `range dial at 104 km per hour`() {
        compose.setContent { DriverScreen(dialDrive, 104f, Direction.ION, paletteFor(Direction.ION, night = true)) }
        shoot("20-range-dial-104kmh")
    }

    @Test
    @Config(qualifiers = "w1291dp-h726dp-land")
    fun `range dial at 120 km per hour`() {
        compose.setContent { DriverScreen(dialDrive, 120f, Direction.ION, paletteFor(Direction.ION, night = true)) }
        shoot("21-range-dial-120kmh")
    }

    @Test
    @Config(qualifiers = "w1291dp-h726dp-land")
    fun `range dial parked`() {
        compose.setContent {
            DriverScreen(dialDrive.copy(tripId = -1, speedMps = 0f), 0f, Direction.ION, paletteFor(Direction.ION, night = true))
        }
        shoot("22-range-dial-parked")
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land")
    fun `driver ion night`() {
        compose.setContent {
            DriverScreen(live, 88.6f, Direction.ION, paletteFor(Direction.ION, night = true))
        }
        shoot("01-driver-ion-night")
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land")
    fun `driver chrono night`() {
        compose.setContent {
            DriverScreen(live, 88.6f, Direction.CHRONO, paletteFor(Direction.CHRONO, night = true))
        }
        shoot("02-driver-chrono-night")
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land")
    fun `driver vector night`() {
        compose.setContent {
            DriverScreen(live, 88.6f, Direction.VECTOR, paletteFor(Direction.VECTOR, night = true))
        }
        shoot("03-driver-vector-night")
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land")
    fun `driver audi night`() {
        compose.setContent {
            DriverScreen(live, 88.6f, Direction.AUDI, paletteFor(Direction.AUDI, night = true))
        }
        shoot("03b-driver-audi-night")
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land")
    fun `driver audi day`() {
        compose.setContent {
            DriverScreen(live, 88.6f, Direction.AUDI, paletteFor(Direction.AUDI, night = false))
        }
        shoot("04b-driver-audi-day")
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land")
    fun `driver audi overspeeding`() {
        compose.setContent {
            DriverScreen(
                live.copy(overLimit = true, speedLimitKmh = 80, speedMps = 29.4f),
                104f, Direction.AUDI, paletteFor(Direction.AUDI, night = true)
            )
        }
        shoot("05b-driver-audi-overspeed")
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land")
    fun `driver ion day`() {
        compose.setContent {
            DriverScreen(live, 88.6f, Direction.ION, paletteFor(Direction.ION, night = false))
        }
        shoot("04-driver-ion-day")
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land")
    fun `driver overspeeding`() {
        compose.setContent {
            DriverScreen(
                live.copy(overLimit = true, speedLimitKmh = 80, speedMps = 29.4f),
                104f, Direction.ION, paletteFor(Direction.ION, night = true)
            )
        }
        shoot("05-driver-overspeed")
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land")
    fun `driver acquiring gps`() {
        compose.setContent {
            DriverScreen(
                TripRecorderService.LiveState(hasFix = false),
                0f, Direction.ION, paletteFor(Direction.ION, night = true)
            )
        }
        shoot("06-driver-acquiring")
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land")
    fun `detailed with route`() {
        compose.setContent {
            DetailScreen(
                live = live, smoothedKmh = 88.6f, route = route, slowestKmMps = 3.4,
                showTiles = false,
                direction = Direction.ION, palette = paletteFor(Direction.ION, night = true)
            )
        }
        shoot("07-detailed-ion-night")
    }



    @Test
    @Config(qualifiers = "w640dp-h360dp-land")
    fun `detailed vector day`() {
        compose.setContent {
            DetailScreen(
                live = live, smoothedKmh = 88.6f, route = route, slowestKmMps = 3.4,
                showTiles = false,
                direction = Direction.VECTOR, palette = paletteFor(Direction.VECTOR, night = false)
            )
        }
        shoot("08-detailed-vector-day")
    }

    @Test
    @Config(qualifiers = "w533dp-h300dp-land")
    fun `driver on the small 800x480 viewport`() {
        compose.setContent {
            DriverScreen(live, 88.6f, Direction.ION, paletteFor(Direction.ION, night = true))
        }
        shoot("09-driver-small-800x480")
    }

    @Test
    @Config(qualifiers = "w960dp-h360dp-land")
    fun `driver on a wide short head unit`() {
        compose.setContent {
            DriverScreen(live, 88.6f, Direction.CHRONO, paletteFor(Direction.CHRONO, night = true))
        }
        shoot("10-driver-wide-1920x720")
    }

    // ---------- the full instrument: every optional stat present ----------

    /**
     * Every state an MG frame can put the car in, shot at the box's own window.
     *
     * One PNG per scenario, named after it, so the whole range — flat, critical, charging fast,
     * full and plugged in, a frame with no SOC, the link dropped — can be reviewed side by side
     * without a device. [DriverScenarioTest] asserts these same states do not break; this is for
     * looking at them.
     */
    @Test
    @Config(qualifiers = "w1291dp-h726dp-land")
    fun `every mg scenario on the box window`() {
        val scenarios = `in`.odograph.tracker.core.MgFixtures.SCENARIOS
        val state = androidx.compose.runtime.mutableStateOf(scenarios.first().live)
        compose.setContent {
            DriverScreen(
                state.value, mpsToKmh(state.value.speedMps),
                Direction.ION, paletteFor(Direction.ION, night = true)
            )
        }
        scenarios.forEachIndexed { i, scenario ->
            state.value = scenario.live
            compose.waitForIdle()
            shoot("mg-%02d-%s".format(i, scenario.name.replace(Regex("[^a-z0-9]+"), "-")))
        }
    }

    /** The car's own 15.6-inch portrait screen, which is where a projected session lands. */
    @Test
    @Config(qualifiers = "w720dp-h1280dp-port")
    fun `driver on the windsor portrait screen`() {
        compose.setContent {
            DriverScreen(liveFull, 88.6f, Direction.ION, paletteFor(Direction.ION, night = true))
        }
        shoot("30-windsor-portrait-720x1280")
    }

    @Test
    @Config(qualifiers = "w1080dp-h1920dp-port")
    fun `driver on the windsor portrait screen at mdpi`() {
        compose.setContent {
            DriverScreen(liveFull, 88.6f, Direction.ION, paletteFor(Direction.ION, night = true))
        }
        shoot("31-windsor-portrait-1080x1920")
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land")
    fun `driver fully populated balanced`() {
        compose.setContent {
            DriverScreen(liveFull, 88.6f, Direction.ION, paletteFor(Direction.ION, night = true))
        }
        shoot("11-driver-full-balanced")
    }

    @Test
    @Config(qualifiers = "w1291dp-h181dp-land")
    fun `driver fully populated wide band`() {
        compose.setContent {
            DriverScreen(liveFull, 88.6f, Direction.ION, paletteFor(Direction.ION, night = true))
        }
        shoot("12-driver-full-wide")
    }

    @Test
    @Config(qualifiers = "w645dp-h726dp")
    fun `driver fully populated tall`() {
        compose.setContent {
            DriverScreen(liveFull, 88.6f, Direction.ION, paletteFor(Direction.ION, night = true))
        }
        shoot("13-driver-full-tall")
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land")
    fun `driver fully populated day`() {
        compose.setContent {
            DriverScreen(
                liveFull.copy(batteryCharging = true, batterySocPercent = 22.0),
                88.6f, Direction.AUDI, paletteFor(Direction.AUDI, night = false)
            )
        }
        shoot("14-driver-full-day-charging")
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land")
    fun `routes screen`() {
        val ctx = androidx.test.core.app.ApplicationProvider
            .getApplicationContext<android.content.Context>()

        // Room refuses main-thread access, and the screen loads on Dispatchers.IO, so seeding
        // and waiting both have to happen off the test thread.
        val seeder = Thread {
            val dao = `in`.odograph.tracker.data.OdographDb.get(ctx).dao()
            val home = dao.insertPlace(
                `in`.odograph.tracker.data.PlaceEntity(
                    lat = 12.9716, lon = 77.5946, visits = 47, label = "Home"
                )
            )
            val office = dao.insertPlace(
                `in`.odograph.tracker.data.PlaceEntity(
                    lat = 12.9698, lon = 77.7500, visits = 44, label = "Office"
                )
            )
            val airport = dao.insertPlace(
                `in`.odograph.tracker.data.PlaceEntity(
                    lat = 13.1986, lon = 77.7066, visits = 6, autoName = "Devanahalli"
                )
            )
            fun seed(from: Long, to: Long, times: Int, metres: Double, seconds: Long) {
                repeat(times) { n ->
                    val startedAt = System.currentTimeMillis() - (n + 1) * 3_600_000L
                    val id = dao.startTrip(startedAt)
                    dao.finishTrip(
                        id, startedAt + seconds * 1000, metres, seconds,
                        (seconds * 0.82).toLong(), 27.5f, metres / seconds, 3.4,
                        0.0, 0.0
                    )
                    dao.setTripPlaces(id, from, to)
                }
            }
            // Stamp them inside the current calendar month so the default MONTH filter shows them.
            seed(home, office, 47, 18_432.0, 1_484)
            seed(office, home, 44, 19_010.0, 1_702)
            seed(home, airport, 6, 41_200.0, 2_940)
        }
        seeder.start()
        seeder.join()


        compose.setContent { RoutesScreen(paletteFor(Direction.ION, night = true)) }
        repeat(40) {
            compose.waitForIdle()
            Thread.sleep(25)
        }
        shoot("12-routes")
    }

    /** Layout A on the face the driver uses, as approved on 1 Nov 2026: in town at 94%. */
    private val audiTown = liveFull.copy(
        batterySocPercent = 94.0, speedMps = 9.7f, distanceM = 6_400.0, elapsedS = 1_100, movingS = 900,
        maxSpeedMps = 16.1f, speedLimitKmh = 50, tripEnergyKwh = 0.93, tripCostInr = 7.4,
        batteryMileageKmPerKwh = 6.9, odoKm = 21_212.0, odoDriftKm = 0.3, mgBatteryRangeKm = 301.0,
        exteriorTempC = 28, batterySohPercent = 98.3
    )

    private fun audi(live: TripRecorderService.LiveState, kmh: Float, name: String, night: Boolean = true) {
        compose.setContent { DriverScreen(live, kmh, Direction.AUDI, paletteFor(Direction.AUDI, night)) }
        shoot(name)
    }

    @Test
    @Config(qualifiers = "w1291dp-h726dp-land")
    fun `audi grid in town`() = audi(audiTown, 35f, "60-audi-grid-town")

    @Test
    @Config(qualifiers = "w1291dp-h726dp-land")
    fun `audi grid at 101`() = audi(audiTown.copy(speedMps = 28f, maxSpeedMps = 29f, speedLimitKmh = 100), 101f, "61-audi-grid-101")

    @Test
    @Config(qualifiers = "w1291dp-h726dp-land")
    fun `audi grid charging`() =
        audi(audiTown.copy(tripId = -1, speedMps = 0f, batterySocPercent = 62.0, batteryCharging = true), 0f, "62-audi-grid-charging")

    @Test
    @Config(qualifiers = "w1291dp-h726dp-land")
    fun `audi grid on a heavy day`() = audi(audiTown.copy(todayRangeFactor = 0.9), 35f, "63-audi-grid-heavy-day")

    @Test
    @Config(qualifiers = "w1291dp-h726dp-land")
    fun `audi grid by day`() = audi(audiTown, 35f, "64-audi-grid-day", night = false)

    @Test
    @Config(qualifiers = "w640dp-h360dp-land")
    fun `audi grid on a 1280x720 head unit`() = audi(audiTown, 35f, "65-audi-grid-640x360")

    @Test
    @Config(qualifiers = "w645dp-h726dp")
    fun `audi grid in the vertical split`() = audi(audiTown, 35f, "66-audi-grid-vertical")

    /** 62 km into a highway drive, for the views that turn in the dial's place. */
    private val audiHighway = audiTown.copy(
        speedMps = 28.9f, batterySocPercent = 73.0, distanceM = 62_000.0, maxSpeedMps = 30f, speedLimitKmh = 100,
        driveStretches = listOf(13.5, 14.6, 15.2, 17.8, 18.6, 16.4, 19.9, 18.9, 17.2, 18.3, 19.1, 17.5)
            .map { `in`.odograph.tracker.core.SpeedRange.Stretch(100.0, 5.0, 5.0 * it / 100.0) },
        driveTrace = listOf(94.0, 92.0, 90.0, 88.0, 85.0, 83.0, 80.0, 78.0, 75.0, 73.0).mapIndexed { i, soc ->
            `in`.odograph.tracker.core.DriveTrace.Point(i * 62.0 / 9, soc)
        }
    )

    private fun audiView(taps: Int, name: String) {
        compose.setContent { DriverScreen(audiHighway, 104f, Direction.AUDI, paletteFor(Direction.AUDI, true)) }
        repeat(taps) {
            compose.onNodeWithTag(DRIVE_VIEWS_TAG).performClick()
            compose.waitForIdle()
        }
        shoot(name)
    }

    @Test
    @Config(qualifiers = "w1291dp-h726dp-land")
    fun `audi view one, the dial with its dots`() = audiView(0, "68-audi-view-dial")

    @Test
    @Config(qualifiers = "w1291dp-h726dp-land")
    fun `audi view two, the usage`() = audiView(1, "69-audi-view-usage")

    @Test
    @Config(qualifiers = "w1291dp-h726dp-land")
    fun `audi view three, the charge`() = audiView(2, "70-audi-view-charge")

    @Test
    @Config(qualifiers = "w1291dp-h726dp-land")
    fun `audi grid low charge`() = audi(audiTown.copy(batterySocPercent = 18.0), 35f, "67-audi-grid-low")

    // The box is 1920x1080 at 238 dpi, so its full window is 1291 x 726 dp and its split-screen
    // divider can put Odograph in anything down to a quarter of that height.
    @Test
    @Config(qualifiers = "w1291dp-h726dp-land")
    fun `box full window`() {
        compose.setContent {
            DriverScreen(live, 88.6f, Direction.AUDI, paletteFor(Direction.AUDI, night = true))
        }
        shoot("20-box-full-1291x726")
    }

    @Test
    @Config(qualifiers = "w1291dp-h363dp-land")
    fun `box split half height`() {
        compose.setContent {
            DriverScreen(live, 88.6f, Direction.ION, paletteFor(Direction.ION, night = true))
        }
        shoot("21-box-split-half")
    }

    @Test
    @Config(qualifiers = "w1291dp-h242dp-land")
    fun `box split third height`() {
        compose.setContent {
            DriverScreen(live, 88.6f, Direction.ION, paletteFor(Direction.ION, night = true))
        }
        shoot("22-box-split-third")
    }

    @Test
    @Config(qualifiers = "w1291dp-h181dp-land")
    fun `box split quarter height`() {
        compose.setContent {
            DriverScreen(live, 88.6f, Direction.ION, paletteFor(Direction.ION, night = true))
        }
        shoot("23-box-split-quarter")
    }

    @Test
    @Config(qualifiers = "w645dp-h726dp")
    fun `box split vertical`() {
        compose.setContent {
            DriverScreen(live, 88.6f, Direction.ION, paletteFor(Direction.ION, night = true))
        }
        shoot("24-box-split-vertical")
    }

    @Test
    @Config(qualifiers = "w1291dp-h242dp-land")
    fun `box split third detailed`() {
        compose.setContent {
            DetailScreen(
                live = live, smoothedKmh = 88.6f, route = route, slowestKmMps = 3.4,
                showTiles = false, direction = Direction.ION,
                palette = paletteFor(Direction.ION, night = true)
            )
        }
        shoot("25-box-split-third-detailed")
    }

    @Test
    @Config(qualifiers = "w1291dp-h726dp-land")
    fun `detailed full window`() {
        compose.setContent {
            DetailScreen(
                live = live, smoothedKmh = 88.6f, route = route, slowestKmMps = 3.4,
                showTiles = false, direction = Direction.ION,
                palette = paletteFor(Direction.ION, night = true)
            )
        }
        shoot("26-detailed-full")
    }

    @Test
    @Config(qualifiers = "w1291dp-h181dp-land")
    fun `detailed split quarter`() {
        compose.setContent {
            DetailScreen(
                live = live, smoothedKmh = 88.6f, route = route, slowestKmMps = 3.4,
                showTiles = false, direction = Direction.ION,
                palette = paletteFor(Direction.ION, night = true)
            )
        }
        shoot("27-detailed-split-quarter")
    }

    @Test
    @Config(qualifiers = "w645dp-h726dp")
    fun `detailed split vertical`() {
        compose.setContent {
            DetailScreen(
                live = live, smoothedKmh = 88.6f, route = route, slowestKmMps = 3.4,
                showTiles = false, direction = Direction.ION,
                palette = paletteFor(Direction.ION, night = true)
            )
        }
        shoot("28-detailed-split-vertical")
    }

    @Test
    @Config(qualifiers = "w1291dp-h726dp-land")
    fun `trips screen with trace`() {
        val ctx = androidx.test.core.app.ApplicationProvider
            .getApplicationContext<android.content.Context>()
        val seeder = Thread {
            val dao = `in`.odograph.tracker.data.OdographDb.get(ctx).dao()
            val id = dao.startTrip(1_700_000_000_000L)
            route.forEachIndexed { i, (lat, lon) ->
                dao.appendPoint(
                    `in`.odograph.tracker.data.PointEntity(
                        tripId = id, t = 1_700_000_000_000L + i * 1000L,
                        lat = lat, lon = lon, speedMps = 20f,
                        bearingDeg = null, altitudeM = null, accuracyM = 5f,
                        interpolated = false
                    )
                )
            }
            dao.finishTrip(id, 1_700_000_000_000L + route.size * 1000L, 18_432.0, 1_484, 1_219, 27.5f, 12.4, 3.4, 0.0, 0.0)
        }
        seeder.start()
        seeder.join()

        compose.setContent { TripListScreen(showTiles = false, paletteFor(Direction.ION, night = true)) }
        repeat(40) {
            compose.waitForIdle()
            Thread.sleep(25)
        }
        shoot("13-trips-trace")
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land")
    fun `setup screen`() {
        compose.setContent {
            SetupScreen(
                direction = Direction.ION, themeMode = ThemeMode.AUTO, showTiles = true,
                telematics = true,
                palette = paletteFor(Direction.ION, night = true),
                onDirection = {}, onThemeMode = {}, onTiles = {}, onTelematics = {}
            )
        }
        shoot("11-setup")
    }

    // ----------------------------------------------------- Horizon: the linear face

    @Test
    @Config(qualifiers = "w1291dp-h726dp-land")
    fun `drive mode dialog`() {
        val pal = paletteFor(Direction.HORIZON, night = true)
        compose.setContent {
            BoxWithConstraints(Modifier.fillMaxSize().background(pal.ground)) {
                val m = rememberMetrics(maxWidth, maxHeight)
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    DriveModeDialog(
                        current = null, lastMode = "ECO+", palette = pal, m = m,
                        onPick = {}, onSnooze = {}, onDontAsk = {}
                    )
                }
            }
        }
        shoot("46-drive-mode-dialog")
    }

    @Test
    @Config(qualifiers = "w1291dp-h726dp-land")
    fun `horizon box night`() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            DriverScreen(liveFull.copy(batterySohPercent = 98.3, exteriorTempC = 28), 88.6f, Direction.HORIZON, paletteFor(Direction.HORIZON, night = true))
        }
        shootStill("40-horizon-box-night")
    }

    @Test
    @Config(qualifiers = "w1291dp-h726dp-land")
    fun `horizon box day`() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            DriverScreen(liveFull.copy(batterySohPercent = 98.3, exteriorTempC = 28), 88.6f, Direction.HORIZON, paletteFor(Direction.HORIZON, night = false))
        }
        shootStill("41-horizon-box-day")
    }

    @Test
    @Config(qualifiers = "w1291dp-h726dp-land")
    fun `horizon low charge`() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            DriverScreen(
                liveFull.copy(batterySocPercent = 19.0, batteryRangeKm = 41.0, mgBatteryRangeKm = 44.0, batterySohPercent = 98.3, exteriorTempC = 28),
                108.4f, Direction.HORIZON, paletteFor(Direction.HORIZON, night = true)
            )
        }
        shootStill("42-horizon-low")
    }

    @Test
    @Config(qualifiers = "w1291dp-h726dp-land")
    fun `horizon charging`() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            DriverScreen(
                liveFull.copy(batteryCharging = true, batterySocPercent = 71.0, batteryRangeKm = 320.0, speedMps = 0f, batterySohPercent = 98.3, exteriorTempC = 28),
                0f, Direction.HORIZON, paletteFor(Direction.HORIZON, night = true)
            )
        }
        shootStill("43-horizon-charging")
    }

    @Test
    @Config(qualifiers = "w645dp-h726dp")
    fun `horizon split vertical`() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            DriverScreen(liveFull.copy(batterySohPercent = 98.3, exteriorTempC = 28), 72f, Direction.HORIZON, paletteFor(Direction.HORIZON, night = true))
        }
        shootStill("44-horizon-split-vertical")
    }

    @Test
    @Config(qualifiers = "w1291dp-h242dp-land")
    fun `horizon band`() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            DriverScreen(liveFull.copy(batterySohPercent = 98.3, exteriorTempC = 28), 88.6f, Direction.HORIZON, paletteFor(Direction.HORIZON, night = true))
        }
        shootStill("45-horizon-band")
    }

    /** The 18 Oct 2026 fast charge at 10:44, after a stretch the box was off for, on the box's own screen. */
    @Test
    @Config(qualifiers = "w1291dp-h726dp-land")
    fun `live charge panel on the box`() {
        val plugIn = 1_792_299_375_000L
        val asOf = 1_792_300_449_000L
        val v = LiveCharge.View(
            sessionId = 22, startedAt = plugIn, startSoc = 21.0, soc = 46.0, asOf = asOf, stale = false,
            powerKw = 52.9, voltage = 335.0, current = 157.9, peakKw = 53.4, averageKw = 44.3,
            fast = true, addedKwh = 13.23, endsAt = asOf + 52 * 60_000L, endFromCar = true, minutesLeft = 52,
            ratePerKwhInr = 25.0, rateEntered = false, costSoFarInr = 330.6, costAtFullInr = 1044.8,
            carRangeKm = 196.0, rangeKmPerHour = 338.6,
            points = listOf(
                LiveCharge.Point(plugIn + 126_000L, 21.0, 52.9),
                LiveCharge.Point(plugIn + 758_000L, 38.0, 52.6),
                LiveCharge.Point(asOf, 46.0, 52.9)
            ),
            gaps = listOf(LiveCharge.Gap(plugIn + 126_000L, plugIn + 758_000L))
        )
        val palette = paletteFor(Direction.ION, night = true)
        compose.setContent {
            BoxWithConstraints(Modifier.fillMaxSize().background(palette.ground)) {
                val m = rememberMetrics(maxWidth, maxHeight)
                LiveChargePanel(v, TimeZone.getTimeZone("Asia/Kolkata"), palette, m, onPrice = {}, onHistory = {})
            }
        }
        shoot("50-live-charge")
    }
}
