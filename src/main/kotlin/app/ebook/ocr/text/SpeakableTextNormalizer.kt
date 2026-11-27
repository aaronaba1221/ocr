// :ocr/src/main/kotlin/app/ebook/ocr/text/SpeakableTextNormalizer.kt
//
// Shared, versioned speakable-text rules used by OcrTextMap (and, later, a Python port of the same VERSION).
// Bump [VERSION] when any rule below changes; consumers must treat a version mismatch as a different string.
// Pure Kotlin, no Android, no I/O.
//
// v1 rules:
//  * NFC
//  * soft hyphen (U+00AD) stripped
//  * leading/trailing whitespace on a token trimmed
//  * words joined with a single space, except between two no-space-script characters (Han, Hiragana, Katakana, Thai,
//    CJK punctuation / fullwidth forms)
//  * line-end hyphenation via DeHyphenator (same decisions as v1)
// Quote/dash/ligature folding and TTS abbreviation expansion are NOT in v1 (see DESIGN.md §4).

package app.ebook.ocr.text

import java.text.Normalizer

object SpeakableTextNormalizer {
    /** Bump when any normalisation rule changes. Consumed by [OcrTextMap] and golden tests. */
    const val VERSION: Int = 1

    fun cleanToken(raw: String): String {
        val nfc = Normalizer.normalize(raw, Normalizer.Form.NFC)
        return nfc.replace(DeHyphenator.SOFT_HYPHEN.toString(), "").trim()
    }

    /** No space between two characters of scripts that are written without spaces. */
    fun needsSpace(prev: Char, next: Char): Boolean = !(isNoSpaceScript(prev) && isNoSpaceScript(next))

    fun isNoSpaceScript(c: Char): Boolean {
        if (c in '\u3000'..'\u303F' || c in '\uFF00'..'\uFFEF') return true
        return when (Character.UnicodeScript.of(c.code)) {
            Character.UnicodeScript.HAN,
            Character.UnicodeScript.HIRAGANA,
            Character.UnicodeScript.KATAKANA,
            Character.UnicodeScript.THAI,
            -> true
            else -> false
        }
    }

    /**
     * Join already-cleaned tokens of one paragraph into speakable text, applying de-hyphenation when
     * [dehyphenate] is true. [sameLine] is true when token i and i+1 came from the same source line
     * (a hyphen then is not a line-end break). Used by tests and as the single implementation of the join rule.
     */
    fun joinTokens(
        tokens: List<String>,
        sameLine: (index: Int) -> Boolean = { false },
        dehyphenate: Boolean = true,
        rules: DeHyphenationRules = DeHyphenationRules(),
    ): String {
        if (tokens.isEmpty()) return ""
        val sb = StringBuilder()
        var i = 0
        var first = true
        while (i < tokens.size) {
            val a = tokens[i]
            val b = tokens.getOrNull(i + 1)
            val decision = if (dehyphenate && b != null && !sameLine(i)) {
                DeHyphenator.decide(a, b, rules)
            } else {
                HyphenDecision.NO_JOIN
            }
            val left = if (decision == HyphenDecision.JOIN_DROP_HYPHEN) a.dropLast(1) else a
            if (left.isEmpty()) {
                i += 1
                continue
            }
            if (!first && needsSpace(sb.last(), left.first())) sb.append(' ')
            first = false
            sb.append(left)
            when (decision) {
                HyphenDecision.NO_JOIN -> i += 1
                HyphenDecision.JOIN_DROP_HYPHEN, HyphenDecision.JOIN_KEEP_HYPHEN -> {
                    sb.append(b)
                    i += 2
                }
            }
        }
        return sb.toString()
    }
}
