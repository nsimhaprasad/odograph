package `in`.odograph.tracker.ui

import `in`.odograph.tracker.core.SpeedRange
import `in`.odograph.tracker.record.TripRecorderService.LiveState
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

/**
 * The driving screen's judgements, asserted directly.
 *
 * These used to live inside composables, where the only way to check them was to render the screen
 * and look at the pixels — which is how a range readout that quoted the same number twice, and a
 * stat row that ran off the right edge, both shipped. As plain functions they are just arithmetic.
 */
class DriverStatsTest {

    private val live = LiveState(
        hasFix = true, speedMps = 24.6f, distanceM = 18_432.0,
        elapsedS = 1_484, maxSpeedMps = 31.9f, movingS = 1_219, tripId = 1
    )

    // ---------------------------------------------------------------- charge level

    @Test
    fun `a healthy charge reads healthy`() {
        assertThat(socLevel(63.0)).isEqualTo(SocLevel.HEALTHY)
    }

    @Test
    fun `a charge at or below the low mark needs planning around`() {
        assertThat(socLevel(SOC_LOW_PERCENT)).isEqualTo(SocLevel.LOW)
        assertThat(socLevel(22.0)).isEqualTo(SocLevel.LOW)
    }

    @Test
    fun `a charge at or below the critical mark is critical`() {
        assertThat(socLevel(SOC_CRITICAL_PERCENT)).isEqualTo(SocLevel.CRITICAL)
        assertThat(socLevel(4.0)).isEqualTo(SocLevel.CRITICAL)
    }

    @Test
    fun `an empty battery is critical rather than healthy`() {
        assertThat(socLevel(0.0)).isEqualTo(SocLevel.CRITICAL)
    }

    /**
     * The regression that made a charging AUDI cluster light up alarm red: charging used to be a
     * level of its own, coloured with the instrument accent, and that face's accent is needle red.
     * Level now answers only "how much charge", so a plugged-in car at 22% still reads LOW.
     */
    @Test
    fun `charging does not change how much charge there is`() {
        assertThat(socLevel(22.0)).isEqualTo(SocLevel.LOW)
        assertThat(socLevel(63.0)).isEqualTo(SocLevel.HEALTHY)
    }

    // ---------------------------------------------------------------- range readout

    @Test
    fun `nothing to show when neither estimate exists`() {
        assertThat(rangeReadout(null, null)).isNull()
    }

    @Test
    fun `the box's own estimate wins when it has one`() {
        val r = rangeReadout(208.0, 214.0)!!
        assertThat(r.km).isEqualTo(208.0)
        assertThat(r.fromCar).isFalse()
    }

    @Test
    fun `the car's estimate stands in until the box has measured enough`() {
        val r = rangeReadout(null, 214.0)!!
        assertThat(r.km).isEqualTo(214.0)
        assertThat(r.fromCar).isTrue()
        assertThat(r.crossCheckKm).`as`("nothing to cross-check against").isNull()
    }

    @Test
    fun `the car's figure rides along when the two genuinely disagree`() {
        assertThat(rangeReadout(208.0, 214.0)!!.crossCheckKm).isEqualTo(214.0)
    }

    /**
     * The old screen compared the two with `!=` on raw doubles, so estimates that round to the
     * same displayed integer still counted as a disagreement and rendered "208 km · car 208",
     * which reads as an instrument fault rather than a cross-check.
     */
    @Test
    fun `a disagreement under a kilometre is not worth printing twice`() {
        assertThat(rangeReadout(208.0, 208.4)!!.crossCheckKm).isNull()
        assertThat(rangeReadout(208.0, 208.0)!!.crossCheckKm).isNull()
    }

    @Test
    fun `a disagreement of exactly the threshold is worth printing`() {
        assertThat(rangeReadout(208.0, 209.0)!!.crossCheckKm).isEqualTo(209.0)
    }

    @Test
    fun `the car reading lower than the box still counts as a disagreement`() {
        assertThat(rangeReadout(214.0, 208.0)!!.crossCheckKm).isEqualTo(208.0)
    }

    // ---------------------------------------------------------------- captions

    @Test
    fun `the range caption names the car when the figure came from it`() {
        assertThat(rangeCaption(rangeReadout(null, 214.0)!!)).contains("CAR")
    }

    @Test
    fun `the range caption carries the cross-check figure`() {
        assertThat(rangeCaption(rangeReadout(208.0, 214.0)!!)).isEqualTo("KM RANGE  ·  CAR 214")
    }

