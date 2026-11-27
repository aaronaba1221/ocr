// :ocr/src/main/kotlin/app/ebook/ocr/pdf/TextLayerAssessor.kt
//
// Decides whether a PDF page has a usable text layer, a junk one (bad earlier OCR, broken font encoding), or none.
// Pure Kotlin on a text sample, so it is unit-testable; getting the sample is the job of a PdfTextProbe:
//   * PdfRendererTextProbe     - PdfRenderer.Page.getTextContents(): API 35+ (docs, 2026-11-27).
//   * PdfRendererPreVTextProbe - PdfRendererPreV.Page.getTextContents(): API 31-34 when S Extensions >= 13
//                                (not API 30: S extensions start at API 31). Docs, 2026-11-27.
//   * PdfiumTextProbe          - play only: fallback for API 26-30 and 31-34 without the extension
//                                (io.legere:pdfiumandroid:2.0.3, Apache-2.0, stable, playImplementation).
//   * NoEmbeddedTextProbe      - free only, same API range: platform PdfRenderer for page count, empty text
//                                so the assessor returns NONE and the page is OCRed.
//   * probe failed to open     - PdfTextLayerGate.ocrAll (OCR every page).
//
// Heuristic thresholds are starting values (UNVERIFIED on real files). CORPUS.md calls for a labelled set of PDFs
// (good text, no text, watermark-only, bad-OCR-layer, broken-ToUnicode) to calibrate them.

package app.ebook.ocr.pdf

import kotlin.math.ceil

enum class TextLayerVerdict { GOOD, JUNK, NONE }

data class PdfPageTextSample(
    val pageIndex: Int,
    val text: String,
    val widthPt: Float,
    val heightPt: Float,
    /** Share of the page area covered by image objects (0..1) if known, e.g. from getImageContents() bounds. */
    val imageCoverage: Float? = null,
)

data class TextLayerParams(
    /** Fewer non-space characters than this = no text. */
    val minChars: Int = 25,
    /** A full-page image with fewer than this many characters is a scan with a watermark/stamp, not a text page. */
    val watermarkMaxChars: Int = 150,
    val watermarkImageCoverage: Float = 0.8f,
    val minLetterRatio: Float = 0.5f,
    val maxBadCharRatio: Float = 0.03f,
    val maxStrayLetterRatio: Float = 0.35f,
    val maxVowellessRatio: Float = 0.4f,
    /** Token statistics need at least this many tokens to be meaningful. */
    val minTokensForTokenStats: Int = 20,
)

data class PageTextAssessment(
    val pageIndex: Int,
    val verdict: TextLayerVerdict,
    val nonSpaceChars: Int,
    /** Non-space characters per 1000 pt^2 (informational; ~5-7 for a dense Letter page). */
    val density: Float,
    val letterRatio: Float,
    val badCharRatio: Float,
    val strayLetterRatio: Float,
    val vowellessRatio: Float,
    val reason: String,
)

enum class DocumentTextVerdict {
    /** Text layer is usable for most sampled pages: skip OCR, extract text. */
    HAS_TEXT,
    /** Mostly images without text: OCR everything. */
    SCANNED_NO_TEXT,
    /** There is text, but it is garbage (old OCR / broken encoding): re-OCR and ignore the layer. */
    SCANNED_JUNK_TEXT,
    /** No clear majority: decide per page with [TextLayerAssessor.assessPage] at job time. */
    MIXED,
}

data class DocumentTextAssessment(
    val verdict: DocumentTextVerdict,
    val sampled: List<PageTextAssessment>,
    val goodShare: Float,
)

interface PdfTextProbe : AutoCloseable {
    val pageCount: Int
    suspend fun sample(pageIndex: Int): PdfPageTextSample
    override fun close() {}
}

object TextLayerAssessor {
    private val VOWELS = "aeiouyàáâäãåæèéêëìíîïòóôöõøùúûüýœ"

