// :ocr/src/main/kotlin/app/ebook/ocr/OcrDocumentModel.kt
//
// The enriched, engine-independent document model produced by PageAssembler and consumed by the text mapper
// (TTS / Readium offsets), the review UI and the EPUB / searchable-PDF exporters. This is also the on-disk cache
// payload (kotlinx.serialization JSON, see cache/). Bump SCHEMA_VERSION on any incompatible change.
//
// Hierarchy:  OcrPage > OcrBlock > OcrParagraph > OcrLine > OcrWord
//
// Ordering contract:
//  * OcrPage.blocks is sorted by OcrBlock.readingOrder, which is 0..n-1 without gaps and covers EVERY block,
//    including headers/footers (they keep their natural spatial position, so they come first/last in a column band).
//    Filtering for speech is done by role (SpeechPolicy), never by deleting blocks, so the review UI can undo it.
//  * Paragraphs inside a block, lines inside a paragraph and words inside a line are in reading order by list order.
//  * Every OcrLine has at least one OcrWord. Engines that only give lines (PP-OCR) get synthesized words
//    (OcrWord.synthesized = true) with boxes split proportionally to character count.

package app.ebook.ocr

import kotlinx.serialization.Serializable

object OcrSchema {
    const val SCHEMA_VERSION: Int = 1

    /** Bump when layout package heuristics change in a way that alters output; part of the cache key. */
    const val PIPELINE_VERSION: Int = 1
}

@Serializable
enum class BlockRole {
    /** Running prose. */
    BODY,
    /** Chapter/section title. Spoken, exported as <h1>/<h2>. */
    HEADING,
    /** Running head at the top of the page. Not spoken. */
    HEADER,
    /** Running foot. Not spoken. */
    FOOTER,
    /** Folio / page number. Not spoken, but kept for page mapping. */
    PAGE_NUMBER,
    /** Footnote / endnote text on the page. Not spoken by default (SpeechPolicy.footnotes). */
    FOOTNOTE,
    /** Figure/table caption. Spoken by default. */
    CAPTION,
    /** Margin line numbers, stray marks, scanner artefacts. Never spoken. */
    OTHER,
}

@Serializable
data class EngineInfo(
    /** OcrEngine.id, e.g. "mlkit-v2". */
    val id: String,
    /** Library version from the build config / runtime; null if not available. */
    val version: String?,
    /** Model/script variant, e.g. "latin", "devanagari", "tessdata_fast:eng", "latin_PP-OCRv5_mobile_rec". */
    val variant: String? = null,
)

@Serializable
enum class BinarizeMode { NONE, OTSU_ADAPTIVE, SAUVOLA }

@Serializable
enum class DewarpMode { NONE, UVDOC_ONNX, PAGE_DEWARP_PORT }

/** Preprocessing actually applied before the pass that produced the page. Part of the cache key via [canonical]. */
@Serializable
data class PreprocessingParams(
    /** Rotation applied to straighten the page, degrees (positive = clockwise). null = none. */
    val deskewDegrees: Float? = null,
    val binarize: BinarizeMode = BinarizeMode.NONE,
    val backgroundNormalize: Boolean = false,
    val denoise: Boolean = false,
    val dewarp: DewarpMode = DewarpMode.NONE,
    /** Render/scale: source DPI used when rasterizing a PDF page, null for photos. */
    val renderDpi: Int? = null,
    /** Scale factor applied to the source before recognition (1.0 = none). */
    val scale: Float = 1f,
) {
    /** Deterministic string used in cache keys. Float formatting is locale independent. */
    fun canonical(): String = buildString {
        append("deskew=").append(deskewDegrees?.let { "%.2f".format(java.util.Locale.ROOT, it) } ?: "-")
        append(";bin=").append(binarize.name)
        append(";bgn=").append(if (backgroundNormalize) 1 else 0)
        append(";dn=").append(if (denoise) 1 else 0)
        append(";dw=").append(dewarp.name)
        append(";dpi=").append(renderDpi ?: "-")
        append(";sc=").append("%.3f".format(java.util.Locale.ROOT, scale))
    }

    val isIdentity: Boolean
        get() = deskewDegrees == null && binarize == BinarizeMode.NONE && !backgroundNormalize && !denoise &&
            dewarp == DewarpMode.NONE && scale == 1f
}