    @Test
    fun `the odometer value stays a bare number so it cannot be clipped by its own drift mark`() {
        assertThat(odoValue(20_431.0)).isEqualTo("20431")
    }

    @Test
    fun `the odometer caption carries the drift once it is worth noticing`() {
        assertThat(odoCaption(1.8)).isEqualTo("KM   ODO  ·  +1.8")
        assertThat(odoCaption(-2.4)).isEqualTo("KM   ODO  ·  -2.4")
    }

    @Test
    fun `drift under the show threshold is left off the caption entirely`() {
        assertThat(odoCaption(0.4)).isEqualTo("KM   ODO")
        assertThat(odoCaption(0.0)).isEqualTo("KM   ODO")
        assertThat(odoCaption(null)).isEqualTo("KM   ODO")
    }

    // ---------------------------------------------------------------- which stats appear

    @Test
    fun `a bare trip still reports the readings that always exist`() {
        val labels = secondaryStats(live).map { it.label }
        assertThat(labels).containsExactly("KM/H MAX", "MOVING")
    }

    /**
     * Both "lifetime" figures were retired. The app only sees the drives it has recorded, with a
     * measured energy, since tracking began, so "486 KWH LIFETIME" on a car with 23,000 km on it
     * read as an error. The remaining-range-at-the-lifetime-rate figure had the same blind spot.
     */
    @Test
    fun `no lifetime figure is shown`() {
        val labels = secondaryStats(
            live.copy(
                tripEnergyKwh = 31.7, batteryMileageKmPerKwh = 5.8, batteryRangeAtFullKm = 322.0,
                liveRangeKm = 60.0, batterySocPercent = 20.0
            )
        ).map { it.label }
        assertThat(labels.filter { "LIFETIME" in it }).isEmpty()
    }

    @Test
    fun `the speed limit leads when one is known`() {
        assertThat(secondaryStats(live.copy(speedLimitKmh = 80)).first().label)
            .isEqualTo("KM/H LIMIT")
    }

    @Test
    fun `an unknown speed limit is omitted rather than shown as zero`() {
        assertThat(secondaryStats(live.copy(speedLimitKmh = 0)).map { it.label })
            .doesNotContain("KM/H LIMIT")
    }

    @Test
    fun `optional readings appear only once they are known`() {
        val full = live.copy(
            tripEnergyKwh = 2.87, tripCostInr = 23.4, batteryMileageKmPerKwh = 6.42,
            batteryRangeAtFullKm = 331.0, elevGainM = 184.0, elevLossM = 142.0
        )
        assertThat(secondaryStats(full).map { it.label })
            .contains("KWH USED", "RIDE COST", "KM/KWH", "KM AT FULL", "CLIMB M")
        assertThat(secondaryStats(live).map { it.label })
            .doesNotContain("KWH USED", "RIDE COST", "KM/KWH", "KM AT FULL", "CLIMB M")
    }

    /** Town at 13 kWh/100 km, open road at 15 and 18: enough history for the dial to show. */
    private val curve = SpeedRange.learn(
        List(40) { SpeedRange.Stretch(28.0, 5.0, 0.65) } +
            List(40) { SpeedRange.Stretch(80.0, 5.0, 0.75) } +
            List(40) { SpeedRange.Stretch(105.0, 5.0, 0.90) }
    )!!

    /** The dial is the one range number now; a second one at this drive's rate only competed with it. */
    @Test
    fun `the range at this drive's own rate is not shown`() {
        val labels = secondaryStats(live.copy(liveRangeKm = 250.0)).map { it.label }

        assertThat(labels).doesNotContain("KM THIS DRIVE")
    }

    /** The car's own estimate left the dial's caption, and rides with the reference figures instead. */
    @Test
    fun `with the dial showing, the car's own range is a reference figure`() {
        val stats = secondaryStats(live.copy(speedCurve = curve, batterySocPercent = 60.0, mgBatteryRangeKm = 214.4))

        assertThat(stats).contains(DriverStat("214", "CAR RANGE"))
    }

    /** A strip that can carry only so many keeps the figures to plan on over the car's cross-check. */
    @Test
    fun `the car's range comes after the town and highway figures`() {
        val labels = secondaryStats(
            live.copy(
                speedCurve = curve, batterySocPercent = 60.0, mgBatteryRangeKm = 214.0,
                townRangeAtFullKm = 367.0, highwayRangeAtFullKm = 338.0
            )
        ).map { it.label }

        assertThat(labels.indexOf("CAR RANGE")).isGreaterThan(labels.indexOf("HWY AT FULL"))
    }

