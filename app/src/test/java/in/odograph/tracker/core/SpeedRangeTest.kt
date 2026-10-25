package `in`.odograph.tracker.core

import `in`.odograph.tracker.data.BatteryEntity
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.Test

/**
 * Range by the speed it is driven at, rather than by whatever the last ten drives happened to be.
 *
 * On 23 Oct 2026 the screen said 399 km at full after a week of commuting, and the car ran out
 * near 320 on the highway; after a highway weekend the same screen undersold the Monday commute.
 * The last ten drives are a mix, and the mix changes every weekend. What does not change is what
 * this car costs at a given speed, so that is what is learned.
 */
class SpeedRangeTest {

    private val minute = 60_000L

    /**
     * A drive's frames, one a minute: [kmPerMin] each minute at [kwhPer100] kWh/100 km, starting
     * at [odo] and [used] on the car's own counters.
     */
    private fun drive(
        trip: Long,
        minutes: Int,
        kmh: Double,
        kwhPer100: Double,
        start: Long = trip * 1_000 * minute,
        odo: Double = 1_000.0,
        used: Double = 0.0
    ): List<BatteryEntity> = (0..minutes).map { k ->
        val km = kmh / 60.0 * k
        BatteryEntity(
            tripId = trip, t = start + k * minute, socPercent = 80.0, charging = false,
            odometerKm = odo + km, powerUsageSinceLastChargeKwh = used + km * kwhPer100 / 100.0
        )
    }

    @Test
    fun `a drive is cut into stretches of about five kilometres`() {
        val s = SpeedRange.stretches(drive(trip = 1, minutes = 15, kmh = 60.0, kwhPer100 = 15.0))

        assertThat(s).hasSize(3)
        s.forEach {
            assertThat(it.km).isCloseTo(5.0, within(0.01))
            assertThat(it.speedKmh).isCloseTo(60.0, within(0.01))
            assertThat(it.kwh).isCloseTo(0.75, within(0.001))
        }
    }

    /** The box was off, or MG did not answer: nothing is known about what happened in between. */
    @Test
    fun `a gap in the frames ends a stretch rather than spanning it`() {
        val before = drive(trip = 1, minutes = 3, kmh = 60.0, kwhPer100 = 15.0)
        val after = drive(
            trip = 1, minutes = 6, kmh = 60.0, kwhPer100 = 15.0,
            start = before.last().t + 20 * minute, odo = before.last().odometerKm!! + 2.0,
            used = before.last().powerUsageSinceLastChargeKwh!! + 0.3
        )

        val s = SpeedRange.stretches(before + after)

        assertThat(s).allSatisfy { assertThat(it.speedKmh).isCloseTo(60.0, within(0.01)) }
        assertThat(s.sumOf { it.km }).isCloseTo(9.0, within(0.01))
    }

    @Test
    fun `frames from different drives are never joined`() {
        val a = drive(trip = 1, minutes = 4, kmh = 60.0, kwhPer100 = 15.0)
        val b = drive(trip = 2, minutes = 4, kmh = 60.0, kwhPer100 = 15.0, start = a.last().t + minute, odo = 1_004.0, used = 0.6)

        assertThat(SpeedRange.stretches(b + a)).hasSize(2)
    }

    @Test
    fun `charging frames, parked frames and frames without the car's counters are left out`() {
        val frames = drive(trip = 1, minutes = 10, kmh = 60.0, kwhPer100 = 15.0).mapIndexed { k, f ->
            when (k) {
                3 -> f.copy(charging = true)
                5 -> f.copy(powerUsageSinceLastChargeKwh = null)
                else -> f
            }
        } + drive(trip = -1, minutes = 10, kmh = 60.0, kwhPer100 = 15.0)

        val s = SpeedRange.stretches(frames)

        assertThat(s.sumOf { it.km }).isCloseTo(10.0, within(0.01))
    }

    private fun history(vararg parts: Triple<Double, Double, Double>): List<SpeedRange.Stretch> =
        parts.flatMap { (kmh, kwhPer100, km) ->
            List((km / 5.0).toInt()) { SpeedRange.Stretch(kmh, 5.0, 5.0 * kwhPer100 / 100.0) }
        }

    @Test
    fun `with too little driving behind it the curve does not speak`() {
        assertThat(SpeedRange.learn(history(Triple(30.0, 13.0, 50.0)))).isNull()
    }

    /** The complaint itself: a highway weekend must not move the commute's figure, nor the reverse. */
    @Test
    fun `the town figure comes from town speeds only, whatever the week was`() {
        val week = history(Triple(28.0, 13.0, 300.0))
        val weekend = history(Triple(100.0, 18.0, 400.0))

        val afterWeek = SpeedRange.learn(week + history(Triple(100.0, 18.0, 50.0)))!!
        val afterWeekend = SpeedRange.learn(week + weekend)!!

        assertThat(afterWeek.townKwhPer100Km).isCloseTo(13.0, within(0.01))
        assertThat(afterWeekend.townKwhPer100Km).isCloseTo(13.0, within(0.01))
        assertThat(afterWeekend.kwhPer100KmAt(28.0)).isCloseTo(13.0, within(0.01))
    }

    @Test
    fun `on the highway, faster costs more`() {
        val c = SpeedRange.learn(
            history(Triple(30.0, 13.0, 200.0), Triple(65.0, 14.0, 200.0), Triple(105.0, 18.0, 200.0))
        )!!

        assertThat(c.kwhPer100KmAt(65.0)).isCloseTo(14.0, within(0.3))
        assertThat(c.kwhPer100KmAt(105.0)).isCloseTo(18.0, within(0.3))
        assertThat(c.kwhPer100KmAt(85.0)).isStrictlyBetween(c.kwhPer100KmAt(65.0), c.kwhPer100KmAt(105.0))
    }

