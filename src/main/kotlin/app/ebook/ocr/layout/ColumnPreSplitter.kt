// :ocr/src/main/kotlin/app/ebook/ocr/layout/ColumnPreSplitter.kt
//
// Gutter-aware column PRE-split: runs on the page IMAGE before OCR, so engines whose detector boxes bridge a narrow gutter
// (PP-OCRv5/v6 on ONNX Runtime: ~74-77% CER on the three two-column benchmark pages with correct words, wrong order) never
// see two columns at once. Port of /workspace/ocr-bench/tools/colsplit.py (the benchmark's own heuristic; with it PP-OCRv5
// mobile went from 74.2 / 77.3 % to 1.3 / 1.6 % strict CER on p04 / p05, see /workspace/ocr-bench/REPORT.md section 4).
//
// Why this is separate from ReadingOrderResolver: the resolver reorders LINES that the engine already separated. The
// benchmark tried a line-level XY-cut over PP-OCR boxes and it did not help because the boxes already span the gutter
// (REPORT.md section 3). The resolver stays as the second defence for engines whose lines are right but unordered (ML Kit
// block order, Tesseract blocks); this class is the first defence for engines whose lines are wrong.
//
// Algorithm (identical to colsplit.py, parameters expressed as fractions so they do not depend on image size):
//   1. Binarize (Otsu, dark ink) into an InkMap. The Android adapter downsamples to ~1000 px width first.
//   2. Text bands = runs of rows with ink in more than rowInkFraction of the width (page-edge shadows ignored via edgeMargin);
//      gaps shorter than bandGapFraction of the height are merged.
//   3. Fewer than two bands: one crop. A first band that ends in the top headerMaxY of the page is a running head: the body
//      starts below it, otherwise at the first band.
//   4. Vertical ink profile of the body; "quiet" columns (< quietFraction of the peak) inside the central search window form
//      runs of at least minQuietRun columns; the widest run is the gutter candidate. Narrower than minGutterFraction of the
//      width: not two columns.
//   5. A column rule between the columns (a second quiet run within ruleDistanceFraction of the gutter) is cut out: the left
//      crop ends in the middle of the left run and the right crop starts in the middle of the right run.
//   6. Both sides must carry at least minInkBalance of the other side's ink, else one crop.
//   Output in reading order: [header band (full width)], left column, right column. Crops are in InkMap coordinates; use
//   scaled() to map them to the real bitmap.
//
// Measured limit on the benchmark's own pages (JVM test PreSplitTest, full-resolution scans): this port reproduces colsplit.py
// exactly (p04 and p05 split with identical crop edges, the other ten pages whole) and therefore ALSO misses p06 (dense EB1911
// two-column page with formulas and a figure: the gutter's least-inked column still carries 7.2 % of the busiest column's ink).
// An occupancy-based "quiet" rule (column inked on < q of the body height) was tried: no q separates p06 from the
// single-column pages (q = 0.06 splits only p04/p05; q = 0.08 splits p06 but also p07 and p09; q >= 0.10 splits most pages).
// So p06-like pages need another defence: see DESIGN.md 2.4 (interleave detection after OCR, then re-OCR per half, or a
// Tesseract fallback for pages the splitter cannot cut). Do not tune this heuristic further on 12 pages.
//
// Known limits (all UNVERIFIED beyond the 3 benchmark pages): two columns only (no 3+ columns, no one-column-over-two-column
// pages with the transition mid-page, no full-width figures crossing the gutter, no side-by-side tables, no marginal notes).
// A page that is a full-width title followed by two columns is handled (header band rule) only when the title is the FIRST band
// in the top 12%; ReadingOrderResolver's edge cut handles the general case on the line level afterwards.

package app.ebook.ocr.layout

import app.ebook.ocr.OcrRect

/** Binary ink image: ink[y * width + x] is true for dark (text) pixels. */
class InkMap(val width: Int, val height: Int, val ink: BooleanArray) {
    init {
        require(width > 0 && height > 0) { "empty InkMap" }
        require(ink.size == width * height) { "ink size ${ink.size} != $width x $height" }
    }

    fun at(x: Int, y: Int): Boolean = ink[y * width + x]

    companion object {
        /** Otsu threshold on 8-bit luminance (0 = black), ink = pixel <= threshold (cv2.THRESH_BINARY_INV + THRESH_OTSU). */
        fun fromLuminance(lum: IntArray, width: Int, height: Int): InkMap {
            require(lum.size == width * height) { "luminance size mismatch" }
            val hist = IntArray(256)
            for (v in lum) hist[v.coerceIn(0, 255)]++
            val total = lum.size.toDouble()
            var sumAll = 0.0
            for (i in 0..255) sumAll += i * hist[i].toDouble()
            var wB = 0.0
            var sumB = 0.0
            var best = -1.0
            var threshold = 127
            for (t in 0..255) {
                wB += hist[t]
                if (wB == 0.0) continue
                val wF = total - wB
                if (wF == 0.0) break
                sumB += t * hist[t].toDouble()
                val mB = sumB / wB
                val mF = (sumAll - sumB) / wF
                val between = wB * wF * (mB - mF) * (mB - mF)
                if (between > best) {
                    best = between
                    threshold = t
                }
            }
            return InkMap(width, height, BooleanArray(lum.size) { lum[it].coerceIn(0, 255) <= threshold })
        }
    }
}

