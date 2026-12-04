package `in`.odograph.tracker.core

import `in`.odograph.tracker.data.BatteryEntity
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

/** The battery across the drive in progress, for the "charge on this drive" view. */
class DriveTraceTest {

    private fun frame(t: Long, odo: Double?, soc: Double?, charging: Boolean? = false) =
        BatteryEntity(tripId = 1, t = t, socPercent = soc, charging = charging, odometerKm = odo)

    @Test
    fun `each frame is how far into the drive, at what charge`() {
        val trace = DriveTrace.of(
            listOf(frame(0, 25_029.6, 94.0), frame(120_000, 25_032.1, 93.0), frame(240_000, 25_036.0, 91.0))
        )

        assertThat(trace).containsExactly(
            DriveTrace.Point(0.0, 94.0), DriveTrace.Point(2.5, 93.0), DriveTrace.Point(6.4, 91.0)
        )
    }

    @Test
    fun `frames out of order are put in order`() {
        val trace = DriveTrace.of(listOf(frame(240_000, 25_036.0, 91.0), frame(0, 25_029.6, 94.0)))

        assertThat(trace.map { it.socPercent }).containsExactly(94.0, 91.0)
    }

    /** A frame without the odometer or the charge cannot be placed on the line. */
    @Test
    fun `frames without the odometer or the charge are left out`() {
        val trace = DriveTrace.of(
            listOf(frame(0, null, 94.0), frame(60_000, 25_029.6, null), frame(120_000, 25_030.0, 93.0), frame(240_000, 25_033.0, 92.0))
        )

        assertThat(trace).containsExactly(DriveTrace.Point(0.0, 93.0), DriveTrace.Point(3.0, 92.0))
    }

    @Test
    fun `a charging frame is not the drive`() {
        val trace = DriveTrace.of(listOf(frame(0, 25_029.6, 90.0, charging = true), frame(60_000, 25_029.6, 91.0), frame(120_000, 25_031.0, 90.0)))

        assertThat(trace.first()).isEqualTo(DriveTrace.Point(0.0, 91.0))
    }
}
