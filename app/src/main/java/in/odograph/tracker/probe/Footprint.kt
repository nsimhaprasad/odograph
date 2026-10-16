package `in`.odograph.tracker.probe

import android.content.Context
import `in`.odograph.tracker.data.OdographDb
import java.io.File

/**
 * What the app keeps on the box, by place, so its growth can be watched from a laptop.
 *
 * The box has no ADB, so without this the only way to see the footprint was to download the whole
 * database. GPS points are the bulk — 88% of a 13 MB database in October 2026, about 3 MB per
 * 1,000 km driven — and the map tile cache is the one area that could outgrow them.
 */
object Footprint {

    data class Area(val label: String, val bytes: Long)

    private val TABLES = listOf(
        "trips", "points", "battery", "places", "charge_events", "daily_telemetry", "price_reminders"
    )

    /** Every byte in files under [dir]; zero for a folder that does not exist. */
    fun bytesUnder(dir: File?): Long =
        dir?.takeIf { it.exists() }?.walkBottomUp()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L

    fun collect(ctx: Context): String {
        val external = ctx.getExternalFilesDir(null)
        val areas = listOf(
            // The folder, not the file: the write-ahead log and any kept pre-restore copy count too.
            Area("database", bytesUnder(ctx.getDatabasePath(OdographDb.NAME).parentFile)),
            Area("app files", bytesUnder(ctx.filesDir)),
            Area("cache", bytesUnder(ctx.cacheDir)),
            Area("map tiles", bytesUnder(external?.resolve("osmdroid"))),
            Area("exports", bytesUnder(external?.resolve("exports")))
        )
        val db = OdographDb.get(ctx).openHelper.readableDatabase
        val rows = TABLES.map { table ->
            table to runCatching {
                db.query("SELECT COUNT(*) FROM $table").use { it.moveToFirst(); it.getLong(0) }
            }.getOrDefault(-1L)
        }
        return render(areas, rows, ctx.filesDir.usableSpace)
    }

    fun render(areas: List<Area>, rows: List<Pair<String, Long>>, freeBytes: Long): String = buildString {
        appendLine("--- storage ---")
        areas.forEach { appendLine(line(it.label.uppercase(), it.bytes)) }
        appendLine(line("TOTAL", areas.sumOf { it.bytes }))
        appendLine(line("FREE ON DEVICE", freeBytes))
        appendLine("ROWS          : " + rows.joinToString("  ") { (table, n) -> "$table=$n" })
    }

    private fun line(label: String, bytes: Long) = "%-14s: %.1f MB".format(label, bytes / 1_048_576.0)
}