@Serializable
data class PageQuality(
    /** Character-weighted mean word (else line) confidence; null if the engine reports none. */
    val meanConfidence: Float?,
    /** Fraction of words (character-weighted) with confidence < 0.5; null if no confidences. */
    val lowConfidenceFraction: Float?,
    val wordCount: Int,
    val charCount: Int,
    val columnCount: Int,
    /** Median baseline angle of lines in degrees if the engine reported angles, else null. */
    val medianLineAngleDegrees: Float?,
    /** True if the review UI should flag the page (pipeline heuristic, thresholds in CORPUS.md). */
    val needsReview: Boolean,
)

@Serializable
data class OcrWord(
    val text: String,
    val box: OcrBox,
    val confidence: Float?,
    /** BCP-47 if known (inherited from the line when the engine reports per-line language). */
    val language: String?,
    val quad: OcrQuad? = null,
    /** True when produced by splitting a line (engine had no word level). Boxes are then approximate. */
    val synthesized: Boolean = false,
)

@Serializable
data class OcrLine(
    val text: String,
    val box: OcrBox,
    val confidence: Float?,
    val words: List<OcrWord>,
    val language: String?,
    val angleDegrees: Float? = null,
)

@Serializable
data class OcrParagraph(
    /** Index within the owning block (0-based). */
    val index: Int,
    val lines: List<OcrLine>,
    val box: OcrBox,
    /**
     * True when this paragraph is the continuation of the previous BODY paragraph in reading order, across a column
     * or page break (e.g. last paragraph of column 1 flows into column 2). The text mapper then joins them with a
     * space instead of a paragraph break, and de-hyphenates across the boundary.
     */
    val continuesPrevious: Boolean = false,
)

@Serializable
data class OcrBlock(
    /** Stable id within the document: "p{pageIndex}-b{readingOrder}". */
    val id: String,
    /** Unique 0..n-1 over the page. */
    val readingOrder: Int,
    val role: BlockRole,
    /** 0f..1f heuristic certainty of [role] (1.0 = decided by the document-level repeated-header model). */
    val roleConfidence: Float,
    val box: OcrBox,
    val paragraphs: List<OcrParagraph>,
    /** 0-based column among sibling columns of the same band, null when the block spans the full width. */
    val columnIndex: Int?,
) {
    val lines: List<OcrLine> get() = paragraphs.flatMap { it.lines }
}

@Serializable
data class OcrPage(
    val schemaVersion: Int = OcrSchema.SCHEMA_VERSION,
    /** 0-based index in the source document (PDF page, or image order). */
    val pageIndex: Int,
    val imageWidth: Int,
    val imageHeight: Int,
    /** Rotation that was applied to the stored image to make text upright (0/90/180/270). */
    val rotationDegrees: Int,
    val blocks: List<OcrBlock>,
    /** BCP-47 languages used/detected, dominant first. */
    val languages: List<String>,
    val engine: EngineInfo,
    val preprocessing: PreprocessingParams = PreprocessingParams(),
    val quality: PageQuality,
    /** [OcrSchema.PIPELINE_VERSION] at creation time. User edits are layered on top, never written into this base page. */
    val pipelineVersion: Int = OcrSchema.PIPELINE_VERSION,
) {
    /** Structural invariants; empty list = valid. Used by tests and by the cache loader (reject corrupt files). */
    fun validate(): List<String> {
        val problems = mutableListOf<String>()
        if (schemaVersion != OcrSchema.SCHEMA_VERSION) problems += "schemaVersion $schemaVersion != ${OcrSchema.SCHEMA_VERSION}"
        if (imageWidth <= 0 || imageHeight <= 0) problems += "non-positive image size"
        blocks.forEachIndexed { i, b ->
            if (b.readingOrder != i) problems += "block $i has readingOrder ${b.readingOrder}"
            if (b.id != "p$pageIndex-b$i") problems += "block $i has id ${b.id}"
            b.paragraphs.forEachIndexed { pi, p ->
                if (p.index != pi) problems += "block $i paragraph $pi has index ${p.index}"
                if (p.lines.isEmpty()) problems += "block $i paragraph $pi has no lines"
                p.lines.forEachIndexed { li, l ->
                    if (l.words.isEmpty()) problems += "block $i paragraph $pi line $li has no words"
                }
            }
        }
        return problems
    }

    /** Stable paragraph id usable as an XHTML id fragment: "p{page}-b{order}-q{paragraphIndex}". */
    fun paragraphId(block: OcrBlock, paragraph: OcrParagraph): String = "${block.id}-q${paragraph.index}"
}
