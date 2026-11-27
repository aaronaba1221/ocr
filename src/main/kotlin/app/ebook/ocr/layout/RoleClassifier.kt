// :ocr/src/main/kotlin/app/ebook/ocr/layout/RoleClassifier.kt
//
// Assigns a BlockRole to every paragraph draft of a page, and detects running headers/footers across a document.
//
// Safety principle: a wrong role silently removes text from the audiobook. So
//   * page numbers are removed on a single page (digits/roman numerals alone in the top/bottom band);
//   * HEADER / FOOTER are only assigned with document-level evidence (HeaderFooterModel built from many pages).
//     A single scanned page keeps its running head as BODY unless RoleParams.singlePageHeaders is enabled;
//   * every decision carries a roleConfidence and the review UI shows non-BODY roles so the user can flip them.
// Priority: PAGE_NUMBER > HEADER/FOOTER > OTHER (margin numerals, stray marks) > FOOTNOTE > CAPTION > HEADING > BODY.

package app.ebook.ocr.layout

import app.ebook.ocr.BlockRole
import app.ebook.ocr.OcrPageResult
import app.ebook.ocr.OcrRect
import app.ebook.ocr.RawLine
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max

data class RoleParams(
    val topBandFraction: Float = 0.12f,
    val bottomBandFraction: Float = 0.12f,
    val footnoteHeightRatio: Float = 0.88f,
    val headingHeightRatio: Float = 1.35f,
    /** Allow HEADER/FOOTER without a document model (isolated short line in the band). Off by default, see file header. */
    val singlePageHeaders: Boolean = false,
)

/** Paragraph candidate before roles are known. Geometry is in page pixels. */
data class ParagraphDraft(
    val lines: List<RawLine>,
    val box: OcrRect,
    val columnIndex: Int?,
    val columnCount: Int,
) {
    val text: String = lines.joinToString(" ") { it.text.trim() }.trim()
    val meanLineHeight: Float = lines.map { it.box.height.toFloat() }.average().toFloat()
    val meanConfidence: Float? =
        lines.mapNotNull { it.confidence }.takeIf { it.isNotEmpty() }?.average()?.toFloat()
}

data class RoleDecision(val role: BlockRole, val confidence: Float)

/** Document-level evidence for running headers/footers. Build with [RunningHeaderDetector]. */
data class HeaderFooterModel(
    val headerKeys: Set<String> = emptySet(),
    val footerKeys: Set<String> = emptySet(),
    /** Normalized y-centre bands (0..1) where a header / footer row occurs on most pages. */
    val headerBands: List<ClosedFloatingPointRange<Float>> = emptyList(),
    val footerBands: List<ClosedFloatingPointRange<Float>> = emptyList(),
) {
    fun isHeader(text: String, centerYNorm: Float): Boolean =
        RunningHeaderDetector.normalizeKey(text) in headerKeys || headerBands.any { centerYNorm in it }

    fun isFooter(text: String, centerYNorm: Float): Boolean =
        RunningHeaderDetector.normalizeKey(text) in footerKeys || footerBands.any { centerYNorm in it }
}

object RoleClassifier {
    private val PAGE_NUMBER = Regex(
        "^[\\[(\\-\u2013\u2014\\s]*(?:(?:page|p\\.|pp\\.|pag\\.|seite)\\s*)?(\\d{1,4}|[ivxlcdm]{1,6})[\\])\\-\u2013\u2014.\\s]*$",
        RegexOption.IGNORE_CASE,
    )
    private val FOOTNOTE_START = Regex("^\\s*(\\d{1,3}|[*\u2020\u2021\u00A7\u00B6])[\\s.)\\]]*\\S")
    private val CAPTION = Regex("^(fig(ure)?\\.?|table|tab\\.|plate|illustration|map)\\s*[\\dIVXLC]+", RegexOption.IGNORE_CASE)
    private val MARGIN_NUMERAL = Regex("^\\d{1,4}$")