    /** A speed with no history behind it is still air resistance, and air resistance only grows. */
    @Test
    fun `above the fastest speed it has seen, the cost keeps rising`() {
        val c = SpeedRange.learn(
            history(Triple(30.0, 13.0, 200.0), Triple(65.0, 14.0, 200.0), Triple(105.0, 18.0, 200.0))
        )!!

        assertThat(c.kwhPer100KmAt(125.0)).isGreaterThan(c.kwhPer100KmAt(105.0))
        assertThat(c.kwhPer100KmAt(140.0)).isGreaterThan(c.kwhPer100KmAt(125.0))
    }

    /** One stretch at 120 is a single overtake, not a measurement of what 120 costs. */
    @Test
    fun `a speed seen only briefly leans on its neighbours`() {
        val c = SpeedRange.learn(
            history(Triple(30.0, 13.0, 200.0), Triple(105.0, 18.0, 300.0)) +
                SpeedRange.Stretch(115.0, 5.0, 5.0 * 40.0 / 100.0)
        )!!

        assertThat(c.kwhPer100KmAt(115.0)).isLessThan(25.0)
    }

    /**
     * On the real history 75 km/h read a little cheaper than 65. Shown as it is, a dial would
     * reward speeding up from 65 to 75, which is noise in the history and never true of the car.
     */
    @Test
    fun `past the cheapest open-road speed, going faster never shows more range`() {
        val c = SpeedRange.learn(
            history(
                Triple(30.0, 14.5, 200.0), Triple(55.0, 14.0, 200.0), Triple(65.0, 15.0, 200.0),
                Triple(75.0, 14.2, 200.0), Triple(105.0, 18.0, 200.0)
            )
        )!!

        assertThat(c.kwhPer100KmAt(75.0)).isGreaterThanOrEqualTo(c.kwhPer100KmAt(65.0))
        (55..140).zipWithNext().forEach { (a, b) ->
            assertThat(c.kwhPer100KmAt(b.toDouble())).`as`("$a -> $b km/h")
                .isGreaterThanOrEqualTo(c.kwhPer100KmAt(a.toDouble()) - 1e-9)
        }
    }

    @Test
    fun `the best is the cheapest speed there is, town or open road`() {
        val town = SpeedRange.learn(history(Triple(30.0, 13.0, 200.0), Triple(80.0, 15.0, 200.0)))!!
        val road = SpeedRange.learn(history(Triple(30.0, 15.0, 200.0), Triple(55.0, 13.5, 200.0), Triple(90.0, 16.0, 200.0)))!!

        assertThat(town.bestKwhPer100Km).isCloseTo(13.0, within(0.01))
        assertThat(road.bestKwhPer100Km).isCloseTo(road.kwhPer100KmAt(55.0), within(1e-9))
        assertThat(road.bestKwhPer100Km).isLessThan(road.townKwhPer100Km)
    }

    /** The far end of the dial must be a speed this car has been driven at, not one the curve imagines. */
    @Test
    fun `a speed never driven is never the best`() {
        val c = SpeedRange.learn(
            history(Triple(28.0, 13.0, 200.0), Triple(80.0, 15.0, 200.0), Triple(105.0, 18.0, 200.0))
        )!!

        assertThat(c.bestKwhPer100Km).isCloseTo(13.0, within(0.01))
    }

    /**
     * Below the slowest open-road speed driven, the fitted curve would keep falling toward a
     * cost no car has: at fifty-five, cheaper than town, from nothing but two highway bands.
     */
    @Test
    fun `below the slowest open-road speed driven the cost does not fall away`() {
        val c = SpeedRange.learn(
            history(Triple(28.0, 13.0, 200.0), Triple(80.0, 15.0, 200.0), Triple(105.0, 18.0, 200.0))
        )!!

        assertThat(c.kwhPer100KmAt(55.0)).isGreaterThanOrEqualTo(c.kwhPer100KmAt(80.0) - 0.01)
    }

    @Test
    fun `the highway figure is the highways as this car is driven on them`() {
        val c = SpeedRange.learn(
            history(Triple(30.0, 13.0, 200.0), Triple(80.0, 15.0, 300.0), Triple(100.0, 17.0, 100.0))
        )!!

        assertThat(c.highwayKwhPer100Km!!).isCloseTo(15.5, within(0.01))
    }

    @Test
    fun `with no highway driving there is no highway figure`() {
        assertThat(SpeedRange.learn(history(Triple(30.0, 13.0, 200.0)))!!.highwayKwhPer100Km).isNull()
    }

    @Test
    fun `the speed being driven is the last ten minutes on the car's own odometer`() {
        val town = drive(trip = 1, minutes = 20, kmh = 25.0, kwhPer100 = 13.0)
        val highway = drive(
            trip = 1, minutes = 12, kmh = 102.0, kwhPer100 = 18.0,
            start = town.last().t + minute, odo = town.last().odometerKm!! + 0.4
        )

        assertThat(SpeedRange.recentSpeedKmh(town + highway)!!).isCloseTo(102.0, within(0.5))
    }

    @Test
    fun `too short a stretch of frames says nothing about the speed`() {
        assertThat(SpeedRange.recentSpeedKmh(drive(trip = 1, minutes = 2, kmh = 100.0, kwhPer100 = 18.0))).isNull()
    }
}
