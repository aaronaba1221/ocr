// :ocr/src/testPlay — factory chain in the play artifact (Pdfium remains the fallback).
package app.ebook.ocr

import app.ebook.ocr.pdf.PdfTextApi
import app.ebook.ocr.pdf.PdfTextProbeFactory
import app.ebook.ocr.pdf.PdfiumText
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PlayPdfTextFactoryTest {
    @Test
    fun factoryKeepsPdfiumInTheExistingChain() {
        assertEquals(PdfTextApi.Kind.PDF_RENDERER, PdfTextProbeFactory.kind(35, 0))
        assertEquals(PdfTextApi.Kind.PDF_RENDERER, PdfTextProbeFactory.kind(36, 0))
        assertEquals(PdfTextApi.Kind.PDF_RENDERER_PREV, PdfTextProbeFactory.kind(34, 13))
        assertEquals(PdfTextApi.Kind.PDF_RENDERER_PREV, PdfTextProbeFactory.kind(31, 20))
        assertEquals(PdfTextApi.Kind.PDFIUM, PdfTextProbeFactory.kind(34, 12), "S ext 12 is not enough")
        assertEquals(PdfTextApi.Kind.PDFIUM, PdfTextProbeFactory.kind(31, 0))
        assertEquals(PdfTextApi.Kind.PDFIUM, PdfTextProbeFactory.kind(30, 13), "API 30 has no S extensions")
        assertEquals(PdfTextApi.Kind.PDFIUM, PdfTextProbeFactory.kind(26, 0))
        Class.forName("io.legere.pdfiumandroid.PdfiumCore")
        Class.forName("app.ebook.ocr.pdf.PdfiumTextProbe")
    }

    @Test
    fun pdfiumHyphenMarkerBecomesSoftHyphen() {
        assertEquals("Presi\u00ADdent", PdfiumText.clean("Presi\uFFFEdent"))
        assertEquals("President", app.ebook.ocr.text.SpeakableTextNormalizer.cleanToken(PdfiumText.clean("Presi\uFFFEdent")))
    }
}
