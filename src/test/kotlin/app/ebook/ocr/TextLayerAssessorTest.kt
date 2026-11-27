package app.ebook.ocr

import app.ebook.ocr.pdf.DocumentTextVerdict
import app.ebook.ocr.pdf.PdfPageTextSample
import app.ebook.ocr.pdf.TextLayerAssessor
import app.ebook.ocr.pdf.TextLayerVerdict
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TextLayerAssessorTest {
    private val prose = "The quick brown fox jumps over the lazy dog while an old reader quietly turns every page of the book. ".repeat(12)

    private fun sample(i: Int, text: String, cover: Float? = null) = PdfPageTextSample(i, text, 612f, 792f, cover)

    @Test
    fun goodProse() = assertEquals(TextLayerVerdict.GOOD, TextLayerAssessor.assessPage(sample(0, prose)).verdict)

    @Test
    fun emptyPageIsNone() = assertEquals(TextLayerVerdict.NONE, TextLayerAssessor.assessPage(sample(0, "  \n ")).verdict)

    @Test
    fun watermarkOnScanIsNone() =
        assertEquals(TextLayerVerdict.NONE, TextLayerAssessor.assessPage(sample(0, "Scanned with CamScanner  www.example.com", cover = 0.98f)).verdict)

    @Test
    fun replacementCharactersAreJunk() =
        assertEquals(TextLayerVerdict.JUNK, TextLayerAssessor.assessPage(sample(0, "\uFFFD\uE0A1\uE0A2 ".repeat(80))).verdict)

    @Test
    fun glyphByGlyphKerningIsJunk() =
        assertEquals(TextLayerVerdict.JUNK, TextLayerAssessor.assessPage(sample(0, "T h e q u i c k b r o w n f o x j u m p s ".repeat(10))).verdict)

    @Test
    fun consonantSoupFromBrokenFontMappingIsJunk() =
        assertEquals(TextLayerVerdict.JUNK, TextLayerAssessor.assessPage(sample(0, "xqzt prvk bnmd wrtl chfg stpr dlkj mnbv ".repeat(15))).verdict)

    @Test
    fun documentVerdicts() {
        val good = (0..11).map { sample(it, prose) }
        assertEquals(DocumentTextVerdict.HAS_TEXT, TextLayerAssessor.assessDocument(good).verdict)
        val scan = (0..11).map { sample(it, "", cover = 1f) }
        assertEquals(DocumentTextVerdict.SCANNED_NO_TEXT, TextLayerAssessor.assessDocument(scan).verdict)
        val junk = (0..11).map { sample(it, "\uFFFD\uE0A1 ".repeat(100)) }
        assertEquals(DocumentTextVerdict.SCANNED_JUNK_TEXT, TextLayerAssessor.assessDocument(junk).verdict)
        // A text book with a few plates/blank pages is still a text book.
        val plates = (0..11).map { if (it % 4 == 0) sample(it, "") else sample(it, prose) }
        assertEquals(DocumentTextVerdict.HAS_TEXT, TextLayerAssessor.assessDocument(plates).verdict)
        val mixed = (0..11).map { if (it % 2 == 0) sample(it, prose) else sample(it, "\uFFFD\uE0A1 ".repeat(100)) }
        assertEquals(DocumentTextVerdict.MIXED, TextLayerAssessor.assessDocument(mixed).verdict)
    }

    @Test
    fun samplingIsEvenDistinctAndIncludesEnds() {
        assertEquals(listOf(0, 1, 2), TextLayerAssessor.samplePageIndices(3))
        val s = TextLayerAssessor.samplePageIndices(500, 12)
        assertEquals(12, s.size)
        assertEquals(0, s.first())
        assertEquals(499, s.last())
        assertEquals(s.sorted(), s)
    }
}