    @Test
    fun `without the dial the car's range stays in the range caption, not the strip`() {
        val labels = secondaryStats(live.copy(batterySocPercent = 60.0, mgBatteryRangeKm = 214.0)).map { it.label }

        assertThat(labels).doesNotContain("CAR RANGE")
    }

    /**
     * One full-pack figure answered for whatever the last ten drives were, and the week's
     * commuting oversold the weekend's highway. Both are given instead, each from its own driving.
     */
    @Test
    fun `with a speed curve the town and highway figures replace the single full-pack figure`() {
        val stats = secondaryStats(
            live.copy(batteryRangeAtFullKm = 369.0, townRangeAtFullKm = 369.4, highwayRangeAtFullKm = 335.8)
        )

        assertThat(stats).contains(DriverStat("369", "TOWN AT FULL"), DriverStat("336", "HWY AT FULL"))
        assertThat(stats.map { it.label }).doesNotContain("KM AT FULL")
    }

    @Test
    fun `with no highway history only the town figure is given`() {
        val labels = secondaryStats(live.copy(batteryRangeAtFullKm = 369.0, townRangeAtFullKm = 369.0)).map { it.label }

        assertThat(labels).contains("TOWN AT FULL").doesNotContain("HWY AT FULL", "KM AT FULL")
    }

    @Test
    fun `the range caption says which speed the range is quoted at`() {
        assertThat(rangeCaption(rangeReadout(290.0, 214.0, atSpeedKmh = 104.0)!!))
            .isEqualTo("KM AT 100 KM/H  ·  CAR 214")
        assertThat(rangeCaption(rangeReadout(290.0, null, atSpeedKmh = 116.0)!!)).isEqualTo("KM AT 120 KM/H")
    }

    /**
     * The two energy readings used to share the caption "THIS RIDE", so the screen showed the same
     * label over two different numbers and neither could be identified at a glance.
     */
    @Test
    fun `no two stats share a caption`() {
        val labels = secondaryStats(
            live.copy(
                speedLimitKmh = 80, tripEnergyKwh = 2.87, tripCostInr = 23.4,
                batteryMileageKmPerKwh = 6.42, batteryRangeAtFullKm = 331.0,
                elevGainM = 184.0, elevLossM = 142.0
            )
        ).map { it.label }
        assertThat(labels.toSet()).`as`("captions must be unique").hasSize(labels.size)
    }

    @Test
    fun `a flat drive reports no climb`() {
        assertThat(secondaryStats(live.copy(elevGainM = 0.0, elevLossM = 0.0)).map { it.label })
            .doesNotContain("CLIMB M")
    }

    @Test
    fun `descent alone still counts as terrain worth reporting`() {
        assertThat(secondaryStats(live.copy(elevGainM = 0.0, elevLossM = 96.0)).map { it.label })
            .contains("CLIMB M")
    }

    // ---------------------------------------------------------------- how many fit

    /** width x height in dp, spanning the viewports the head unit or split screen can hand us. */
    private val viewports = listOf(
        "extreme small" to (427f to 240f),
        "small 800x480" to (533f to 300f),
        "common 1280x720" to (640f to 360f),
        "wide short" to (960f to 360f),
        "box full" to (1291f to 726f),
        "box split quarter" to (1291f to 181f),
        "box split vertical" to (645f to 726f)
    )

    @Test
    fun `every viewport can carry at least one reference stat`() {
        viewports.forEach { (name, size) ->
            val (w, h) = size
            assertThat(secondaryCapacity(metricsFor(w, h), w))
                .`as`("capacity at $name")
                .isGreaterThan(0)
        }
    }

    @Test
    fun `no viewport is asked to carry more stats than exist`() {
        // Every optional reading at once, so this counts every stat that can appear.
        val most = secondaryStats(
            live.copy(
                speedLimitKmh = 80, tripEnergyKwh = 2.87, tripCostInr = 23.4,
                batteryMileageKmPerKwh = 6.42, batterySohPercent = 97.5, liveRangeKm = 208.0,
                batteryRangeAtFullKm = 331.0, townRangeAtFullKm = 367.0, highwayRangeAtFullKm = 338.0,
                speedCurve = curve, batterySocPercent = 60.0, mgBatteryRangeKm = 214.0,
                elevGainM = 184.0, elevLossM = 142.0
            )
        ).size
        viewports.forEach { (name, size) ->
            val (w, h) = size
            assertThat(secondaryCapacity(metricsFor(w, h), w))
                .`as`("capacity at $name should stay within the $most stats that exist")
                .isLessThanOrEqualTo(most)
        }
    }

