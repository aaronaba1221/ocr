// :ocr/src/play/kotlin/app/ebook/ocr/pdf/PdfiumTextProbe.kt
// Fallback text probe for API 26-30, and API 31-34 without S Extensions 13.
//
// Backend: io.legere:pdfiumandroid:2.0.3 STABLE (Apache-2.0, Maven Central POM, 2026-07-26; docs/PDFIUM_VERSION_DECISION.md).
// The API used (PdfiumCore(), newDocument(ParcelFileDescriptor), PdfDocument.getPageCount/openPage,
// PdfPage.getPageWidthPoint/getPageHeightPoint/openTextPage, PdfTextPage.textPageCountChars/textPageGetText, close) was
// read from the AAR classes and is IDENTICAL in 2.0.3 and 3.0.4-alpha01 (javap diff, 2026-11-27); this file compiles
// unchanged against both. On-device behaviour is UNVERIFIED. Upstream PDFium licence (BSD-3-Clause expected) was not re-read.

package app.ebook.ocr.pdf

import android.os.ParcelFileDescriptor
import io.legere.pdfiumandroid.PdfDocument
import io.legere.pdfiumandroid.PdfiumCore
import java.io.IOException

class PdfiumTextProbe internal constructor(
    private val core: PdfiumCore,
    private val document: PdfDocument,
    private val fd: ParcelFileDescriptor?,
    private val closeFd: Boolean,
) : PdfTextProbe {
    override val pageCount: Int = document.getPageCount()

    override suspend fun sample(pageIndex: Int): PdfPageTextSample {
        val page = document.openPage(pageIndex)
            ?: throw java.io.IOException("Pdfium openPage($pageIndex) returned null")
        page.use { p ->
            val text = p.openTextPage().use { tp ->
                val n = tp.textPageCountChars()
                if (n <= 0) "" else PdfiumText.clean(tp.textPageGetText(0, n) ?: "")
            }
            return PdfPageTextMapper.sample(
                pageIndex,
                p.getPageWidthPoint().toFloat(),
                p.getPageHeightPoint().toFloat(),
                listOf(text),
            )
        }
    }

    override fun close() {
        try {
            document.close()
        } finally {
            closeQuietly(null, fd, closeFd)
        }
    }

    companion object {
        fun open(fd: ParcelFileDescriptor, closeFd: Boolean): PdfiumTextProbe =
            try {
                val core = PdfiumCore()
                val doc = core.newDocument(fd)
                PdfiumTextProbe(core, doc, fd, closeFd)
            } catch (e: Exception) {
                if (closeFd) runCatching { fd.close() }
                throw if (e is IOException) e else IOException("Pdfium failed to open the PDF", e)
            }
    }
}

/**
 * PDFium marks a line-end (generated) hyphen with U+FFFE, a Unicode non-character, instead of U+00AD. Measured on the
 * box with pypdfium2 (same PDFium C engine): 188 U+FFFE over 29 real pages (GPO Constitution + IA OCR-layer
 * scans), e.g. "Presi\uFFFEdent". See docs/PDF_ENGINE_COMPARISON.md section 3.
 * Map it to a soft hyphen so DeHyphenator / SpeakableTextNormalizer (VERSION unchanged) handle it like any soft hyphen.
 * Whether PdfiumAndroid's textPageGetText returns the same marker is UNVERIFIED on a device (it wraps FPDFText_GetText).
 */
object PdfiumText {
    const val PDFIUM_HYPHEN_MARKER: Char = PdfEmbeddedText.PDFIUM_HYPHEN_MARKER

    /** Delegates to [PdfEmbeddedText.clean] (U+FFFE -> U+00AD, plus conservative line-end de-hyphenation). */
    fun clean(s: String): String = PdfEmbeddedText.clean(s)
}
