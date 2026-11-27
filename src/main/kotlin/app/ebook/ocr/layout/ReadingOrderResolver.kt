// :ocr/src/main/kotlin/app/ebook/ocr/layout/ReadingOrderResolver.kt
//
// Reading-order reconstruction from LINE boxes (engine block structure is only a hint and never trusted:
// the benchmark showed line-level engines (PP-OCRv5) interleave two-column pages, CER 74-77% on p04-p06 while
// bag-of-words F1 stayed ~94%, i.e. the characters were right and the order was wrong).
//
// Algorithm: recursive XY-cut with a column-first bias.
//   1. EDGE CUT   - a very large vertical gap (>= bigRowGap) that isolates a thin band at the top/bottom of the region
//                   (running head, footer band, footnote band) is cut first, so header fragments can never be pulled
//                   into a column by the gutter search.
//   2. COLUMN CUT - project line x-extents; every gap >= gutter splits the region into columns (left to right, or right
//                   to left); columns with fewer than minLinesPerColumn lines are merged back (margin numerals, stray
//                   marks). Tried BEFORE ordinary horizontal cuts: in a two-column page both columns often have a
//                   paragraph break at the same height, and a horizontal-first cut would interleave the columns.
//   3. ROW CUT    - y-gap >= rowGap splits the region into bands, top to bottom.
//   4. WEAK CUT   - a smaller y-gap (>= weakRowGap) is accepted if one side then splits into columns (a title that
//                   sits closer to the columns than rowGap, spanning both).
//   5. LEAF       - lines sorted top to bottom; fragments on the same visual row are ordered left to right.
//
// Limits: vertical (tategaki) CJK, tables, text wrapped around figures and L-shaped regions are not handled
// (flagged in DESIGN.md section 2.4). Complexity is O(n log n * depth) with n <= a few hundred lines.

package app.ebook.ocr.layout

import app.ebook.ocr.OcrRect
import app.ebook.ocr.RawLine
import kotlin.math.max
import kotlin.math.roundToInt

data class ReadingOrderParams(
    val minGutterLineHeights: Float = 1.0f,
    val minGutterPageFraction: Float = 0.02f,
    val minLinesPerColumn: Int = 3,
    val bigRowGapLineHeights: Float = 2.2f,
    val minRowGapLineHeights: Float = 1.6f,
    val weakRowGapLineHeights: Float = 0.5f,
    /** An edge cut is only taken if one side has at most this many lines or lies in the outer [edgeFraction] of the page. */
    val maxEdgeLines: Int = 3,
    val edgeFraction: Float = 0.12f,
    val maxDepth: Int = 8,
    val rightToLeft: Boolean = false,
)

/** A group of lines in reading order. [columnIndex] is null when the region is not part of a multi-column split. */
data class LayoutRegion(
    val lines: List<RawLine>,
    val box: OcrRect,
    val columnIndex: Int?,
    val columnCount: Int,
)

class ReadingOrderResolver(private val params: ReadingOrderParams = ReadingOrderParams()) {

    private class Ctx(
        val pageWidth: Int,
        val pageHeight: Int,
        val gutter: Int,
        val bigGap: Int,
        val rowGap: Int,
        val weakGap: Int,
    )

    fun resolve(lines: List<RawLine>, pageWidth: Int, pageHeight: Int): List<LayoutRegion> {
        val usable = lines.filter { it.box.width > 0 && it.box.height > 0 && it.text.isNotBlank() }
        if (usable.isEmpty()) return emptyList()
        val medH = median(usable.map { it.box.height.toFloat() })
        val ctx = Ctx(
            pageWidth = pageWidth,
            pageHeight = pageHeight,
            gutter = max((params.minGutterLineHeights * medH).roundToInt(), (params.minGutterPageFraction * pageWidth).roundToInt()),
            bigGap = (params.bigRowGapLineHeights * medH).roundToInt(),
            rowGap = (params.minRowGapLineHeights * medH).roundToInt(),
            weakGap = max(1, (params.weakRowGapLineHeights * medH).roundToInt()),
        )
        val out = ArrayList<LayoutRegion>()
        cut(usable, ctx, depth = 0, columnIndex = null, columnCount = 1, out = out)
        return out
    }

    private fun cut(lines: List<RawLine>, ctx: Ctx, depth: Int, columnIndex: Int?, columnCount: Int, out: MutableList<LayoutRegion>) {
        if (lines.size <= 1 || depth >= params.maxDepth) {
            out += leaf(lines, columnIndex, columnCount)
            return
        }
        edgeCut(lines, ctx)?.let { (upper, lower) ->
            cut(upper, ctx, depth + 1, columnIndex, columnCount, out)
            cut(lower, ctx, depth + 1, columnIndex, columnCount, out)
            return
        }
        val columns = columnGroups(lines, ctx)
        if (columns.size >= 2) {
            val ordered = if (params.rightToLeft) columns.reversed() else columns
            ordered.forEachIndexed { i, group -> cut(group, ctx, depth + 1, i, ordered.size, out) }
            return
        }
        val bands = rowGroups(lines, ctx.rowGap)
        if (bands.size >= 2) {
            bands.forEach { cut(it, ctx, depth + 1, columnIndex, columnCount, out) }
            return
        }
        weakCut(lines, ctx)?.let { (upper, lower) ->
            cut(upper, ctx, depth + 1, columnIndex, columnCount, out)
            cut(lower, ctx, depth + 1, columnIndex, columnCount, out)
            return
        }
        out += leaf(lines, columnIndex, columnCount)
    }

