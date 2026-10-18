package `in`.odograph.tracker.core

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.Test

/**
 * The range at the rate the drive in progress is going, and turning a consumption into kilometres.
 *
 * "At the rate I am going now, how far can I get" wants only the drive in progress, because the
 * point is to be swayed by exactly that — so it has to refuse to speak until the drive has
 * measured enough to be worth dividing by.
 */
class RangeModelTest {

    // ---------------------------------------------------------------- the drive in progress

    @Test
    fun `the live figure is this drive and nothing else`() {
        assertThat(RangeModel.liveKwhPer100Km(energyKwh = 3.0, distanceM = 20_000.0)!!)
            .isCloseTo(15.0, within(0.01))
    }

    /**
     * The car reports whole percent, so one percent of the pack is the smallest energy it can
     * express. Across a short hop that single step is the entire measurement, and a range built
     * on it would swing by half at every tick.
     */
    @Test
    fun `a drive too short to have measured anything says nothing`() {
        assertThat(RangeModel.liveKwhPer100Km(0.53, 800.0)).isNull()
    }

    /**
     * The exact fault a driver caught: 4.7 km covered but only one whole-percent step of energy
     * registered, so as distance grew against a frozen half-a-kilowatt-hour the figure had climbed
     * from 350 km to 418 km — a quantisation sawtooth, not the car getting more efficient. Past
     * the distance gate, but a single step is a ±50% measurement, so it must say nothing until
     * enough steps have accrued to divide by.
     */
    @Test
    fun `distance without enough energy is quantisation, not a measurement`() {
        assertThat(RangeModel.liveKwhPer100Km(energyKwh = 0.5, distanceM = 4_690.0)).isNull()
        // Three steps in it speaks: 1.6 kWh over 12 km is 13.3 kWh/100km.
        assertThat(RangeModel.liveKwhPer100Km(energyKwh = 1.6, distanceM = 12_000.0)!!)
            .isCloseTo(13.33, within(0.1))
    }

    // ---------------------------------------------------------------- turning it into kilometres

    @Test
    fun `range is the charge in the pack at the given consumption`() {
        // Half of 52.9 kWh at 15 kWh/100km.
        assertThat(RangeModel.remainingKm(52.9, 50.0, 15.0)!!).isCloseTo(176.3, within(0.5))
    }

    /**
     * A range of "no limit" is the single most dangerous number this app could put in front of a
     * driver, so an unknown or impossible consumption produces nothing at all.
     */
    @Test
    fun `an impossible consumption gives no range rather than an infinite one`() {
        assertThat(RangeModel.remainingKm(52.9, 50.0, 0.0)).isNull()
        assertThat(RangeModel.remainingKm(52.9, 50.0, null)).isNull()
        assertThat(RangeModel.remainingKm(52.9, null, 15.0)).isNull()
        assertThat(RangeModel.remainingKm(0.0, 50.0, 15.0)).isNull()
    }

    @Test
    fun `an empty pack has no range left`() {
        assertThat(RangeModel.remainingKm(52.9, 0.0, 15.0)!!).isZero()
    }
}