    fun classify(
        drafts: List<ParagraphDraft>,
        pageWidth: Int,
        pageHeight: Int,
        model: HeaderFooterModel? = null,
        params: RoleParams = RoleParams(),
    ): List<RoleDecision> {
        if (drafts.isEmpty()) return emptyList()
        val allLines = drafts.flatMap { it.lines }
        val bodyH = ReadingOrderResolver.median(allLines.map { it.box.height.toFloat() }).coerceAtLeast(1f)
        val charW = ReadingOrderResolver.median(allLines.map { it.box.width.toFloat() / max(1, it.text.length) }).coerceAtLeast(1f)
        val out = ArrayList<RoleDecision>(drafts.size)
        var previousWasFootnote = false
        for ((index, d) in drafts.withIndex()) {
            val cy = d.box.centerY / pageHeight
            val inTop = cy < params.topBandFraction
            val inBottom = cy > 1f - params.bottomBandFraction
            val decision = when {
                (inTop || inBottom) && d.lines.size == 1 && PAGE_NUMBER.matches(d.text) ->
                    RoleDecision(BlockRole.PAGE_NUMBER, 0.9f)
                inTop && d.lines.size <= 2 && model?.isHeader(d.text, cy) == true ->
                    RoleDecision(BlockRole.HEADER, 1.0f)
                inBottom && d.lines.size <= 2 && model?.isFooter(d.text, cy) == true ->
                    RoleDecision(BlockRole.FOOTER, 1.0f)
                params.singlePageHeaders && inTop && isIsolatedShort(drafts, index, bodyH) ->
                    RoleDecision(BlockRole.HEADER, 0.5f)
                params.singlePageHeaders && inBottom && isIsolatedShort(drafts, index, bodyH) ->
                    RoleDecision(BlockRole.FOOTER, 0.5f)
                isMarginNumeral(d, charW) -> RoleDecision(BlockRole.OTHER, 0.7f)
                d.text.length <= 2 && d.text.none { it.isLetterOrDigit() } -> RoleDecision(BlockRole.OTHER, 0.6f)
                (d.meanConfidence ?: 1f) < 0.2f && d.text.length < 6 -> RoleDecision(BlockRole.OTHER, 0.5f)
                isFootnote(d, cy, bodyH, previousWasFootnote, params) -> RoleDecision(BlockRole.FOOTNOTE, 0.7f)
                CAPTION.containsMatchIn(d.text) && d.meanLineHeight <= 1.05f * bodyH && d.lines.size <= 4 ->
                    RoleDecision(BlockRole.CAPTION, 0.7f)
                isHeading(drafts, index, bodyH, params) -> RoleDecision(BlockRole.HEADING, 0.6f)
                else -> RoleDecision(BlockRole.BODY, 0.8f)
            }
            previousWasFootnote = decision.role == BlockRole.FOOTNOTE
            out += decision
        }
        return out
    }

    private fun isFootnote(d: ParagraphDraft, cy: Float, bodyH: Float, previousWasFootnote: Boolean, p: RoleParams): Boolean {
        if (cy < 0.5f) return false
        if (d.meanLineHeight > p.footnoteHeightRatio * bodyH) return false
        return previousWasFootnote || FOOTNOTE_START.containsMatchIn(d.text)
    }

    private fun isHeading(drafts: List<ParagraphDraft>, index: Int, bodyH: Float, p: RoleParams): Boolean {
        val d = drafts[index]
        if (d.lines.size > 3) return false
        if (d.meanLineHeight >= p.headingHeightRatio * bodyH) return true
        if (d.lines.size > 2 || d.text.length > 80) return false
        val letters = d.text.filter { it.isLetter() }
        if (letters.length < 3) return false
        val upperShare = letters.count { it.isUpperCase() }.toFloat() / letters.length
        if (upperShare < 0.8f) return false
        val above = drafts.getOrNull(index - 1)?.let { d.box.top - it.box.bottom }
        val below = drafts.getOrNull(index + 1)?.let { it.box.top - d.box.bottom }
        val needGap = 0.8f * bodyH
        return (above == null || above >= needGap) && (below == null || below >= needGap)
    }

    private fun isIsolatedShort(drafts: List<ParagraphDraft>, index: Int, bodyH: Float): Boolean {
        val d = drafts[index]
        if (d.lines.size > 2 || d.text.length > 80) return false
        val neighbour = drafts.withIndex().filter { it.index != index }.map { it.value }
        val gap = neighbour.minOfOrNull { n ->
            when {
                n.box.top >= d.box.bottom -> n.box.top - d.box.bottom
                d.box.top >= n.box.bottom -> d.box.top - n.box.bottom
                else -> 0
            }
        } ?: return true
        return gap >= bodyH
    }

