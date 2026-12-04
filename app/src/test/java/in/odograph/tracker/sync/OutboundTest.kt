package `in`.odograph.tracker.sync

import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class OutboundTest {

    @Test
    fun spreadsheetLinkIsNeverMistakenForScriptEndpoint() {
        assertThat(Outbound.isSpreadsheetLink(
            "https://docs.google.com/spreadsheets/d/1AbCdEfGhIjKlMnOpQrStUvWxYz0123456789-_EXAMPLE/edit?usp=sharing"
        )).isTrue()
        assertThat(Outbound.isSpreadsheetLink("https://docs.google.com/spreadsheets/d/abc/edit")).isTrue()
        assertThat(Outbound.isSpreadsheetLink("https://script.google.com/macros/s/AKfyc/exec")).isFalse()
        assertThat(Outbound.isSpreadsheetLink("")).isFalse()
        assertThat(Outbound.isSpreadsheetLink("https://docs.google.com/forms")).isFalse()
    }

    @Test
    fun docsSheetIdExtractsIdFromShareableLink() {
        assertThat(Outbound.docsSheetId(
            "https://docs.google.com/spreadsheets/d/1AbCdEfGhIjKlMnOpQrStUvWxYz0123456789-_EXAMPLE/edit?usp=sharing"
        )).isEqualTo("1AbCdEfGhIjKlMnOpQrStUvWxYz0123456789-_EXAMPLE")
        assertThat(Outbound.docsSheetId("https://script.google.com/macros/s/xyz/exec")).isNull()
        assertThat(Outbound.docsSheetId("")).isNull()
    }

    @Test
    fun linkThatBehavesLikeBothIsTreatedAsReadOnly() {
        val tricky = "https://docs.google.com/spreadsheets/d/abc/edit?usp=sharing"
        assertThat(Outbound.isSpreadsheetLink(tricky)).isTrue()
        assertThat(Outbound.docsSheetId(tricky)).isEqualTo("abc")
    }
}