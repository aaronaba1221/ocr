// :ocr/src/main/kotlin/app/ebook/ocr/eval/OcrMetrics.kt
//
// Accuracy metrics for the OCR corpus (CORPUS.md). Pure Kotlin so the same code runs in JVM unit tests, in the
// instrumented harness on a device, and in a CLI over saved engine outputs.
//
// Compatibility with the benchmark task (/workspace/ocr-bench/tools/score.py): the "strict" and "lenient"
// normalizations, CER (char-level Levenshtein / reference chars), WER (whitespace tokens) and bag-of-words F1 follow the
// same definitions, so numbers are comparable. Differences: Kotlin has no full Unicode casefold (we use
// lowercase(Locale.ROOT), so e.g. German sharp-s is not folded to "ss"), and the benchmark's jiwer is not used
// (verified against metrics.csv in OcrMetricsBenchParityTest only if the files are present).
//
// Two metrics are NEW because the benchmark could not separate them:
//   * readingOrderAccuracy = LCS(refWords, hypWords) / |bag intersection|. 1.0 when every correctly recognized word is
//     in the right relative order; ~0.5 when two equal-sized columns are swapped. Independent of recognition errors.
//   * paragraphBoundaryF1  = F1 of paragraph starts, mapped through the LCS word alignment. Measures paragraph joining
//     and splitting, which decide sentence boundaries and pauses in read-aloud.
// Words per page are capped at MAX_ALIGNED_WORDS for the O(n*m) alignment tables.

package app.ebook.ocr.eval

import java.text.Normalizer
import java.util.Locale

data class OcrScores(
    val cerStrict: Double,
    val werStrict: Double,
    val cerLenient: Double,
    val werLenient: Double,
    val bagF1: Double,
    val readingOrderAccuracy: Double,
    val paragraphBoundaryF1: Double,
    val referenceChars: Int,
    val referenceWords: Int,
)

object OcrMetrics {
    const val MAX_ALIGNED_WORDS: Int = 4000

    private val HYPHEN_LINEBREAK = Regex("(?<=[\\p{L}\\p{N}_])-\\s*\\n\\s*(?=[\\p{L}\\p{N}_])")
    // Unicode White_Space (what Python re matches with \s), spelled out: Java's inline flag (?U) is a PatternSyntaxException on
    // Android's ICU regex engine (found by the first emulator run), and plain \s there is not guaranteed to cover NBSP and thin spaces.
    private val WHITESPACE = Regex("[\\t\\n\\u000B\\f\\r \\u0085\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000]+")
    private val QUOTES_SINGLE = Regex("[\u2018\u2019\u201A\u201B\u2032\u02BC`\u00B4]")
    private val QUOTES_DOUBLE = Regex("[\u201C\u201D\u201E\u201F\u2033\u00AB\u00BB]")
    private val DASHES = Regex("[\u2010-\u2015\u2212]")
    private val WORD = Regex("[\\p{L}\\p{N}_]+")

    fun strict(s: String): String {
        val nfc = Normalizer.normalize(s, Normalizer.Form.NFC).replace("\u00AD", "")
        return HYPHEN_LINEBREAK.replace(nfc, "").replace(WHITESPACE, " ").trim()
    }

    fun lenient(s: String): String {
        var t = Normalizer.normalize(strict(s), Normalizer.Form.NFKC)
        t = QUOTES_SINGLE.replace(t, "'")
        t = QUOTES_DOUBLE.replace(t, "\"")
        t = DASHES.replace(t, "-")
        val d = Normalizer.normalize(t.lowercase(Locale.ROOT), Normalizer.Form.NFD).replace("\u0304", "").replace("\u0306", "")
        return Normalizer.normalize(d, Normalizer.Form.NFC).replace(WHITESPACE, " ").trim()
    }

    /** Levenshtein distance between two int sequences with two rolling rows. */
    fun editDistance(a: IntArray, b: IntArray): Int {
        if (a.isEmpty()) return b.size
        if (b.isEmpty()) return a.size
        var prev = IntArray(b.size + 1) { it }
        var cur = IntArray(b.size + 1)
        for (i in 1..a.size) {
            cur[0] = i
            val ai = a[i - 1]
            for (j in 1..b.size) {
                val sub = prev[j - 1] + if (ai == b[j - 1]) 0 else 1
                cur[j] = minOf(sub, prev[j] + 1, cur[j - 1] + 1)
            }
            val t = prev; prev = cur; cur = t
        }
        return prev[b.size]
    }

    fun cer(reference: String, hypothesis: String): Double {
        val r = reference.codePoints().toArray()
        if (r.isEmpty()) return Double.NaN
        return editDistance(r, hypothesis.codePoints().toArray()).toDouble() / r.size
    }

    fun wer(reference: String, hypothesis: String): Double {
        val rt = reference.split(WHITESPACE).filter { it.isNotEmpty() }
        if (rt.isEmpty()) return Double.NaN
        val ht = hypothesis.split(WHITESPACE).filter { it.isNotEmpty() }
        val (r, h) = intern(rt, ht)
        return editDistance(r, h).toDouble() / r.size
    }

