package app.ebook.ocr

import app.ebook.ocr.layout.PageAssembler
import app.ebook.ocr.text.DeHyphenator
import app.ebook.ocr.text.HyphenDecision
import app.ebook.ocr.text.OcrTextMapBuilder
import app.ebook.ocr.text.SpeechPolicy
import app.ebook.ocr.text.SpeakableTextNormalizer
import app.ebook.ocr.TestPages.line
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TextMapTest {
    private val assembler = PageAssembler()

    private fun page(index: Int, vararg lines: RawLine): OcrPage =
        assembler.assemble(index, TestPages.result(lines.toList()))

    @Test
    fun dehyphenationRules() {
        assertEquals(HyphenDecision.JOIN_DROP_HYPHEN, DeHyphenator.decide("recog-", "nition,"))
        assertEquals(HyphenDecision.JOIN_KEEP_HYPHEN, DeHyphenator.decide("Anglo-", "Saxon"))
        assertEquals(HyphenDecision.JOIN_KEEP_HYPHEN, DeHyphenator.decide("self-", "control"))
        assertEquals(HyphenDecision.NO_JOIN, DeHyphenator.decide("1990-", "1995"))
        assertEquals(HyphenDecision.NO_JOIN, DeHyphenator.decide("word", "next"))
        assertEquals(HyphenDecision.NO_JOIN, DeHyphenator.decide("end-", "(parenthetical)"))
        assertEquals(HyphenDecision.JOIN_DROP_HYPHEN, DeHyphenator.decide("pre\u00AD", "fix"))
    }

    @Test
    fun linesJoinIntoOneParagraphAndHyphenIsRemoved() {
        val p = page(
            0,
            line("The recog-", 100, 200, width = 500),
            line("nition of text is hard.", 100, 240, width = 500),
        )
        val map = OcrTextMapBuilder.build(listOf(p))
        assertEquals("The recognition of text is hard.", map.text)
        // "recognition" is two partial spans, on two different lines.
        val rec = map.spans.filter { it.partial }
        assertEquals(2, rec.size)
        assertEquals(listOf("recog", "nition"), rec.map { map.text.substring(it.start, it.end) })
        assertEquals(setOf(0, 1), rec.map { it.lineIndex }.toSet())
        // Highlighting the whole word yields one box per source line.
        val start = map.text.indexOf("recognition")
        assertEquals(2, map.boxesIn(start, start + "recognition".length).size)
    }

    @Test
    fun paragraphsAreSeparatedByBlankLineAndOffsetsRoundTrip() {
        val p = page(
            0,
            line("First paragraph ends here.", 100, 200, width = 300),
            line("Second paragraph starts here and goes on", 100, 330, width = 560),
            line("for a second line.", 100, 370, width = 300),
        )
        val map = OcrTextMapBuilder.build(listOf(p))
        assertEquals("First paragraph ends here.\n\nSecond paragraph starts here and goes on for a second line.", map.text)
        assertEquals(2, map.paragraphs.size)
        for (s in map.spans) {
            val back = map.spanAt(s.start)
            assertEquals(s, back)
            assertEquals(s, map.spanAt(s.end - 1))
        }
        assertNull(map.spanAt(map.text.indexOf("\n\n")), "separator offsets map to no span")
        assertEquals(map.paragraphs[1], map.paragraphAt(map.text.indexOf("Second")))
        // A sentence range from the TTS maps to boxes on the page.
        val boxes = map.boxesIn(map.text.indexOf("Second"), map.text.length)
        assertTrue(boxes.isNotEmpty() && boxes.all { it.px.width > 0 && it.norm.right <= 1f })
    }

    @Test
    fun speechPolicyFiltersByRoleWithoutLosingBlocks() {
        val p = page(
            0,
            line("Body text of the page continues on and on", 100, 200, width = 560),
            line("and finishes on this line here.", 100, 240, width = 420),
            line("42", 480, 1300, width = 28),
        )
        val withNumber = p.blocks.map { it.role }
        assertTrue(BlockRole.PAGE_NUMBER in withNumber)
        val spoken = OcrTextMapBuilder.build(listOf(p))
        assertFalse(spoken.text.contains("42"))
        val everything = OcrTextMapBuilder.build(listOf(p), SpeechPolicy(roles = BlockRole.entries.toSet()))
        assertTrue(everything.text.endsWith("42"))
    }

    @Test
    fun paragraphContinuesAcrossPages() {
        val p0 = page(0, line("This sentence runs onto the next", 100, 1000, width = 560), line("page and keeps going", 100, 1040, width = 300))
        val p1 = page(1, line("until it finally ends here.", 100, 200, width = 400), line("A new paragraph follows. It is short.", 100, 330, width = 400))
        val joined = app.ebook.ocr.layout.ParagraphJoiner.apply(listOf(p0, p1))
        val map = OcrTextMapBuilder.build(joined)
        assertTrue(map.text.startsWith("This sentence runs onto the next page and keeps going until it finally ends here."), map.text)
        assertEquals(2, map.paragraphs.size)
        assertEquals(setOf(0, 1), map.spans.map { it.pageIndex }.toSet())
        assertEquals(2, map.pageRanges.size)
    }

    @Test
    fun cjkIsJoinedWithoutSpaces() {
        val p = page(0, line("\u4eca\u65e5\u306f", 100, 200, width = 120, language = "ja", withWords = false), line("\u3044\u3044\u5929\u6c17\u3067\u3059\u3002", 100, 240, width = 200, language = "ja", withWords = false))
        assertEquals("\u4eca\u65e5\u306f\u3044\u3044\u5929\u6c17\u3067\u3059\u3002", OcrTextMapBuilder.build(listOf(p)).text)
        assertTrue(p.blocks.flatMap { it.lines }.flatMap { it.words }.all { it.synthesized })
    }

    @Test
    fun minConfidenceDropsWordsButKeepsOrder() {
        val p = page(0, line("good good good", 100, 200, conf = 0.9f), line("junk", 100, 240, conf = 0.1f))
        val map = OcrTextMapBuilder.build(listOf(p), SpeechPolicy(minWordConfidence = 0.5f))
        assertEquals("good good good", map.text)
    }

    @Test
    fun footnotesAreSkippedInReadAloudByDefaultButKeptInTextView() {
        val body = TestPages.column("A", 120, 150, 8, width = 700)
        val footnote = listOf(
            line("1 A footnote in smaller type begins here", 120, 1100, h = 24, width = 560),
            line("and continues on a second line.", 120, 1130, h = 24, width = 400),
        )
        val p = page(0, *(body + footnote).toTypedArray())
        assertTrue(BlockRole.FOOTNOTE in p.blocks.map { it.role }, "footnotes stay on the page model: ${p.blocks.map { it.role }}")

        val spoken = OcrTextMapBuilder.build(listOf(p), SpeechPolicy.readAloud())
        assertFalse(spoken.text.contains("footnote"), spoken.text)
        assertEquals(SpeakableTextNormalizer.VERSION, spoken.normalizerVersion)

        val withToggle = OcrTextMapBuilder.build(listOf(p), SpeechPolicy.readAloud(includeFootnotes = true))
        assertTrue(withToggle.text.contains("footnote"), withToggle.text)
        assertTrue(withToggle.spans.any { it.role == BlockRole.FOOTNOTE })

        val view = OcrTextMapBuilder.build(listOf(p), SpeechPolicy.textView())
        assertTrue(view.text.contains("footnote"), view.text)
        assertTrue(p.blocks.any { it.role == BlockRole.FOOTNOTE }, "toggle must not delete blocks")
    }
}
