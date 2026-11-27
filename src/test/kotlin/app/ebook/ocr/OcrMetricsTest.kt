package app.ebook.ocr

import app.ebook.ocr.eval.OcrMetrics
import app.ebook.ocr.cache.ContentHash
import app.ebook.ocr.cache.OcrCacheKey
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File

class OcrMetricsTest {
    @Test
    fun cerAndWerBasics() {
        assertEquals(0.0, OcrMetrics.cer("abc", "abc"))
        assertEquals(1.0 / 3, OcrMetrics.cer("abc", "abd"), 1e-9)
        assertEquals(0.5, OcrMetrics.wer("the cat", "the bat"), 1e-9)
        assertEquals(1.0, OcrMetrics.bagF1("a b c", "c b a"), 1e-9)
    }

    @Test
    fun normalizationJoinsLineEndHyphenation() {
        assertEquals("recognition of text", OcrMetrics.strict("recog-\nnition  of\ttext"))
        assertEquals("\"it's\" - ok", OcrMetrics.lenient("\u201CIt\u2019s\u201D \u2014 OK"))
    }

    /** Unicode White_Space collapses like Python's \\s (NBSP, thin space, ideographic space, NEL). Regression: (?U) crashed Android's ICU regex. */
    @Test
    fun unicodeWhitespaceCollapsesWithoutInlineFlags() {
        assertEquals("a b c d e", OcrMetrics.strict("a\u00A0b\u2009c\u3000d\u0085 e"))
    }

    @Test
    fun swappedColumnsKeepBagF1ButLoseReadingOrder() {
        val left = "alpha bravo charlie delta echo foxtrot golf hotel india juliet"
        val right = "kilo lima mike november oscar papa quebec romeo sierra tango"
        val ref = listOf(left, right)
        val swapped = OcrMetrics.score(ref, listOf(right, left))
        val perfect = OcrMetrics.score(ref, ref)
        assertEquals(1.0, perfect.readingOrderAccuracy, 1e-9)
        assertEquals(1.0, perfect.paragraphBoundaryF1, 1e-9)
        assertEquals(1.0, swapped.bagF1, 1e-9)
        assertEquals(0.5, swapped.readingOrderAccuracy, 1e-9)
        assertTrue(swapped.cerStrict > 0.5)
    }

    @Test
    fun paragraphBoundaryF1PenalizesJoinedParagraphs() {
        val ref = listOf("one two three four five", "six seven eight nine ten", "eleven twelve thirteen fourteen")
        val joined = listOf("one two three four five six seven eight nine ten", "eleven twelve thirteen fourteen")
        val s = OcrMetrics.score(ref, joined)
        assertEquals(1.0, s.readingOrderAccuracy, 1e-9)
        assertEquals(2.0 * (1.0 * 0.5) / (1.0 + 0.5), s.paragraphBoundaryF1, 1e-9)
    }

    /** Cross-checks the Kotlin metrics against the benchmark task's jiwer-based metrics.csv (skipped if absent). */
    @Test
    fun benchParity() {
        val dir = File(System.getProperty("ocr.bench.dir") ?: "/workspace/ocr-bench")
        val csv = File(dir, "results/metrics.csv")
        assumeTrue(csv.isFile && File(dir, "data/pages/p01/gt.txt").isFile, "benchmark data not present")
        val rows = csv.readLines().drop(1).map { it.split(',') }.filter { it.size > 7 && it[1].startsWith("p") && it[0] == "tess_fast" && it.last().isEmpty() }
        assumeTrue(rows.isNotEmpty())
        var checked = 0
        for (r in rows) {
            val page = r[1]
            val gt = File(dir, "data/pages/$page/gt.txt").takeIf { it.isFile }?.readText() ?: continue
            val hyp = File(dir, "outputs/tess_fast/$page.txt").takeIf { it.isFile }?.readText() ?: continue
            val s = OcrMetrics.score(listOf(gt), listOf(hyp))
            assertEquals(r[2].toDouble(), s.cerStrict, 0.002, "$page cer strict")
            assertEquals(r[3].toDouble(), s.werStrict, 0.002, "$page wer strict")
            assertEquals(r[4].toDouble(), s.cerLenient, 0.004, "$page cer lenient")
            assertEquals(r[5].toDouble(), s.werLenient, 0.004, "$page wer lenient")
            assertEquals(r[6].toDouble(), s.bagF1, 0.002, "$page bagF1")
            checked++
        }
        assertTrue(checked >= 6, "checked only $checked pages")
    }

    @Test
    fun cacheKeyChangesWithEverythingThatChangesOutput() {
        val base = OcrCacheKey("a".repeat(64), 3, "mlkit-v2-latin", "16.0.1", "latin", listOf("en"), PreprocessingParams())
        assertEquals(base.configDigest(), base.copy(pageIndex = 9).configDigest(), "page index is not part of the config digest")
        assertNotEquals(base.configDigest(), base.copy(engineVersion = "16.0.2").configDigest())
        assertNotEquals(base.configDigest(), base.copy(preprocessing = PreprocessingParams(binarize = BinarizeMode.OTSU_ADAPTIVE)).configDigest())
        assertNotEquals(base.configDigest(), base.copy(languageHints = listOf("fr")).configDigest())
        assertEquals(base.configDigest(), base.copy(languageHints = listOf("EN")).configDigest())
        assertTrue(base.relativePath().endsWith("page-00003.json"))
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", ContentHash.sha256("".byteInputStream()))
    }
}