    @Test
    fun `a roomier panel carries at least as many stats as a cramped one`() {
        val cramped = secondaryCapacity(metricsFor(427f, 240f), 427f)
        val roomy = secondaryCapacity(metricsFor(1291f, 726f), 1291f)
        assertThat(roomy).isGreaterThanOrEqualTo(cramped)
    }

    @Test
    fun `a narrower strip carries fewer stats per row`() {
        val spec = metricsFor(640f, 360f)
        assertThat(secondaryPerRow(spec, 640f)).isGreaterThan(secondaryPerRow(spec, 320f))
    }

    /**
     * A row width of zero would make the wrap throw rather than simply render nothing, and a
     * vanishing column is exactly what a split-screen divider can produce.
     */
    @Test
    fun `a vanishing strip still asks for at least one stat per row`() {
        assertThat(secondaryPerRow(metricsFor(427f, 240f), 0f)).isGreaterThanOrEqualTo(1)
        assertThat(secondaryPerRow(metricsFor(427f, 240f), 1f)).isGreaterThanOrEqualTo(1)
    }

    // ------------------------------------------------- energy and cost with no link

    private fun labels(state: LiveState) = secondaryStats(state).map { it.label }
    private fun value(state: LiveState, label: String) =
        secondaryStats(state).first { it.label == label }.value

    /**
     * The case this exists for. A drive with no telematics frames used to show no energy and no
     * cost at all, for the whole drive — and on a box that is only powered while driving, that
     * was most drives through a basement, a tunnel, or a forest.
     */
    @Test
    fun `with nothing measured, the reckoned figures stand in and say so`() {
        val unlinked = live.copy(
            tripEnergyKwh = null, tripCostInr = null,
            estimatedTripEnergyKwh = 3.2, estimatedTripCostInr = 26.0
        )

        assertThat(labels(unlinked)).contains("KWH EST", "COST EST")
        assertThat(labels(unlinked)).doesNotContain("KWH USED", "RIDE COST")
        assertThat(value(unlinked, "KWH EST")).isEqualTo("~3.2")
        assertThat(value(unlinked, "COST EST")).isEqualTo("~₹26")
    }

    /** A measurement is never displaced by a guess of the same thing. */
    @Test
    fun `a measured figure wins over an estimate of the same thing`() {
        val both = live.copy(
            tripEnergyKwh = 3.5, tripCostInr = 28.0,
            estimatedTripEnergyKwh = 3.2, estimatedTripCostInr = 26.0
        )

        assertThat(labels(both)).contains("KWH USED", "RIDE COST")
        assertThat(labels(both)).doesNotContain("KWH EST", "COST EST")
        assertThat(value(both, "KWH USED")).isEqualTo("3.5")
    }

    /**
     * Energy can be reckoned without a price — no fills yet, so no rate — and the two must be
     * independent: an estimate of one is not a reason to invent the other.
     */
    @Test
    fun `an estimated energy with no rate shows the energy alone`() {
        val unpriced = live.copy(estimatedTripEnergyKwh = 3.2, estimatedTripCostInr = null)

        assertThat(labels(unpriced)).contains("KWH EST")
        assertThat(labels(unpriced)).doesNotContain("COST EST", "RIDE COST")
    }

    @Test
    fun `with neither measured nor reckoned, the row is simply absent`() {
        assertThat(labels(live)).doesNotContain("KWH USED", "KWH EST", "RIDE COST", "COST EST")
    }

    // ------------------------------------------------- the grid on the dial faces (1 Nov 2026)

    private val driven = live.copy(
        speedLimitKmh = 80, tripEnergyKwh = 2.87, tripCostInr = 23.4, batteryMileageKmPerKwh = 6.42,
        odoKm = 21_212.0, exteriorTempC = 28, mgBatteryRangeKm = 301.0, batterySohPercent = 98.3,
        speedCurve = curve, batterySocPercent = 94.0
    )

    @Test
    fun `this drive leads with distance, time, energy and cost`() {
        assertThat(driveGrid(driven).take(4)).containsExactly(
            DriverStat("18.4", "DISTANCE", "km"),
            DriverStat("00:24", "TIME"),
            DriverStat("2.9", "USED", "kWh"),
            DriverStat("₹23", "COST")
        )
    }

