package app.ebook.ocr

import app.ebook.ocr.TestPages.column
import app.ebook.ocr.TestPages.line
import app.ebook.ocr.layout.HeaderFooterModel
import app.ebook.ocr.layout.PageAssembler
import app.ebook.ocr.layout.RunningHeaderDetector
import app.ebook.ocr.text.OcrTextMapBuilder
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PageAssemblerTest {
    private val assembler = PageAssembler()

    private fun roles(p: OcrPage) = p.blocks.map { it.role }

    @Test
    fun twoColumnPageBecomesColumnOrderedValidPage() {
        val left = column("L", 100, 200, 12)
        val right = column("R", 560, 200, 12)
        val mixed = left.zip(right).flatMap { (a, b) -> listOf(a, b) }
        val page = assembler.assemble(3, TestPages.result(mixed))
        assertEquals(emptyList<String>(), page.validate())
        assertEquals(2, page.quality.columnCount)
        val text = OcrTextMapBuilder.build(listOf(page)).text
        val tokens = text.split(Regex("\\s+")).filter { it.length == 3 && it[0] in "LR" }
        assertEquals((1..12).map { "L%02d".format(it) } + (1..12).map { "R%02d".format(it) }, tokens)
        assertEquals(listOf(0, 1), page.blocks.mapNotNull { it.columnIndex }.distinct())
    }

    @Test
    fun pageNumberIsClassifiedWithoutDocumentModelButRunningHeadIsNot() {
        val lines = listOf(line("DRACULA", 400, 60, width = 120)) + column("A", 100, 200, 10, width = 700) + listOf(line("82", 480, 1320, width = 28))
        val page = assembler.assemble(0, TestPages.result(lines))
        assertTrue(BlockRole.PAGE_NUMBER in roles(page))
        assertFalse(BlockRole.HEADER in roles(page), "no HEADER without document-level evidence")
    }

    @Test
    fun runningHeaderIsRemovedWithDocumentModel() {
        fun pageLines(n: Int) = listOf(line("$n", 100, 60, width = 28), line("THE POPULAR SCIENCE MONTHLY.", 300, 60, width = 400)) +
            column("P$n", 100, 200, 10, width = 700)
        val results = (1..6).map { TestPages.result(pageLines(80 + it)) }
        val model: HeaderFooterModel = RunningHeaderDetector.detect(results)
        assertTrue(model.headerKeys.any { it.contains("popular science monthly") })
        val page = assembler.assemble(0, results[0], headerModel = model)
        assertTrue(BlockRole.HEADER in roles(page), roles(page).toString())
        val spoken = OcrTextMapBuilder.build(listOf(page)).text
        assertFalse(spoken.contains("POPULAR"))
        assertTrue(spoken.contains("P8101"))
    }

    @Test
    fun bodyFootnoteAndMarginNumeralsGetRoles() {
        val body = column("A", 120, 150, 16, width = 700)
        val footnote = listOf(
            line("1 A footnote in smaller type begins here", 120, 1100, h = 24, width = 560),
            line("and continues on a second line.", 120, 1130, h = 24, width = 400),
        )
        val margin = (1..4).map { line("${it * 5}", 40, 150 + it * 150, width = 28) }
        val page = assembler.assemble(0, TestPages.result(body + footnote + margin))
        val rs = roles(page)
        assertTrue(BlockRole.FOOTNOTE in rs, rs.toString())
        assertTrue(BlockRole.OTHER in rs, rs.toString())
        assertTrue(BlockRole.BODY in rs)
    }

    @Test
    fun wordlessEngineGetsSynthesizedWords() {
        val page = assembler.assemble(0, TestPages.result(listOf(line("three little words", 100, 200, withWords = false))))
        val words = page.blocks.single().lines.single().words
        assertEquals(listOf("three", "little", "words"), words.map { it.text })
        assertTrue(words.all { it.synthesized })
        assertTrue(words.zipWithNext().all { (a, b) -> a.box.px.right <= b.box.px.left + 1 })
    }

    @Test
    fun qualityFlagsLowConfidencePages() {
        val good = assembler.assemble(0, TestPages.result(column("A", 100, 200, 8, width = 700)))
        assertFalse(good.quality.needsReview)
        val bad = assembler.assemble(0, TestPages.result(column("A", 100, 200, 8, width = 700).map { it.copy(confidence = 0.3f, words = it.words.map { w -> w.copy(confidence = 0.3f) }) }))
        assertTrue(bad.quality.needsReview)
        assertNotNull(bad.quality.meanConfidence)
    }

    @Test
    fun jsonRoundTripIsLossless() {
        val page = assembler.assemble(5, TestPages.result(column("A", 100, 200, 6, width = 700)))
        val json = Json { encodeDefaults = true }
        val text = json.encodeToString(OcrPage.serializer(), page)
        assertEquals(page, json.decodeFromString(OcrPage.serializer(), text))
    }

    @Test
    fun preprocessingCanonicalFormIsStable() {
        val p = PreprocessingParams(deskewDegrees = 1.234f, binarize = BinarizeMode.SAUVOLA, renderDpi = 300)
        assertEquals("deskew=1.23;bin=SAUVOLA;bgn=0;dn=0;dw=NONE;dpi=300;sc=1.000", p.canonical())
    }
}
