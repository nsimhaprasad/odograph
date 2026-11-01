package `in`.odograph.tracker.ui

import `in`.odograph.tracker.core.DriveTrace
import `in`.odograph.tracker.core.SpeedRange
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.Test

/**
 * The views that turn in the dial's place, and the battery's ions, decided without Compose.
 *
 * Asked for on 1 Nov 2026: three views behind dots that change by themselves, which the driver
 * can also move on; one of them a line of how fast the battery is going, and ions that move as
 * fast as the battery is being used.
 */
class DriveViewsTest {

    /** Town at 13 kWh/100 km, open road at 15 near 80 and 18 near 105. */
    private val curve = SpeedRange.learn(
        List(40) { SpeedRange.Stretch(28.0, 5.0, 0.65) } +
            List(40) { SpeedRange.Stretch(80.0, 5.0, 0.75) } +
            List(40) { SpeedRange.Stretch(105.0, 5.0, 0.90) }
    )!!

    private fun stretch(kmh: Double, kwhPer100: Double, km: Double = 5.0) =
        SpeedRange.Stretch(kmh, km, km * kwhPer100 / 100.0)

    // ---------------------------------------------------------------- how fast the battery is going

    @Test
    fun `one stretch is not yet a line`() {
        assertThat(usageView(listOf(stretch(100.0, 18.0)), curve)).isNull()
        assertThat(usageView(listOf(stretch(100.0, 18.0), stretch(100.0, 18.0)), curve = null)).isNull()
    }

    @Test
    fun `each point is where a stretch ended, what it cost, and what that speed usually costs`() {
        val v = usageView(listOf(stretch(30.0, 13.0), stretch(105.0, 20.0, km = 4.0)), curve)!!

        assertThat(v.points.map { it.atKm }).containsExactly(5.0, 9.0)
        assertThat(v.points[1].kwhPer100Km).isCloseTo(20.0, within(1e-9))
        assertThat(v.points[1].usualKwhPer100Km).isCloseTo(curve.kwhPer100KmAt(105.0), within(1e-9))
    }

    /** One stretch is one hill; the last fifteen kilometres are what the driver is doing now. */
    @Test
    fun `now is the last three stretches together, against what they usually cost`() {
        val v = usageView(
            listOf(stretch(30.0, 13.0), stretch(105.0, 17.0), stretch(105.0, 19.0), stretch(105.0, 21.0)), curve
        )!!

        assertThat(v.nowKwhPer100Km).isCloseTo(19.0, within(1e-9))
        assertThat(v.vsUsualPct).isEqualTo(Math.round((19.0 / curve.kwhPer100KmAt(105.0) - 1) * 100).toInt())
    }

    // ---------------------------------------------------------------- charge on this drive

    private val trace = listOf(DriveTrace.Point(0.0, 94.0), DriveTrace.Point(30.0, 85.0), DriveTrace.Point(62.0, 73.0))

    @Test
    fun `where the charge reaches ten percent, at the speed being driven`() {
        val v = chargeView(trace, socNow = 73.0, rangeHereKm = 214.0)!!

        assertThat(v.nowKm).isEqualTo(62.0)
        assertThat(v.kmToReserve).isCloseTo(214.0 * (73.0 - 10.0) / 73.0, within(1e-9))
        assertThat(v.reserveAtKm).isCloseTo(62.0 + v.kmToReserve, within(1e-9))
    }

    @Test
    fun `with too little of the drive, or already in the reserve, there is no charge view`() {
        assertThat(chargeView(trace.take(1), socNow = 73.0, rangeHereKm = 214.0)).isNull()
        assertThat(chargeView(trace, socNow = 9.0, rangeHereKm = 30.0)).isNull()
        assertThat(chargeView(trace, socNow = null, rangeHereKm = 214.0)).isNull()
        assertThat(chargeView(trace, socNow = 73.0, rangeHereKm = null)).isNull()
    }

    // ---------------------------------------------------------------- which views turn

    @Test
    fun `the dial always, the others once they have something to show`() {
        val usage = usageView(listOf(stretch(100.0, 18.0), stretch(100.0, 18.0)), curve)
        val charge = chargeView(trace, 73.0, 214.0)

        assertThat(driveViews(null, null)).containsExactly(DriveView.DIAL)
        assertThat(driveViews(usage, null)).containsExactly(DriveView.DIAL, DriveView.USAGE)
        assertThat(driveViews(usage, charge)).containsExactly(DriveView.DIAL, DriveView.USAGE, DriveView.CHARGE)
    }

    // ---------------------------------------------------------------- the ions

    @Test
    fun `driving, the battery gives what the speed costs`() {
        val kw = batteryFlowKw(100.0, driving = true, curve = curve, charging = false, chargingPowerKw = null)

        assertThat(kw).isCloseTo(curve.kwhPer100KmAt(100.0) * 100.0 / 100.0, within(1e-9))
    }

    @Test
    fun `a heavy day draws more for the same speed`() {
        val usual = batteryFlowKw(100.0, driving = true, curve = curve, charging = false, chargingPowerKw = null)
        val heavy = batteryFlowKw(100.0, true, curve, false, null, todayFactor = 0.9)

        assertThat(heavy).isGreaterThan(usual)
    }

    @Test
    fun `parked, nothing flows`() {
        assertThat(batteryFlowKw(0.0, driving = false, curve = curve, charging = false, chargingPowerKw = null)).isEqualTo(0.0)
    }

    @Test
    fun `charging, the flow runs the other way at the charger's power`() {
        assertThat(batteryFlowKw(0.0, false, curve, charging = true, chargingPowerKw = 28.6)).isEqualTo(-28.6)
    }

    @Test
    fun `the ions go faster as more flows, and the other way while charging`() {
        assertThat(ionPace(18.0)).isGreaterThan(ionPace(4.0))
        assertThat(ionPace(4.0)).isGreaterThan(ionPace(0.0))
        assertThat(ionPace(-28.0)).isLessThan(0f)
        assertThat(ionPace(-50.0)).isLessThan(ionPace(-7.0))
    }

    /** Never quite still, and never a blur. */
    @Test
    fun `the pace has a floor and a ceiling`() {
        assertThat(ionPace(0.0)).isEqualTo(ION_PACE_MIN)
        assertThat(ionPace(500.0)).isEqualTo(ION_PACE_MAX)
        assertThat(ionPace(-500.0)).isEqualTo(-ION_PACE_MAX)
    }
}