    fun assessPage(sample: PdfPageTextSample, p: TextLayerParams = TextLayerParams()): PageTextAssessment {
        val nonSpace = sample.text.count { !it.isWhitespace() }
        val area = (sample.widthPt * sample.heightPt).coerceAtLeast(1f)
        val density = nonSpace / (area / 1000f)
        fun result(v: TextLayerVerdict, reason: String, letters: Float = 0f, bad: Float = 0f, stray: Float = 0f, vowelless: Float = 0f) =
            PageTextAssessment(sample.pageIndex, v, nonSpace, density, letters, bad, stray, vowelless, reason)

        if (nonSpace < p.minChars) return result(TextLayerVerdict.NONE, "only $nonSpace non-space characters")
        val cover = sample.imageCoverage
        if (cover != null && cover >= p.watermarkImageCoverage && nonSpace < p.watermarkMaxChars) {
            return result(TextLayerVerdict.NONE, "full-page image with only $nonSpace characters (stamp/watermark)")
        }
        val letters = sample.text.count { it.isLetter() }
        val bad = sample.text.count { isBadChar(it) }
        val letterRatio = letters.toFloat() / nonSpace
        val badRatio = bad.toFloat() / nonSpace
        val tokens = sample.text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        var stray = 0f
        var vowelless = 0f
        if (tokens.size >= p.minTokensForTokenStats) {
            // Single letters other than the common one-letter words suggest "T h e" glyph-by-glyph extraction.
            val singles = tokens.count { it.length == 1 && it[0].isLetter() && it[0].lowercaseChar() !in "aio" }
            stray = singles.toFloat() / tokens.size
            val latinTokens = tokens.filter { t -> t.length >= 4 && t.all { it.isLetter() } && t.all { it.code < 0x250 } }
            if (latinTokens.size >= p.minTokensForTokenStats / 2) {
                vowelless = latinTokens.count { t -> t.none { it.lowercaseChar() in VOWELS } }.toFloat() / latinTokens.size
            }
        }
        return when {
            badRatio > p.maxBadCharRatio ->
                result(TextLayerVerdict.JUNK, "%.1f%% replacement/private-use/control characters".format(badRatio * 100), letterRatio, badRatio, stray, vowelless)
            letterRatio < p.minLetterRatio ->
                result(TextLayerVerdict.JUNK, "letter ratio %.2f".format(letterRatio), letterRatio, badRatio, stray, vowelless)
            stray > p.maxStrayLetterRatio ->
                result(TextLayerVerdict.JUNK, "%.0f%% stray single-letter tokens".format(stray * 100), letterRatio, badRatio, stray, vowelless)
            vowelless > p.maxVowellessRatio ->
                result(TextLayerVerdict.JUNK, "%.0f%% vowel-less tokens (wrong font mapping?)".format(vowelless * 100), letterRatio, badRatio, stray, vowelless)
            else -> result(TextLayerVerdict.GOOD, "ok", letterRatio, badRatio, stray, vowelless)
        }
    }

    private fun isBadChar(c: Char): Boolean =
        c == '\uFFFD' || c in '\uE000'..'\uF8FF' || (c.isISOControl() && c != '\n' && c != '\r' && c != '\t')

    /** Evenly spaced page indices including the first and last page; deterministic. */
    fun samplePageIndices(pageCount: Int, maxSamples: Int = 12): List<Int> {
        if (pageCount <= 0) return emptyList()
        if (pageCount <= maxSamples) return (0 until pageCount).toList()
        val step = (pageCount - 1).toDouble() / (maxSamples - 1)
        return (0 until maxSamples).map { ceil(it * step).toInt().coerceAtMost(pageCount - 1) }.distinct()
    }

    /**
     * Blank or illustration-only pages inside a text book are NONE too, so pages with NONE are ignored for the vote when
     * most other sampled pages are GOOD; they only count when the whole sample is image-only.
     */
    fun assessDocument(samples: List<PdfPageTextSample>, p: TextLayerParams = TextLayerParams()): DocumentTextAssessment {
        val assessed = samples.map { assessPage(it, p) }
        if (assessed.isEmpty()) return DocumentTextAssessment(DocumentTextVerdict.SCANNED_NO_TEXT, emptyList(), 0f)
        val good = assessed.count { it.verdict == TextLayerVerdict.GOOD }
        val junk = assessed.count { it.verdict == TextLayerVerdict.JUNK }
        val none = assessed.count { it.verdict == TextLayerVerdict.NONE }
        val goodShare = good.toFloat() / assessed.size
        val verdict = when {
            good >= 0.6f * assessed.size -> DocumentTextVerdict.HAS_TEXT
            // Mostly blank/illustration pages but the rest are good: a text book with plates, not a scan.
            good > 0 && good >= assessed.size - none && junk == 0 && good >= 0.3f * assessed.size -> DocumentTextVerdict.HAS_TEXT
            none >= 0.6f * assessed.size -> DocumentTextVerdict.SCANNED_NO_TEXT
            junk >= 0.6f * assessed.size -> DocumentTextVerdict.SCANNED_JUNK_TEXT
            else -> DocumentTextVerdict.MIXED
        }
        return DocumentTextAssessment(verdict, assessed, goodShare)
    }
}