    private fun isMarginNumeral(d: ParagraphDraft, charW: Float): Boolean =
        d.lines.all { MARGIN_NUMERAL.matches(it.text.trim()) } && d.box.width <= 8 * charW && d.columnCount >= 2
}

/** Builds a [HeaderFooterModel] from the raw OCR results of many pages of one document. */
object RunningHeaderDetector {

    /** Case/digit/punctuation-insensitive key of a header text. Empty when nothing alphabetic remains (page numbers). */
    fun normalizeKey(text: String): String =
        text.lowercase().filter { it.isLetter() || it.isWhitespace() }.trim().replace(Regex("\\s+"), " ")

    private data class Row(val key: String, val cy: Float, val top: Int, val bottom: Int) {
        val height: Int get() = bottom - top
    }

    /** Visual rows of a page (lines at the same height joined, e.g. "82" + "DRACULA"), top to bottom. */
    private fun pageRows(lines: List<RawLine>): List<Row> {
        val sorted = lines.filter { it.text.isNotBlank() }.sortedWith(compareBy({ it.box.centerY }, { it.box.left }))
        val groups = ArrayList<MutableList<RawLine>>()
        for (l in sorted) {
            val anchor = groups.lastOrNull()?.first()
            if (anchor != null && abs(l.box.centerY - anchor.box.centerY) <= 0.5f * max(l.box.height, anchor.box.height)) {
                groups.last() += l
            } else {
                groups += mutableListOf(l)
            }
        }
        return groups.map { g ->
            val text = g.sortedBy { it.box.left }.joinToString(" ") { it.text.trim() }
            Row(normalizeKey(text), g.map { it.box.centerY }.average().toFloat(), g.minOf { it.box.top }, g.maxOf { it.box.bottom })
        }
    }

    fun detect(pages: List<OcrPageResult>, params: RoleParams = RoleParams()): HeaderFooterModel {
        if (pages.size < 2) return HeaderFooterModel()
        val topKeyPages = HashMap<String, MutableSet<Int>>()
        val botKeyPages = HashMap<String, MutableSet<Int>>()
        val topBins = HashMap<Int, MutableSet<Int>>()
        val botBins = HashMap<Int, MutableSet<Int>>()
        pages.forEachIndexed { pi, page ->
            val rows = pageRows(page.blocks.flatMap { it.lines })
            rows.forEachIndexed { ri, r ->
                if (r.key.isEmpty()) return@forEachIndexed // pure page number
                val cyn = r.cy / page.imageHeight
                if (cyn < params.topBandFraction) {
                    topKeyPages.getOrPut(r.key) { HashSet() } += pi
                    // The positional signal requires the row to be set apart from the body by >= one row height,
                    // otherwise the first body line (same y on every page) would look like a running head.
                    val next = rows.getOrNull(ri + 1)
                    if (next != null && next.top - r.bottom >= r.height) topBins.getOrPut((cyn * 100).toInt()) { HashSet() } += pi
                } else if (cyn > 1f - params.bottomBandFraction) {
                    botKeyPages.getOrPut(r.key) { HashSet() } += pi
                    val prev = rows.getOrNull(ri - 1)
                    if (prev != null && r.top - prev.bottom >= r.height) botBins.getOrPut((cyn * 100).toInt()) { HashSet() } += pi
                }
            }
        }
        val n = pages.size
        val keyMin = max(3, ceil(0.2 * n).toInt())
        val keyMinSmall = max(2, ceil(0.4 * n).toInt())
        fun keys(m: Map<String, Set<Int>>): Set<String> =
            m.filter { (_, p) -> p.size >= keyMin || (n < 8 && p.size >= keyMinSmall) }.keys
        val binMin = max(3, ceil(0.6 * n).toInt())
        fun bands(m: Map<Int, Set<Int>>): List<ClosedFloatingPointRange<Float>> =
            m.filter { (_, p) -> p.size >= binMin }.keys.sorted().map { ((it - 1) / 100f)..((it + 2) / 100f) }
        return HeaderFooterModel(keys(topKeyPages), keys(botKeyPages), bands(topBins), bands(botBins))
    }
}
