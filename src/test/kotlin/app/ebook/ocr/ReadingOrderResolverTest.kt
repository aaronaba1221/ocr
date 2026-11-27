package app.ebook.ocr

import app.ebook.ocr.TestPages.column
import app.ebook.ocr.TestPages.line
import app.ebook.ocr.layout.ReadingOrderParams
import app.ebook.ocr.layout.ReadingOrderResolver
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReadingOrderResolverTest {
    private val resolver = ReadingOrderResolver()

    private fun order(lines: List<RawLine>, r: ReadingOrderResolver = resolver): List<String> =
        r.resolve(lines, 1000, 1400).flatMap { it.lines }.map { it.text.substringBefore(' ') }

    /** A row-by-row interleaved input, like a line-level engine that sorts by y only. */
    private fun interleave(a: List<RawLine>, b: List<RawLine>): List<RawLine> = a.zip(b).flatMap { (x, y) -> listOf(x, y) }

    @Test
    fun singleColumnIsTopToBottom() {
        val lines = column("A", 100, 200, 10, width = 700).shuffled(java.util.Random(1))
        assertEquals((1..10).map { "A%02d".format(it) }, order(lines))
    }

    @Test
    fun twoColumnsAreReadColumnFirst() {
        val left = column("L", 100, 200, 12)
        val right = column("R", 560, 200, 12)
        val out = order(interleave(left, right))
        assertEquals((1..12).map { "L%02d".format(it) } + (1..12).map { "R%02d".format(it) }, out)
    }

    @Test
    fun twoColumnsWithCoincidentParagraphGapsStayColumnFirst() {
        // Both columns have a 3-line-high gap at the same height: a horizontal-first XY-cut would interleave them.
        val left = column("L", 100, 200, 6) + column("M", 100, 200 + 6 * 40 + 90, 6)
        val right = column("R", 560, 200, 6) + column("S", 560, 200 + 6 * 40 + 90, 6)
        val out = order(interleave(left, right))
        assertEquals(
            (1..6).map { "L%02d".format(it) } + (1..6).map { "M%02d".format(it) } +
                (1..6).map { "R%02d".format(it) } + (1..6).map { "S%02d".format(it) },
            out,
        )
    }

    @Test
    fun spanningTitleHeaderAndFootnoteBandSurroundTheColumns() {
        val header = listOf(line("HDR running head", 300, 40))
        // Title only 1.2 line-heights above the columns: weaker than the normal row gap, so the weak cut must find it.
        val title = listOf(line("TITLE spanning both columns of the page", 150, 150, width = 700))
        val left = column("L", 100, 150 + 30 + 36, 12)
        val right = column("R", 560, 150 + 30 + 36, 12)
        val foot = listOf(line("FN1 footnote text", 100, 1000), line("FN2 footnote text", 100, 1040))
        val all = (header + title + interleave(left, right) + foot).shuffled(java.util.Random(7))
        val out = order(all)
        assertEquals(listOf("HDR", "TITLE") + (1..12).map { "L%02d".format(it) } + (1..12).map { "R%02d".format(it) } + listOf("FN1", "FN2"), out)
    }

    @Test
    fun rightToLeftReadsRightColumnFirst() {
        val left = column("L", 100, 200, 5)
        val right = column("R", 560, 200, 5)
        val out = order(interleave(left, right), ReadingOrderResolver(ReadingOrderParams(rightToLeft = true)))
        assertEquals((1..5).map { "R%02d".format(it) } + (1..5).map { "L%02d".format(it) }, out)
    }

    @Test
    fun skewedPageKeepsColumnOrder() {
        // 2.5 degrees of skew shifts text down by x * tan(2.5deg) ~ 0.044 * x.
        fun skew(l: RawLine): RawLine {
            val dy = (l.box.left * 0.044).toInt()
            return l.copy(box = OcrRect(l.box.left, l.box.top + dy, l.box.right, l.box.bottom + dy), words = emptyList())
        }
        val left = column("L", 100, 200, 12).map(::skew)
        val right = column("R", 560, 200, 12).map(::skew)
        assertEquals((1..12).map { "L%02d".format(it) } + (1..12).map { "R%02d".format(it) }, order(interleave(left, right)))
    }

    @Test
    fun marginNumeralsFormTheirOwnRegionAndReportColumnCount() {
        val margin = (1..4).map { line("${it * 5}", 40, 200 + it * 160, width = 28) }
        val body = column("A", 120, 200, 18, width = 700)
        val regions = resolver.resolve(margin + body, 1000, 1400)
        assertTrue(regions.all { it.columnCount == 2 }, "margin numerals are a second column")
        assertEquals(18, regions.maxOf { it.lines.size }, "the 18 body lines stay together in one region")
    }

    @Test
    fun emptyAndSingleLineInputs() {
        assertTrue(resolver.resolve(emptyList(), 1000, 1400).isEmpty())
        assertEquals(1, resolver.resolve(listOf(line("only", 10, 10)), 1000, 1400).size)
    }
}
