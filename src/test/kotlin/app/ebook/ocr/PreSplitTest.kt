package app.ebook.ocr

import app.ebook.ocr.layout.ColumnPreSplitter
import app.ebook.ocr.layout.CropKind
import app.ebook.ocr.layout.CropResult
import app.ebook.ocr.layout.InkMap
import app.ebook.ocr.layout.PageCrop
import app.ebook.ocr.layout.PreSplitMerge
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File
import javax.imageio.ImageIO

class PreSplitTest {
    /** Page of [w] x [h]; each (x0, x1, y0, y1) block is a solid-ink text-line rectangle pattern (3 px ink, 3 px gap rows). */
    private fun page(w: Int, h: Int, vararg blocks: IntArray): InkMap {
        val ink = BooleanArray(w * h)
        for (b in blocks) for (y in b[2] until b[3]) if ((y / 6) % 2 == 0) for (x in b[0] until b[1]) ink[y * w + x] = true
        return InkMap(w, h, ink)
    }

    @Test
    fun singleColumnIsNotSplit() {
        val crops = ColumnPreSplitter.split(page(1000, 1400, intArrayOf(120, 880, 150, 1300)))
        assertEquals(listOf(CropKind.WHOLE_PAGE), crops.map { it.kind })
    }

    @Test
    fun twoColumnsWithHeaderBandAreSplitInReadingOrder() {
        val m = page(1000, 1400, intArrayOf(300, 700, 40, 70), intArrayOf(100, 480, 200, 1300), intArrayOf(520, 900, 200, 1300))
        val crops = ColumnPreSplitter.split(m)
        assertEquals(listOf(CropKind.HEADER_BAND, CropKind.LEFT_COLUMN, CropKind.RIGHT_COLUMN), crops.map { it.kind })
        val (header, left, right) = crops
        assertEquals(OcrRect(0, 0, 1000, header.rect.bottom), header.rect)
        assertTrue(header.rect.bottom in 60..200, "body starts below the running head: ${header.rect}")
        assertTrue(left.rect.right in 480..520 && right.rect.left in 480..520, "$left $right")
        assertEquals(header.rect.bottom, left.rect.top)
        assertEquals(1000, right.rect.right)
    }

    @Test
    fun columnRuleBetweenColumnsIsCutOut() {
        val m = page(1000, 1400, intArrayOf(300, 700, 40, 70), intArrayOf(100, 470, 200, 1300), intArrayOf(497, 503, 200, 1300), intArrayOf(530, 900, 200, 1300))
        val (_, left, right) = ColumnPreSplitter.split(m)
        assertTrue(left.rect.right <= 485, "left crop ends before the rule: ${left.rect}")
        assertTrue(right.rect.left >= 515, "right crop starts after the rule: ${right.rect}")
    }

    @Test
    fun unbalancedInkIsNotTwoColumns() {
        val m = page(1000, 1400, intArrayOf(300, 700, 40, 70), intArrayOf(100, 480, 200, 1300), intArrayOf(800, 830, 200, 400))
        assertEquals(CropKind.WHOLE_PAGE, ColumnPreSplitter.split(m).single().kind)
    }

    @Test
    fun mergeTranslatesGeometryAndRenumbersOrder() {
        fun res(text: String, x: Int) = OcrPageResult(
            blocks = listOf(RawBlock(0, OcrRect(x, 10, x + 100, 30), listOf(RawLine(text, OcrRect(x, 10, x + 100, 30), 0.9f, listOf(RawWord(text, OcrRect(x, 10, x + 100, 30), 0.9f))))),
            ),
            imageWidth = 480, imageHeight = 1200, detectedRotationDegrees = null, languages = listOf("en"), engineId = "x", engineVersion = "1", elapsedMillis = 5,
        )
        val parts = listOf(
            CropResult(PageCrop(CropKind.LEFT_COLUMN, OcrRect(0, 200, 480, 1400)), res("left", 20)),
            CropResult(PageCrop(CropKind.RIGHT_COLUMN, OcrRect(520, 200, 1000, 1400)), res("right", 20)),
        )
        val merged = PreSplitMerge.merge(parts, 1000, 1400)
        assertEquals(listOf(0, 1), merged.blocks.map { it.readingOrderIndex })
        assertEquals(OcrRect(540, 210, 640, 230), merged.blocks[1].lines.single().words.single().box)
        assertEquals(OcrRect(20, 210, 120, 230), merged.blocks[0].box)
        assertEquals(1000, merged.imageWidth)
        assertEquals(10L, merged.elapsedMillis)
    }

    private fun benchInk(page: String): InkMap? {
        val f = File(System.getProperty("ocr.bench.dir") ?: "/workspace/ocr-bench", "data/pages/$page/page.jpg")
        if (!f.isFile) return null
        val img = ImageIO.read(f)
        val w = img.width
        val h = img.height
        val lum = IntArray(w * h)
        val rgb = img.getRGB(0, 0, w, h, null, 0, w)
        for (i in rgb.indices) {
            val c = rgb[i]
            // OpenCV BGR2GRAY: 0.299 R + 0.587 G + 0.114 B
            lum[i] = Math.round(0.299 * ((c shr 16) and 255) + 0.587 * ((c shr 8) and 255) + 0.114 * (c and 255)).toInt()
        }
        return InkMap.fromLuminance(lum, w, h)
    }

    /**
     * colsplit.py output on the benchmark pages (full resolution): p04 and p05 split with these exact edges, everything else
     * stays whole. p06 (also two-column) is NOT split: a documented miss of the benchmark's own heuristic, pinned here so a
     * future improvement shows up as a deliberate test change.
     */
    @Test
    fun matchesColsplitPyOnBenchmarkPages() {
        val p04 = benchInk("p04")
        assumeTrue(p04 != null, "benchmark pages not present")
        assertEquals(
            listOf(OcrRect(0, 0, 1920, 181), OcrRect(0, 181, 876, 3042), OcrRect(900, 181, 1920, 3042)),
            ColumnPreSplitter.split(p04!!).map { it.rect },
        )
        assertEquals(
            listOf(OcrRect(0, 0, 1920, 169), OcrRect(0, 169, 970, 2882), OcrRect(989, 169, 1920, 2882)),
            ColumnPreSplitter.split(benchInk("p05")!!).map { it.rect },
        )
        for (p in listOf("p01", "p02", "p03", "p06", "p07", "p08", "p09", "p10", "p11", "p12")) {
            assertEquals(CropKind.WHOLE_PAGE, ColumnPreSplitter.split(benchInk(p)!!).single().kind, p)
        }
    }
}
