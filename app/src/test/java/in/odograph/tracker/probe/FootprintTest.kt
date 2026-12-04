package `in`.odograph.tracker.probe

import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * What the app keeps on the box, readable from a laptop. The box has no ADB, so before this the
 * only way to see the footprint was to download the whole database.
 */
class FootprintTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `an area counts every file under it, however deep`() {
        val root = tmp.newFolder("tiles")
        root.resolve("a.png").writeBytes(ByteArray(1_000))
        root.resolve("z/12/b.png").apply { parentFile.mkdirs() }.writeBytes(ByteArray(2_500))

        assertThat(Footprint.bytesUnder(root)).isEqualTo(3_500L)
    }

    /** A map never opened has no tile folder; that is nothing stored, not a failed probe. */
    @Test
    fun `a missing area is zero`() {
        assertThat(Footprint.bytesUnder(tmp.root.resolve("never-made"))).isEqualTo(0L)
        assertThat(Footprint.bytesUnder(null)).isEqualTo(0L)
    }

    @Test
    fun `the report gives each area, the total, free space and the row counts`() {
        val text = Footprint.render(
            areas = listOf(
                Footprint.Area("database", 13 * 1_048_576L),
                Footprint.Area("map tiles", 2 * 1_048_576L)
            ),
            rows = listOf("points" to 117_324L, "battery" to 8_422L),
            freeBytes = 20_480 * 1_048_576L
        )

        assertThat(text).contains("--- storage ---")
        assertThat(text).contains("DATABASE      : 13.0 MB")
        assertThat(text).contains("MAP TILES     : 2.0 MB")
        assertThat(text).contains("TOTAL         : 15.0 MB")
        assertThat(text).contains("FREE ON DEVICE: 20480.0 MB")
        assertThat(text).contains("points=117324").contains("battery=8422")
    }
}
