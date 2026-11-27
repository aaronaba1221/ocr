// :ocr/src/main/kotlin/app/ebook/ocr/tesseract/TessResultMapper.kt
//
// Pure mapping from Tesseract's word iteration to the engine contract (RawBlock > RawLine > RawWord), plus the
// column hint OcrPageRouter consumes. JVM-tested with synthetic words.

package app.ebook.ocr.tesseract

import app.ebook.ocr.BlockKind
import app.ebook.ocr.OcrRect
import app.ebook.ocr.PageColumnClass
import app.ebook.ocr.RawBlock
import app.ebook.ocr.RawLine
import app.ebook.ocr.RawWord
import kotlin.math.roundToInt

object TessResultMapper {

    /** Tesseract confidence 0..100 -> 0f..1f; negative or NaN = "not reported" -> null (never fabricate 1.0). */
    fun confidence(raw: Float): Float? = if (raw.isNaN() || raw < 0f) null else (raw / 100f).coerceIn(0f, 1f)

    /**
     * Groups [words] (Tesseract iteration order) into blocks and lines, scaling boxes from prepared-image pixels back to
     * the caller's upright pixels ([scale] = prepared / upright). [readingOrderIndex] = Tesseract's block order, which
     * kept column order on all three two-column benchmark pages (PSM 3); the pipeline still re-checks it.
     * Words below [minConfidence] are dropped; lines left without words are dropped; empty blocks are dropped.
     */
    fun map(words: List<TessWord>, scale: Float, imageWidth: Int, imageHeight: Int, wantWords: Boolean, minConfidence: Float?): List<RawBlock> {
        require(scale > 0f) { "scale must be positive" }
        fun px(r: OcrRect): OcrRect {
            val inv = 1f / scale
            return OcrRect.ofCorners(
                (r.left * inv).roundToInt().coerceIn(0, imageWidth), (r.top * inv).roundToInt().coerceIn(0, imageHeight),
                (r.right * inv).roundToInt().coerceIn(0, imageWidth), (r.bottom * inv).roundToInt().coerceIn(0, imageHeight),
            )
        }
        val blocks = ArrayList<RawBlock>()
        var order = 0
        for ((_, blockWords) in words.groupBy { it.blockIndex }.toSortedMap()) {
            val lines = ArrayList<RawLine>()
            for ((_, lineWords) in blockWords.groupBy { it.lineIndex }.toSortedMap()) {
                val kept = lineWords.filter { w ->
                    w.text.isNotBlank() && (minConfidence == null || (confidence(w.confidence) ?: 1f) >= minConfidence)
                }
                if (kept.isEmpty()) continue
                val raw = kept.map { w -> RawWord(w.text.trim(), px(w.box), confidence(w.confidence)) }
                lines += RawLine(
                    text = raw.joinToString(" ") { it.text },
                    box = px(lineWords.first().lineBox).takeUnless { it.isEmpty } ?: (OcrRect.enclosing(raw.map { it.box }) ?: OcrRect(0, 0, 0, 0)),
                    confidence = confidence(lineWords.first().lineConfidence) ?: meanOf(raw.mapNotNull { it.confidence }),
                    words = if (wantWords) raw else emptyList(),
                    language = "en", // v1 English only (OcrLanguagePolicy); Tesseract does not report per-line language.
                )
            }
            if (lines.isEmpty()) continue
            blocks += RawBlock(
                readingOrderIndex = order++,
                box = px(blockWords.first().blockBox).takeUnless { it.isEmpty } ?: (OcrRect.enclosing(lines.map { it.box }) ?: OcrRect(0, 0, 0, 0)),
                lines = lines,
                kind = BlockKind.TEXT,
                confidence = meanOf(lines.mapNotNull { it.confidence }),
            )
        }
        return blocks
    }

    private fun meanOf(v: List<Float>): Float? = if (v.isEmpty()) null else v.average().toFloat()

    /**
     * Column hint from Tesseract's layout analysis, for [app.ebook.ocr.PageColumnClassifier] / OcrPageRouter: MULTI when
     * at least two text blocks with >= [minLines] lines each overlap vertically by >= half the shorter one and are
     * horizontally disjoint (side by side). Used to label the page for the post-OCR check and the ML Kit re-route.
     */
    fun columnClass(blocks: List<RawBlock>, minLines: Int = 3): PageColumnClass {
        val body = blocks.filter { it.lines.size >= minLines && !it.box.isEmpty }
        for (i in body.indices) for (j in i + 1 until body.size) {
            val a = body[i].box
            val b = body[j].box
            val vOverlap = a.verticalOverlap(b)
            val sideBySide = a.horizontalOverlap(b) == 0
            if (sideBySide && vOverlap * 2 >= minOf(a.height, b.height)) return PageColumnClass.MULTI
        }
        return PageColumnClass.SINGLE
    }
}
