// :ocr/src/main/kotlin/app/ebook/ocr/pdf/PdfTextApi.kt
//
// Version gate for PDF text extraction (pure function of sdkInt + S-extension version, JVM-tested).
//
// Checked against the Android API reference on 2026-11-27:
//   * PdfRenderer.Page.getTextContents() — API 35+ (Android 15, VANILLA_ICE_CREAM). Returns List<PdfPageTextContent>,
//     ordered left-to-right then top-to-bottom; empty if none. https://developer.android.com/reference/android/graphics/pdf/PdfRenderer.Page
//   * PdfRendererPreV.Page.getTextContents() — "Added in API level 35 Also in S Extensions 13".
//     https://developer.android.com/reference/android/graphics/pdf/PdfRendererPreV.Page
//   * S Extensions apply to devices on API 31+ (Build.VERSION_CODES.S). API 30 (R) does not receive S extensions,
//     so PdfRendererPreV is not available there (an earlier comment that said "API 30-34" was wrong and is corrected here).
//   * PdfPageTextContent.getText() / getBounds() — API 35 / S Extensions 13.
//   * PdfPageImageContent in this SDK exposes only getAltText(), not bounds, so imageCoverage cannot be computed from
//     getImageContents() (left null; watermark heuristic then does not fire). UNVERIFIED if a later SDK adds bounds.
//
// Below those floors, or if the S-extension is too old:
//     play: PdfiumAndroid (io.legere:pdfiumandroid:2.0.3, Apache-2.0 POM, playImplementation only).
//     free: no Pdfium; PdfTextProbeFactory opens NoEmbeddedTextProbe (empty text -> OCR). See LICENSES.md §F.4.

package app.ebook.ocr.pdf

object PdfTextApi {
    const val PDF_RENDERER_SDK: Int = 35
    const val S_EXTENSION_MIN_SDK: Int = 31
    const val S_EXTENSION_MIN: Int = 13

    enum class Kind {
        /** android.graphics.pdf.PdfRenderer text APIs (API 35+). */
        PDF_RENDERER,
        /** android.graphics.pdf.PdfRendererPreV (API 31-34 with S Extensions >= 13). */
        PDF_RENDERER_PREV,
        /** io.legere.pdfiumandroid fallback (API 26-30, and 31-34 without the extension). Play artifact only. */
        PDFIUM,
        /**
         * No embedded-text backend in this artifact for the current device (the `free` flavor when
         * [availability] would be [PDFIUM]). The factory opens [NoEmbeddedTextProbe]; pages go to OCR.
         */
        NONE,
    }

    /**
     * [sExtensionVersion] is `SdkExtensions.getExtensionVersion(VERSION_CODES.S)` on API 31+, or 0 below that
     * (and 0 if the call throws).
     *
     * This is the *platform* gate, including PDFium as the fallback. It does not depend on the product flavor.
     * For the backend this artifact actually opens, use [resolved] or [PdfTextProbeFactory.kind].
     */
    fun availability(sdkInt: Int, sExtensionVersion: Int): Kind = when {
        sdkInt >= PDF_RENDERER_SDK -> Kind.PDF_RENDERER
        sdkInt >= S_EXTENSION_MIN_SDK && sExtensionVersion >= S_EXTENSION_MIN -> Kind.PDF_RENDERER_PREV
        else -> Kind.PDFIUM
    }

    /**
     * Backend this artifact will open for [sdkInt] / [sExtensionVersion].
     * When [hasPdfiumFallback] is false (the `free` flavor), [Kind.PDFIUM] is mapped to [Kind.NONE].
     * Added 2026-11-27; [availability] is unchanged.
     */
    fun resolved(sdkInt: Int, sExtensionVersion: Int, hasPdfiumFallback: Boolean): Kind {
        val kind = availability(sdkInt, sExtensionVersion)
        return if (kind == Kind.PDFIUM && !hasPdfiumFallback) Kind.NONE else kind
    }
}

/** Joins PdfPageTextContent-like fragments into a probe sample. Pure Kotlin, JVM-tested. */
object PdfPageTextMapper {
    fun sample(pageIndex: Int, widthPt: Float, heightPt: Float, fragments: List<String>, imageCoverage: Float? = null): PdfPageTextSample =
        PdfPageTextSample(pageIndex, PdfEmbeddedText.clean(fragments.joinToString("\n")), widthPt, heightPt, imageCoverage)
}

/**
 * Turns a text-layer verdict into an OCR plan. GOOD -> use the embedded text (no OCR). NONE / JUNK -> OCR the page.
 * A failed probe (no sample at all) is treated as "OCR everything".
 */
object PdfTextLayerGate {
    enum class PageSource { EMBEDDED_TEXT, OCR }

    fun sourceFor(assessment: PageTextAssessment): PageSource =
        if (assessment.verdict == TextLayerVerdict.GOOD) PageSource.EMBEDDED_TEXT else PageSource.OCR

    /**
     * Per-page plan for [pageCount] pages. Unsampled pages inherit the document verdict (HAS_TEXT -> embedded,
     * anything else -> OCR) so a short sample still decides the rest of a text-based book, and a scan is fully OCRed.
     */
    fun plan(pageCount: Int, document: DocumentTextAssessment): List<PageSource> {
        val byIndex = document.sampled.associate { it.pageIndex to sourceFor(it) }
        val fallback = when (document.verdict) {
            DocumentTextVerdict.HAS_TEXT -> PageSource.EMBEDDED_TEXT
            DocumentTextVerdict.SCANNED_NO_TEXT, DocumentTextVerdict.SCANNED_JUNK_TEXT, DocumentTextVerdict.MIXED ->
                PageSource.OCR
        }
        return (0 until pageCount).map { byIndex[it] ?: fallback }
    }

    fun ocrAll(pageCount: Int): List<PageSource> = List(pageCount) { PageSource.OCR }
}
