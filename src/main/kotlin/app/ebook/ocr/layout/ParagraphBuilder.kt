// :ocr/src/main/kotlin/app/ebook/ocr/layout/ParagraphBuilder.kt
//
// Splits the ordered lines of one layout region into paragraphs from geometry and punctuation.
// A new paragraph starts when ANY of these holds (thresholds in ParagraphParams, calibrated on the corpus, see CORPUS.md):
//   * the vertical gap to the previous line is clearly larger than the region's usual line gap (block-style paragraphs);
//   * the line is indented (first-line indent) and the previous line ends a sentence;
//   * the previous line ends well before the right edge of the region and ends a sentence (last line of a paragraph).
// A previous line that ends with a hyphen never starts a new paragraph (unless the gap rule fires).
// Not handled: verse (each short line looks like a paragraph end only if it ends in punctuation), lists, tables.

package app.ebook.ocr.layout

import app.ebook.ocr.RawLine
import app.ebook.ocr.text.DeHyphenator
import kotlin.math.max

data class ParagraphParams(
    /** Gap larger than this many median line heights always starts a paragraph. */
    val gapLineHeights: Float = 0.8f,
    /** ...or larger than this multiple of the region's median line gap. */
    val gapVsMedianGap: Float = 1.8f,
    val indentCharWidths: Float = 1.5f,
    val shortEndCharWidths: Float = 6f,
)

object ParagraphBuilder {
    private const val SENTENCE_END = ".!?\u2026:\u3002\uFF01\uFF1F\u300D\u300F\u201D\u2019\"')]\u00BB"

    fun split(lines: List<RawLine>, params: ParagraphParams = ParagraphParams()): List<List<RawLine>> {
        if (lines.isEmpty()) return emptyList()
        if (lines.size == 1) return listOf(lines)
        val medH = ReadingOrderResolver.median(lines.map { it.box.height.toFloat() }).coerceAtLeast(1f)
        val charW = ReadingOrderResolver.median(lines.map { it.box.width.toFloat() / max(1, it.text.length) }).coerceAtLeast(1f)
        val gaps = lines.zipWithNext { a, b -> (b.box.top - a.box.bottom).toFloat() }.filter { it >= 0f }
        val medGap = if (gaps.isEmpty()) 0f else ReadingOrderResolver.median(gaps)
        val left = percentile(lines.map { it.box.left.toFloat() }, 0.2f)
        val right = percentile(lines.map { it.box.right.toFloat() }, 0.8f)
        val gapLimit = max(params.gapLineHeights * medH, params.gapVsMedianGap * medGap)

        val paragraphs = ArrayList<MutableList<RawLine>>()
        paragraphs += mutableListOf(lines.first())
        for (i in 1 until lines.size) {
            val prev = lines[i - 1]
            val line = lines[i]
            val gap = (line.box.top - prev.box.bottom).toFloat()
            val prevEnds = endsSentence(prev.text)
            val prevHyphen = DeHyphenator.endsWithHyphen(prev.text.trimEnd())
            val indented = line.box.left - left >= params.indentCharWidths * charW
            val prevShort = right - prev.box.right >= params.shortEndCharWidths * charW
            val startNew = gap > gapLimit ||
                (!prevHyphen && indented && prevEnds) ||
                (!prevHyphen && prevShort && prevEnds)
            if (startNew) paragraphs += mutableListOf(line) else paragraphs.last() += line
        }
        return paragraphs
    }

    fun endsSentence(text: String): Boolean {
        val c = text.trimEnd().lastOrNull() ?: return false
        return c in SENTENCE_END
    }

    internal fun percentile(values: List<Float>, p: Float): Float {
        if (values.isEmpty()) return 0f
        val s = values.sorted()
        val idx = ((s.size - 1) * p).toInt().coerceIn(0, s.size - 1)
        return s[idx]
    }
}