    @Test
    fun `then how the drive is going`() {
        assertThat(driveGrid(driven).drop(4).map { it.label })
            .containsExactly("EFFICIENCY", "MOVING", "TOP SPEED", "LIMIT")
        assertThat(driveGrid(driven)).contains(DriverStat("6.4", "EFFICIENCY", "km/kWh"), DriverStat("80", "LIMIT", "km/h"))
    }

    @Test
    fun `a reckoned energy and cost say they are estimates`() {
        val unlinked = live.copy(estimatedTripEnergyKwh = 3.2, estimatedTripCostInr = 26.0)

        assertThat(driveGrid(unlinked)).contains(
            DriverStat("~3.2", "USED (EST)", "kWh"), DriverStat("~₹26", "COST (EST)")
        )
    }

    @Test
    fun `the car's section carries the odometer, its own range, the outside and the battery's health`() {
        assertThat(carGrid(driven)).containsExactly(
            DriverStat("21,212", "ODOMETER", "km"),
            DriverStat("301", "CAR SAYS", "km"),
            DriverStat("28°", "OUTSIDE"),
            DriverStat("98.3", "BATTERY HEALTH", "%")
        )
    }

    @Test
    fun `an odometer drifting from the car says so, and past the flag is marked`() {
        assertThat(carGrid(driven.copy(odoDriftKm = 1.8)).first().label).isEqualTo("ODOMETER  ·  +1.8")
        assertThat(carGrid(driven.copy(odoDriftKm = 1.8)).first().warn).isFalse()
        assertThat(carGrid(driven.copy(odoDriftKm = 40.0)).first().warn).isTrue()
    }

    /** The town and highway figures moved beside the battery, on this charge rather than a full one. */
    @Test
    fun `with a speed curve no figure at full is in the grid`() {
        val labels = (driveGrid(driven) + carGrid(driven.copy(batteryRangeAtFullKm = 360.0))).map { it.label }

        assertThat(labels).doesNotContain("AT FULL")
    }

    @Test
    fun `without a speed curve the range at full is kept with the car`() {
        val stats = carGrid(driven.copy(speedCurve = null, batteryRangeAtFullKm = 331.0))

        assertThat(stats).contains(DriverStat("331", "AT FULL", "km"))
    }

    @Test
    fun `the box window carries two rows of the drive and one of the car, in four columns`() {
        val spec = metricsFor(1291f, 726f)
        val columns = gridColumns(spec, 1291f * 0.53f, spec.statSp)
        val sections = gridSections(driven, spec, columns)

        assertThat(columns).isEqualTo(4)
        assertThat(sections.map { it.title }).containsExactly("THIS DRIVE", "THE CAR")
        assertThat(sections[0].stats).hasSize(8)
        assertThat(sections[1].stats).hasSize(4)
    }

    @Test
    fun `the smallest window keeps one row of the drive and leaves the car out`() {
        val spec = metricsFor(427f, 240f)
        val columns = gridColumns(spec, 427f * 0.53f, spec.readSp)
        val sections = gridSections(driven, spec, columns)

        assertThat(sections.map { it.title }).containsExactly("THIS DRIVE")
        assertThat(sections.single().stats).hasSize(columns)
    }

    /** At 360 high or a split column, the car's row would be squeezed to nothing; it is left off. */
    @Test
    fun `a smaller window keeps both rows of the drive and leaves the car out`() {
        val spec = metricsFor(640f, 360f)
        val sections = gridSections(driven, spec, 4)

        assertThat(sections.map { it.title }).containsExactly("THIS DRIVE")
        assertThat(sections.single().stats).hasSize(8)
    }

    @Test
    fun `a narrow column takes fewer columns, never fewer than two`() {
        val spec = metricsFor(640f, 360f)

        assertThat(gridColumns(spec, 640f, spec.readSp)).isGreaterThan(gridColumns(spec, 200f, spec.readSp))
        assertThat(gridColumns(spec, 1f, spec.readSp)).isEqualTo(2)
        assertThat(gridColumns(spec, 5_000f, spec.readSp)).isEqualTo(4)
    }

    @Test
    fun `a section with nothing in it is left out`() {
        val bare = LiveState(hasFix = true, tripId = 1)

        assertThat(gridSections(bare, metricsFor(1291f, 726f), 4).map { it.title }).doesNotContain("THE CAR")
    }
}
