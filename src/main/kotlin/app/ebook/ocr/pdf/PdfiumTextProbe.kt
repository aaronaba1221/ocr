// :ocr/src/main/kotlin/app/ebook/ocr/pdf/PdfiumTextProbe.kt
// Fallback text probe for API 26-30, and API 31-34 without S Extensions 13.
//
// Backend: io.legere:pdfiumandroid:3.0.4-alpha01 (Apache-2.0, Maven Central POM, 2026-07-26). ALPHA: the API
// names below were read from the AAR's classes.jar (PdfiumCore(), newDocument(ParcelFileDescriptor),
// PdfDocument.openPage, PdfPage.getPageWidthPoint/getPageHeightPoint, openTextPage, textPageCountChars,
// textPageGetText) on 2026-11-27. Behaviour on-device is UNVERIFIED. Upstream PDFium licence (BSD-3-Clause
// expected) was not re-read.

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
                throw if (e is IOException) e else IOException("Pdfium failed to open the PDF (alpha backend)", e)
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
    const val PDFIUM_HYPHEN_MARKER: Char = '\uFFFE'

    fun clean(s: String): String = s.replace(PDFIUM_HYPHEN_MARKER, '\u00AD')
}