    /** Splits [lines] at every x-gap >= gutter; merges groups that are too small. Returns a single group if no cut. */
    private fun columnGroups(lines: List<RawLine>, ctx: Ctx): List<List<RawLine>> {
        val sorted = lines.sortedBy { it.box.left }
        val groups = ArrayList<MutableList<RawLine>>()
        val ends = ArrayList<Int>() // right extent of each group
        val starts = ArrayList<Int>()
        for (line in sorted) {
            if (groups.isNotEmpty() && line.box.left - ends.last() < ctx.gutter) {
                groups.last() += line
                ends[ends.lastIndex] = max(ends.last(), line.box.right)
            } else {
                groups += mutableListOf(line)
                starts += line.box.left
                ends += line.box.right
            }
        }
        // Merge undersized groups into the neighbour across the narrower gap.
        while (groups.size > 1) {
            val smallest = groups.indices.minByOrNull { groups[it].size } ?: break
            if (groups[smallest].size >= params.minLinesPerColumn) break
            val gapLeft = if (smallest > 0) starts[smallest] - ends[smallest - 1] else Int.MAX_VALUE
            val gapRight = if (smallest < groups.lastIndex) starts[smallest + 1] - ends[smallest] else Int.MAX_VALUE
            val into = if (gapLeft <= gapRight) smallest - 1 else smallest + 1
            val lo = minOf(into, smallest)
            val hi = maxOf(into, smallest)
            groups[lo].addAll(groups[hi])
            ends[lo] = max(ends[lo], ends[hi])
            starts[lo] = minOf(starts[lo], starts[hi])
            groups.removeAt(hi)
            starts.removeAt(hi)
            ends.removeAt(hi)
        }
        return groups
    }

    /** Splits at every y-gap >= [gap], top to bottom. */
    private fun rowGroups(lines: List<RawLine>, gap: Int): List<List<RawLine>> {
        val sorted = lines.sortedBy { it.box.top }
        val bands = ArrayList<MutableList<RawLine>>()
        var bottom = Int.MIN_VALUE
        for (line in sorted) {
            if (bands.isNotEmpty() && line.box.top - bottom >= gap) {
                bands += mutableListOf(line)
                bottom = line.box.bottom
            } else {
                if (bands.isEmpty()) bands += mutableListOf(line) else bands.last() += line
                bottom = max(bottom, line.box.bottom)
            }
        }
        return bands
    }

    private fun edgeCut(lines: List<RawLine>, ctx: Ctx): Pair<List<RawLine>, List<RawLine>>? {
        val bands = rowGroups(lines, ctx.bigGap)
        if (bands.size < 2) return null
        // Pick the first band boundary that isolates a thin or page-edge band.
        var upperCount = 0
        for (i in 0 until bands.lastIndex) {
            upperCount += bands[i].size
            val lowerCount = lines.size - upperCount
            val boundaryY = bands[i].maxOf { it.box.bottom }
            val nearEdge = boundaryY < ctx.pageHeight * params.edgeFraction || boundaryY > ctx.pageHeight * (1f - params.edgeFraction)
            if (upperCount <= params.maxEdgeLines || lowerCount <= params.maxEdgeLines || nearEdge) {
                val upper = bands.subList(0, i + 1).flatten()
                val lower = bands.subList(i + 1, bands.size).flatten()
                return upper to lower
            }
        }
        return null
    }

    private fun weakCut(lines: List<RawLine>, ctx: Ctx): Pair<List<RawLine>, List<RawLine>>? {
        val bands = rowGroups(lines, ctx.weakGap)
        if (bands.size < 2) return null
        for (i in 0 until bands.lastIndex) {
            val upper = bands.subList(0, i + 1).flatten()
            val lower = bands.subList(i + 1, bands.size).flatten()
            if (columnGroups(upper, ctx).size >= 2 || columnGroups(lower, ctx).size >= 2) return upper to lower
        }
        return null
    }

    private fun leaf(lines: List<RawLine>, columnIndex: Int?, columnCount: Int): LayoutRegion {
        val byCenter = lines.sortedWith(compareBy<RawLine>({ it.box.centerY }, { it.box.left }))
        val rows = ArrayList<MutableList<RawLine>>()
        for (line in byCenter) {
            val row = rows.lastOrNull()
            val anchor = row?.first()?.box
            val overlap = if (anchor == null) 0f else {
                line.box.verticalOverlap(anchor).toFloat() / minOf(line.box.height, anchor.height).coerceAtLeast(1)
            }
            if (row != null && overlap > SAME_ROW_OVERLAP) row += line else rows += mutableListOf(line)
        }
        val ordered = rows.flatMap { row ->
            if (params.rightToLeft) row.sortedByDescending { it.box.right } else row.sortedBy { it.box.left }
        }
        val box = OcrRect.enclosing(ordered.map { it.box }) ?: OcrRect(0, 0, 0, 0)
        return LayoutRegion(ordered, box, columnIndex, columnCount)
    }

    companion object {
        private const val SAME_ROW_OVERLAP = 0.5f

        internal fun median(values: List<Float>): Float {
            if (values.isEmpty()) return 0f
            val s = values.sorted()
            val mid = s.size / 2
            return if (s.size % 2 == 1) s[mid] else (s[mid - 1] + s[mid]) / 2f
        }
    }
}
