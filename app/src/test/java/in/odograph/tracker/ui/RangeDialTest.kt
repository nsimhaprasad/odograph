package `in`.odograph.tracker.ui

import `in`.odograph.tracker.core.SpeedRange
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.Test
import kotlin.math.roundToInt

/**
 * The range dial on the driving screen: one number, for the speed being driven, on a scale whose
 * far end is the best this charge could do. Approved by the driver on 25 Oct 2026 (option C).
 */
class RangeDialTest {

    private val capacity = 52.9

    /** Town at 13 kWh/100 km, open road at 15 near 80 and 18 near 105. */
    private val curve = SpeedRange.learn(
        List(40) { SpeedRange.Stretch(28.0, 5.0, 0.65) } +
            List(40) { SpeedRange.Stretch(80.0, 5.0, 0.75) } +
            List(40) { SpeedRange.Stretch(105.0, 5.0, 0.90) }
    )!!

    private fun km(kwhPer100: Double, soc: Double = 60.0) = capacity * soc / 100.0 / kwhPer100 * 100.0

    @Test
    fun `with no speed curve or no charge reading there is no dial`() {
        assertThat(rangeDial(60.0, 90.0, driving = true, curve = null, capacityKwh = capacity)).isNull()
        assertThat(rangeDial(null, 90.0, driving = true, curve = curve, capacityKwh = capacity)).isNull()
    }

    @Test
    fun `parked, the dial reads the range in town`() {
        val d = rangeDial(60.0, 0.0, driving = false, curve = curve, capacityKwh = capacity)!!

        assertThat(d.label).isEqualTo("KM RANGE")
        assertThat(d.km).isCloseTo(km(curve.townKwhPer100Km), within(0.01))
        assertThat(d.tip).isNull()
    }

    /** At a signal the speed is zero, and the range is not. */
    @Test
    fun `stopped at a signal mid-drive, the needle rests on the town figure`() {
        val d = rangeDial(60.0, 0.0, driving = true, curve = curve, capacityKwh = capacity)!!

        assertThat(d.label).isEqualTo("KM IN TOWN")
        assertThat(d.km).isCloseTo(km(curve.townKwhPer100Km), within(0.01)).isGreaterThan(0.0)
    }

    @Test
    fun `on the open road the dial reads the range at the speed being driven`() {
        val d = rangeDial(60.0, 104.0, driving = true, curve = curve, capacityKwh = capacity)!!

        assertThat(d.label).isEqualTo("KM AT THIS SPEED")
        assertThat(d.km).isCloseTo(km(curve.kwhPer100KmAt(104.0)), within(0.01))
    }

    @Test
    fun `the far end of the dial is the best this charge could do`() {
        val d = rangeDial(60.0, 104.0, driving = true, curve = curve, capacityKwh = capacity)!!

        assertThat(d.bestKm).isCloseTo(km(curve.bestKwhPer100Km), within(0.01))
        assertThat(d.share).isCloseTo(d.km / d.bestKm, within(1e-9))
    }

    @Test
    fun `the zone is how much of the best is being got`() {
        assertThat(dialZone(1.0)).isEqualTo(DialZone.GOOD)
        assertThat(dialZone(0.90)).isEqualTo(DialZone.GOOD)
        assertThat(dialZone(0.89)).isEqualTo(DialZone.CAUTION)
        assertThat(dialZone(0.75)).isEqualTo(DialZone.CAUTION)
        assertThat(dialZone(0.74)).isEqualTo(DialZone.POOR)
    }

    /** The one line of advice: what twenty km/h less would give back, in kilometres. */
    @Test
    fun `out of the green, a tip says what slowing down would give back`() {
        val d = rangeDial(60.0, 120.0, driving = true, curve = curve, capacityKwh = capacity)!!
        val gain = (km(curve.kwhPer100KmAt(100.0)) - km(curve.kwhPer100KmAt(120.0))).roundToInt()

        assertThat(d.zone).isNotEqualTo(DialZone.GOOD)
        assertThat(d.tip).isEqualTo("At 100 km/h: +$gain km")
    }

    @Test
    fun `the slower speed is twenty below the speed to the nearest ten, never under fifty`() {
        assertThat(tipSpeedKmh(104.0)).isEqualTo(80)
        assertThat(tipSpeedKmh(120.0)).isEqualTo(100)
        assertThat(tipSpeedKmh(66.0)).isEqualTo(50)
        assertThat(tipSpeedKmh(61.0)).isEqualTo(50)
    }

