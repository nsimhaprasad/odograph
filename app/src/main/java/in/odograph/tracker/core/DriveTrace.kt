package `in`.odograph.tracker.core

import `in`.odograph.tracker.data.BatteryEntity

/**
 * The battery across the drive in progress: how far along, at what charge.
 *
 * What the "charge on this drive" view draws its line from. Distance is the car's own odometer
 * from the first frame that carried it, not the GPS track, so a box that dropped its fix in a
 * tunnel still places every reading where the car was. Frames without both readings cannot be
 * placed and are left out, and a charging frame belongs to the charge, not the drive.
 */
object DriveTrace {

    data class Point(val km: Double, val socPercent: Double)

    fun of(frames: List<BatteryEntity>): List<Point> {
        val placed = frames
            .filter { it.odometerKm != null && it.socPercent != null && it.charging != true }
            .sortedBy { it.t }
        val start = placed.firstOrNull()?.odometerKm ?: return emptyList()
        // Rounded to the odometer's own tenth, so a reading of 25,032.1 less 25,029.6 is 2.5 km
        // and not 2.4999999999981810 km.
        return placed.map { Point(Math.round((it.odometerKm!! - start) * 10.0) / 10.0, it.socPercent!!) }
    }
}