    fun bagF1(reference: String, hypothesis: String): Double {
        val r = WORD.findAll(reference.lowercase(Locale.ROOT)).map { it.value }.groupingBy { it }.eachCount()
        val h = WORD.findAll(hypothesis.lowercase(Locale.ROOT)).map { it.value }.groupingBy { it }.eachCount()
        val overlap = r.entries.sumOf { (k, v) -> minOf(v, h[k] ?: 0) }
        if (overlap == 0) return 0.0
        val p = overlap.toDouble() / h.values.sum()
        val rc = overlap.toDouble() / r.values.sum()
        return 2 * p * rc / (p + rc)
    }

    private fun intern(a: List<String>, b: List<String>): Pair<IntArray, IntArray> {
        val ids = HashMap<String, Int>()
        fun id(s: String) = ids.getOrPut(s) { ids.size }
        return a.map(::id).toIntArray() to b.map(::id).toIntArray()
    }

    /** Result of a word-level LCS alignment: matchOfRef[i] = hyp index aligned to ref word i, or -1. */
    private class Alignment(val lcs: Int, val matchOfRef: IntArray)

    private fun align(r: IntArray, h: IntArray): Alignment {
        val n = r.size
        val m = h.size
        val table = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) {
            for (j in m - 1 downTo 0) {
                table[i][j] = if (r[i] == h[j]) table[i + 1][j + 1] + 1 else maxOf(table[i + 1][j], table[i][j + 1])
            }
        }
        val match = IntArray(n) { -1 }
        var i = 0
        var j = 0
        while (i < n && j < m) {
            when {
                r[i] == h[j] -> { match[i] = j; i++; j++ }
                table[i + 1][j] >= table[i][j + 1] -> i++
                else -> j++
            }
        }
        return Alignment(table[0][0], match)
    }

    /** Paragraph texts are normalized with [lenient]; words are the whitespace tokens. */
    fun score(referenceParagraphs: List<String>, hypothesisParagraphs: List<String>): OcrScores {
        val refText = referenceParagraphs.joinToString("\n\n")
        val hypText = hypothesisParagraphs.joinToString("\n\n")
        val rs = strict(refText)
        val hs = strict(hypText)
        val rl = lenient(refText)
        val hl = lenient(hypText)

        val refWordsPerPara = referenceParagraphs.map { lenient(it).split(' ').filter { w -> w.isNotEmpty() } }
        val hypWordsPerPara = hypothesisParagraphs.map { lenient(it).split(' ').filter { w -> w.isNotEmpty() } }
        val refWords = refWordsPerPara.flatten().take(MAX_ALIGNED_WORDS)
        val hypWords = hypWordsPerPara.flatten().take(MAX_ALIGNED_WORDS)
        val (r, h) = intern(refWords, hypWords)

        var roa = Double.NaN
        var boundaryF1 = Double.NaN
        if (r.isNotEmpty()) {
            val a = align(r, h)
            val bagOverlap = run {
                val rc = r.toList().groupingBy { it }.eachCount()
                val hc = h.toList().groupingBy { it }.eachCount()
                rc.entries.sumOf { (k, v) -> minOf(v, hc[k] ?: 0) }
            }
            roa = if (bagOverlap == 0) 0.0 else a.lcs.toDouble() / bagOverlap
            boundaryF1 = paragraphBoundaryF1(refWordsPerPara, hypWordsPerPara, r.size, h.size, a)
        }
        return OcrScores(
            cerStrict = cer(rs, hs),
            werStrict = wer(rs, hs),
            cerLenient = cer(rl, hl),
            werLenient = wer(rl, hl),
            bagF1 = bagF1(rl, hl), // lenient text, as in ocr-bench/tools/score.py
            readingOrderAccuracy = roa,
            paragraphBoundaryF1 = boundaryF1,
            referenceChars = rs.codePointCount(0, rs.length),
            referenceWords = rs.split(' ').count { it.isNotEmpty() },
        )
    }

    private fun starts(perPara: List<List<String>>, limit: Int): Set<Int> {
        val out = HashSet<Int>()
        var idx = 0
        for (words in perPara) {
            if (words.isEmpty()) continue
            if (idx in 1 until limit) out += idx
            idx += words.size
        }
        return out
    }

    private fun paragraphBoundaryF1(
        refPerPara: List<List<String>>,
        hypPerPara: List<List<String>>,
        refCount: Int,
        hypCount: Int,
        a: Alignment,
    ): Double {
        val refStarts = starts(refPerPara, refCount)
        val hypStarts = starts(hypPerPara, hypCount)
        if (refStarts.isEmpty() && hypStarts.isEmpty()) return 1.0
        var tp = 0
        for (rIdx in refStarts) {
            val hIdx = a.matchOfRef.getOrElse(rIdx) { -1 }
            if (hIdx >= 0 && hIdx in hypStarts) tp++
        }
        if (tp == 0) return 0.0
        val p = tp.toDouble() / hypStarts.size
        val rc = tp.toDouble() / refStarts.size
        return 2 * p * rc / (p + rc)
    }
}