    @Test
    fun `in the green there is no tip`() {
        val d = rangeDial(60.0, 30.0, driving = true, curve = curve, capacityKwh = capacity)!!

        assertThat(d.zone).isEqualTo(DialZone.GOOD)
        assertThat(d.tip).isNull()
    }

    /** A tip worth less than ten kilometres is not worth a driver's glance. */
    @Test
    fun `a tip that would give back too little is not shown`() {
        val flat = SpeedRange.learn(
            List(40) { SpeedRange.Stretch(28.0, 5.0, 0.50) } +
                List(40) { SpeedRange.Stretch(80.0, 5.0, 0.75) } +
                List(40) { SpeedRange.Stretch(100.0, 5.0, 0.76) }
        )!!

        val d = rangeDial(60.0, 100.0, driving = true, curve = flat, capacityKwh = capacity)!!

        assertThat(d.zone).isNotEqualTo(DialZone.GOOD)
        assertThat(d.tip).isNull()
    }

    // ---------------------------------------------------------------- today

    /** A heavy day takes the same share off every speed, so the needle stays where it was. */
    @Test
    fun `a heavy day brings the whole dial down`() {
        val usual = rangeDial(60.0, 104.0, driving = true, curve = curve, capacityKwh = capacity)!!
        val heavy = rangeDial(60.0, 104.0, driving = true, curve = curve, capacityKwh = capacity, todayFactor = 0.9)!!

        assertThat(heavy.km).isCloseTo(usual.km * 0.9, within(1e-9))
        assertThat(heavy.bestKm).isCloseTo(usual.bestKm * 0.9, within(1e-9))
        assertThat(heavy.share).isCloseTo(usual.share, within(1e-9))
    }

    @Test
    fun `today is named only when it moves the range noticeably`() {
        assertThat(todayNote(1.0)).isNull()
        assertThat(todayNote(0.98)).isNull()
        assertThat(todayNote(0.92)).isEqualTo("TODAY \u22128%")
        assertThat(todayNote(1.06)).isEqualTo("TODAY +6%")
    }

    // ---------------------------------------------------------------- on this charge

    /**
     * Asked for on 1 Nov 2026: in town, what taking the highway now would leave, at the two
     * speeds the highway is driven at.
     */
    @Test
    fun `on this charge, town and the two highway speeds`() {
        val rows = planRows(60.0, 30.0, driving = true, curve = curve, capacityKwh = capacity)

        assertThat(rows.map { it.label }).containsExactly("Town", "At 80 km/h", "At 100 km/h")
        assertThat(rows[0].km).isCloseTo(km(curve.townKwhPer100Km), within(0.01))
        assertThat(rows[1].km).isCloseTo(km(curve.kwhPer100KmAt(80.0)), within(0.01))
        assertThat(rows[2].km).isCloseTo(km(curve.kwhPer100KmAt(100.0)), within(0.01))
    }

    @Test
    fun `the row nearest the speed being driven is the one lit`() {
        fun lit(kmh: Double, driving: Boolean = true) =
            planRows(60.0, kmh, driving, curve, capacity).single { it.current }.label

        assertThat(lit(0.0, driving = false)).isEqualTo("Town")
        assertThat(lit(35.0)).isEqualTo("Town")
        assertThat(lit(78.0)).isEqualTo("At 80 km/h")
        assertThat(lit(104.0)).isEqualTo("At 100 km/h")
    }

    @Test
    fun `today moves the rows as it moves the dial`() {
        val usual = planRows(60.0, 30.0, driving = true, curve = curve, capacityKwh = capacity)
        val heavy = planRows(60.0, 30.0, driving = true, curve = curve, capacityKwh = capacity, todayFactor = 0.9)

        heavy.zip(usual).forEach { (h, u) -> assertThat(h.km).isCloseTo(u.km * 0.9, within(1e-9)) }
    }

    @Test
    fun `with no curve or no charge reading there are no rows`() {
        assertThat(planRows(60.0, 30.0, driving = true, curve = null, capacityKwh = capacity)).isEmpty()
        assertThat(planRows(null, 30.0, driving = true, curve = curve, capacityKwh = capacity)).isEmpty()
    }
}
