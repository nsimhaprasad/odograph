package `in`.odograph.tracker.sync

import androidx.test.core.app.ApplicationProvider
import `in`.odograph.tracker.core.BatteryMath.ChargeKind
import `in`.odograph.tracker.data.ChargeEventEntity
import `in`.odograph.tracker.data.OdographDb
import `in`.odograph.tracker.data.PointEntity
import `in`.odograph.tracker.ui.theme.Settings
import org.assertj.core.api.Assertions.assertThat
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The sheet holds what the box holds, not what the box held the moment each row closed.
 *
 * Every row used to go up once, behind an id watermark, and nothing the box learned afterwards
 * ever followed it: on 23 Oct 2026 the sheet still carried 42 drives as they were before the box
 * corrected them (a moving time of 298 days among them), a drive closed late that it never
 * received at all, and every price that a corrected charge had since changed.
 */
@RunWith(RobolectricTestRunner::class)
class SheetsSyncMirrorTest {

    private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val url = "https://script.google.com/macros/s/x/exec"
    private val dao get() = OdographDb.get(ctx).dao()

    @Before
    fun setUp() {
        OdographDb.resetForTests(ctx)
        Settings(ctx).apply { lastDocsBatteryId = 0; lastDocsDay = 0 }
    }

    @After
    fun tearDown() {
        OdographDb.resetForTests(ctx)
    }

    private fun drive(at: Long, metres: Double = 1500.0, close: Boolean = true): Long = onIo {
        val id = dao.startTrip(at)
        repeat(3) { k ->
            dao.appendPoint(PointEntity(0, id, at + k * 10_000L, 12.97 + k * 0.001, 77.59, 5f, null, 900.0, 5f, false))
        }
        if (close) dao.finishTrip(id, at + 600_000L, metres, 600, 500, 10f, 5.0, 3.0, 0.0, 0.0)
        id
    }

    private class Capture {
        val pages = mutableListOf<JSONObject>()
        val post: (String, String) -> Int = { _, body -> pages += JSONObject(body); 200 }
        fun trips() = pages.flatMap { p -> (0 until p.getJSONArray("trips").length()).map { p.getJSONArray("trips").getJSONObject(it) } }
        fun charges() = pages.flatMap { p -> (0 until p.getJSONArray("charges").length()).map { p.getJSONArray("charges").getJSONObject(it) } }
        fun points() = pages.sumOf { it.getJSONArray("points").length() }
    }

    private fun export(): Capture = Capture().also { net -> onIo { SheetsSync.exportDocs(ctx, url, "box", net.post) } }

    @Test
    fun `a drive corrected after it was sent is sent again, without its points`() {
        val id = drive(at = 1_000_000L)
        export()

        onIo { dao.setTripCost(id, 42.5) }
        val net = export()

        assertThat(net.trips().map { it.getLong("id") }).containsExactly(id)
        assertThat(net.trips().single().getDouble("costInr")).isEqualTo(42.5)
        assertThat(net.points()).`as`("the sheet already has its track").isZero()
    }

    @Test
    fun `an unchanged drive is not sent twice`() {
        drive(at = 1_000_000L)
        export()

        assertThat(export().trips()).isEmpty()
    }

    /** Trip 454: still open when a later drive went up, and so never sent at all. */
    @Test
    fun `a drive closed after a later one was sent still goes, with its points`() {
        val early = drive(at = 1_000_000L, close = false)
        drive(at = 5_000_000L)
        export()

        onIo { dao.finishTrip(early, 1_600_000L, 1500.0, 600, 500, 10f, 5.0, 3.0, 0.0, 0.0) }
        val net = export()

        assertThat(net.trips().map { it.getLong("id") }).containsExactly(early)
        assertThat(net.points()).isEqualTo(3)
    }

    @Test
    fun `a charge priced after it was sent is sent again`() {
        val id = onIo {
            dao.insertChargeEvent(
                ChargeEventEntity(
                    startTime = 1_000_000L, endTime = 2_000_000L, startSoc = 90.0, endSoc = 98.0,
                    energyKwh = 4.13, kind = ChargeKind.FAST.ordinal, costInr = 103.25
                )
            )
        }
        export()

        onIo { dao.setChargeSoc(id, 51.0, 98.0) }
        val net = export()

        assertThat(net.charges().map { it.getLong("id") }).containsExactly(id)
        assertThat(net.charges().single().getDouble("startSoc")).isEqualTo(51.0)
    }

    /** The box switching on in a parked car is not a drive, and the sheet is not told it was. */
    @Test
    fun `a drive that never got anywhere is not sent`() {
        drive(at = 1_000_000L, metres = 20.0)
        val real = drive(at = 5_000_000L)

        assertThat(export().trips().map { it.getLong("id") }).containsExactly(real)
    }

    /** A refused page is not recorded as sent, so the next run carries it again. */
    @Test
    fun `a refused page is sent again next time`() {
        val id = drive(at = 1_000_000L)
        onIo { SheetsSync.exportDocs(ctx, url, "box") { _, _ -> 500 } }

        assertThat(export().trips().map { it.getLong("id") }).containsExactly(id)
    }

    /** What a restore read from the sheet is already on the sheet; sending it back is waste. */
    @Test
    fun `a history marked as already on the sheet is not sent back`() {
        drive(at = 1_000_000L)
        drive(at = 5_000_000L)

        onIo { SheetsSync.markAllSent(dao) }

        assertThat(export().trips()).isEmpty()
    }

    /** The configure page's "resend": for a workbook whose tabs were rebuilt by hand. */
    @Test
    fun `forgetting what was sent sends the whole history again`() {
        drive(at = 1_000_000L)
        drive(at = 5_000_000L)
        export()

        onIo { dao.forgetDocsSent() }

        assertThat(export().trips()).hasSize(2)
    }

    private fun <T> onIo(block: () -> T): T {
        var result: Result<T>? = null
        val thread = Thread { result = runCatching(block) }
        thread.start()
        thread.join()
        return result!!.getOrThrow()
    }
}
