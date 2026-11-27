package app.ebook.ocr

import app.ebook.ocr.pdf.DocumentTextVerdict
import app.ebook.ocr.pdf.PdfPageTextMapper
import app.ebook.ocr.pdf.PdfPageTextSample
import app.ebook.ocr.pdf.PdfTextApi
import app.ebook.ocr.pdf.PdfTextLayerGate
import app.ebook.ocr.pdf.TextLayerAssessor
import app.ebook.ocr.pdf.TextLayerVerdict
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PdfTextApiTest {
    @Test
    fun versionGate() {
        assertEquals(PdfTextApi.Kind.PDF_RENDERER, PdfTextApi.availability(35, 0))
        assertEquals(PdfTextApi.Kind.PDF_RENDERER, PdfTextApi.availability(36, 0))
        assertEquals(PdfTextApi.Kind.PDF_RENDERER_PREV, PdfTextApi.availability(34, 13))
        assertEquals(PdfTextApi.Kind.PDF_RENDERER_PREV, PdfTextApi.availability(31, 20))
        assertEquals(PdfTextApi.Kind.PDFIUM, PdfTextApi.availability(34, 12), "S ext 12 is not enough")
        assertEquals(PdfTextApi.Kind.PDFIUM, PdfTextApi.availability(31, 0))
        assertEquals(PdfTextApi.Kind.PDFIUM, PdfTextApi.availability(30, 13), "API 30 has no S extensions")
        assertEquals(PdfTextApi.Kind.PDFIUM, PdfTextApi.availability(26, 0))
    }

    @Test
    fun mapperJoinsFragments() {
        val s = PdfPageTextMapper.sample(2, 612f, 792f, listOf("Hello", "world"))
        assertEquals("Hello\nworld", s.text)
        assertEquals(2, s.pageIndex)
        assertEquals(612f, s.widthPt)
    }

    @Test
    fun gateUsesEmbeddedTextOnlyWhenGoodOtherwiseOcrs() {
        val prose = "The quick brown fox jumps over the lazy dog while an old reader quietly turns every page of the book. ".repeat(12)
        val good = TextLayerAssessor.assessPage(PdfPageTextSample(0, prose, 612f, 792f))
        val empty = TextLayerAssessor.assessPage(PdfPageTextSample(1, "  ", 612f, 792f))
        assertEquals(PdfTextLayerGate.PageSource.EMBEDDED_TEXT, PdfTextLayerGate.sourceFor(good))
        assertEquals(PdfTextLayerGate.PageSource.OCR, PdfTextLayerGate.sourceFor(empty))

        val doc = TextLayerAssessor.assessDocument((0..11).map { PdfPageTextSample(it, if (it == 0) "" else prose, 612f, 792f) })
        assertEquals(DocumentTextVerdict.HAS_TEXT, doc.verdict)
        val plan = PdfTextLayerGate.plan(12, doc)
        assertEquals(PdfTextLayerGate.PageSource.OCR, plan[0], "the empty sampled page is OCRed")
        assertTrue(plan.drop(1).all { it == PdfTextLayerGate.PageSource.EMBEDDED_TEXT }, plan.toString())
        assertEquals(List(5) { PdfTextLayerGate.PageSource.OCR }, PdfTextLayerGate.ocrAll(5))
    }

    private fun assertTrue(cond: Boolean, msg: String) = org.junit.jupiter.api.Assertions.assertTrue(cond, msg)

    @Test
    fun pdfiumHyphenMarkerBecomesSoftHyphen() {
        org.junit.jupiter.api.Assertions.assertEquals("Presi\u00ADdent", app.ebook.ocr.pdf.PdfiumText.clean("Presi\uFFFEdent"))
        org.junit.jupiter.api.Assertions.assertEquals("President", app.ebook.ocr.text.SpeakableTextNormalizer.cleanToken(app.ebook.ocr.pdf.PdfiumText.clean("Presi\uFFFEdent")))
    }
}