data class PreSplitParams(
    val edgeMargin: Float = 0.08f,
    val rowInkFraction: Float = 0.02f,
    val bandGapFraction: Float = 0.007f,
    val headerMaxY: Float = 0.12f,
    val searchLo: Float = 0.35f,
    val searchHi: Float = 0.65f,
    val quietFraction: Float = 0.02f,
    /** colsplit.py: 3 px at 1920 px page width. */
    val minQuietRunFraction: Float = 3f / 1920f,
    val minGutterFraction: Float = 0.004f,
    /** colsplit.py: 40 px at 1920 px page width. */
    val ruleDistanceFraction: Float = 40f / 1920f,
    val minInkBalance: Float = 0.25f,
)

enum class CropKind { WHOLE_PAGE, HEADER_BAND, LEFT_COLUMN, RIGHT_COLUMN }

data class PageCrop(val kind: CropKind, val rect: OcrRect) {
    /** Maps this crop from InkMap coordinates to a bitmap of [width] x [height] (clamped, never empty). */
    fun scaled(fromWidth: Int, fromHeight: Int, width: Int, height: Int): PageCrop {
        val sx = width.toDouble() / fromWidth
        val sy = height.toDouble() / fromHeight
        val l = (rect.left * sx).toInt().coerceIn(0, width - 1)
        val t = (rect.top * sy).toInt().coerceIn(0, height - 1)
        val r = (rect.right * sx).toInt().coerceIn(l + 1, width)
        val b = (rect.bottom * sy).toInt().coerceIn(t + 1, height)
        return PageCrop(kind, OcrRect(l, t, r, b))
    }
}

object ColumnPreSplitter {
    fun split(map: InkMap, p: PreSplitParams = PreSplitParams()): List<PageCrop> {
        val w = map.width
        val h = map.height
        val whole = listOf(PageCrop(CropKind.WHOLE_PAGE, OcrRect(0, 0, w, h)))
        val xa = (p.edgeMargin * w).toInt()
        val xb = (w - p.edgeMargin * w).toInt()
        if (xb - xa < 8 || h < 8) return whole

        val rowInk = BooleanArray(h) { y ->
            var n = 0
            for (x in xa until xb) if (map.at(x, y)) n++
            n > p.rowInkFraction * w
        }
        val bands = mutableListOf<IntRange>()
        var start = -1
        var gap = 0
        val maxGap = p.bandGapFraction * h
        for (y in 0 until h) {
            if (rowInk[y]) {
                if (start < 0) start = y
                gap = 0
            } else if (start >= 0) {
                gap++
                if (gap > maxGap) {
                    bands += start..(y - gap)
                    start = -1
                    gap = 0
                }
            }
        }
        if (start >= 0) bands += start..(h - 1)
        if (bands.size < 2) return whole

        val first = bands.first()
        val bodyTop = if (first.last < p.headerMaxY * h) first.last + 1 else first.first
        val bodyBottom = bands.last().last + 1
        if (bodyBottom - bodyTop < 8) return whole

        val profile = IntArray(w)
        for (y in bodyTop until bodyBottom) for (x in xa until xb) if (map.at(x, y)) profile[x]++
        val peak = profile.max().coerceAtLeast(1)
        val quietBelow = p.quietFraction * peak
        val lo = (p.searchLo * w).toInt()
        val hi = (p.searchHi * w).toInt().coerceAtMost(w)
        val minRun = maxOf(1, kotlin.math.round(p.minQuietRunFraction * w).toInt())

        val runs = mutableListOf<IntRange>()
        var i = lo
        while (i < hi) {
            if (profile[i] < quietBelow) {
                var j = i
                while (j + 1 < hi && profile[j + 1] < quietBelow) j++
                if (j - i + 1 >= minRun) runs += i..j
                i = j + 1
            } else {
                i++
            }
        }
        if (runs.isEmpty()) return whole
        val gutter = runs.maxBy { it.last - it.first }
        if (gutter.last - gutter.first + 1 < p.minGutterFraction * w) return whole

        val ruleDistance = maxOf(1, (p.ruleDistanceFraction * w).toInt())
        val neighbours = runs.filter { r ->
            r != gutter && ((gutter.first - r.last in 1..ruleDistance) || (r.first - gutter.last in 1..ruleDistance))
        }
        val cutLeft: Int
        val cutRight: Int
        if (neighbours.isNotEmpty()) {
            val other = neighbours.minBy { r -> minOf(kotlin.math.abs(gutter.first - r.last), kotlin.math.abs(r.first - gutter.last)) }
            val (leftRun, rightRun) = if (other.first < gutter.first) other to gutter else gutter to other
            cutLeft = (leftRun.first + leftRun.last) / 2
            cutRight = (rightRun.first + rightRun.last) / 2
        } else {
            cutLeft = (gutter.first + gutter.last) / 2
            cutRight = cutLeft
        }

        var leftInk = 0L
        var rightInk = 0L
        for (x in 0 until cutLeft) leftInk += profile[x]
        for (x in cutRight until w) rightInk += profile[x]
        if (minOf(leftInk, rightInk) < p.minInkBalance * maxOf(leftInk, rightInk)) return whole
        if (cutLeft < 1 || cutRight >= w) return whole

        return buildList {
            if (bodyTop > 0) add(PageCrop(CropKind.HEADER_BAND, OcrRect(0, 0, w, bodyTop)))
            add(PageCrop(CropKind.LEFT_COLUMN, OcrRect(0, bodyTop, cutLeft, h)))
            add(PageCrop(CropKind.RIGHT_COLUMN, OcrRect(cutRight, bodyTop, w, h)))
        }
    }
}
