// :ocr/src/main/kotlin/app/ebook/ocr/text/DeHyphenator.kt
//
// Decides what to do with a word that ends a line with a hyphen. Pure functions, no I/O, no dictionary.
// Heuristic (English-centric, rules are data so other languages can override): see DESIGN.md section 2.5.
// Known limits: genuine compounds broken at the hyphen ("well-\nknown") are only preserved for a small prefix list;
// without a dictionary some words will be joined wrongly. Reports of wrong joins should feed the speakable-text rules.

package app.ebook.ocr.text

enum class HyphenDecision {
    /** "recog-" + "nition" -> "recognition". */
    JOIN_DROP_HYPHEN,

    /** "Anglo-" + "Saxon" -> "Anglo-Saxon" (no space, hyphen kept). */
    JOIN_KEEP_HYPHEN,

    /** Leave as two tokens separated by a space. */
    NO_JOIN,
}

data class DeHyphenationRules(
    /** Lower-case left fragments whose hyphen is kept when the next word is lower-case ("self-" "control"). */
    val keepHyphenPrefixes: Set<String> = DEFAULT_ENGLISH_PREFIXES,
    /** Additional characters treated as end-of-line hyphens, e.g. '¬' in some older German prints. */
    val extraHyphenChars: Set<Char> = emptySet(),
) {
    companion object {
        val DEFAULT_ENGLISH_PREFIXES: Set<String> =
            setOf("self", "well", "ill", "half", "ex", "all", "cross", "vice", "mid", "quasi")
    }
}

object DeHyphenator {
    const val SOFT_HYPHEN: Char = '\u00AD'
    private val BASE_HYPHENS: Set<Char> = setOf('-', '\u2010', '\u2011', SOFT_HYPHEN)

    fun endsWithHyphen(word: String, rules: DeHyphenationRules = DeHyphenationRules()): Boolean {
        val last = word.lastOrNull() ?: return false
        return last in BASE_HYPHENS || last in rules.extraHyphenChars
    }

    /**
     * [endWord] is the last word of a line, [nextWord] the first word of the following line (same paragraph chain).
     * The caller guarantees they are on different lines.
     */
    fun decide(endWord: String, nextWord: String, rules: DeHyphenationRules = DeHyphenationRules()): HyphenDecision {
        if (!endsWithHyphen(endWord, rules) || nextWord.isEmpty()) return HyphenDecision.NO_JOIN
        val left = endWord.dropLast(1)
        if (left.isEmpty() || !left.last().isLetter()) return HyphenDecision.NO_JOIN
        // A soft hyphen is an explicit break opportunity: always drop it.
        if (endWord.last() == SOFT_HYPHEN) return HyphenDecision.JOIN_DROP_HYPHEN
        val first = nextWord.first()
        if (!first.isLetter()) return HyphenDecision.NO_JOIN // digit, quote, bracket: not a split word
        return when {
            first.isUpperCase() -> HyphenDecision.JOIN_KEEP_HYPHEN
            left.lowercase() in rules.keepHyphenPrefixes -> HyphenDecision.JOIN_KEEP_HYPHEN
            else -> HyphenDecision.JOIN_DROP_HYPHEN
        }
    }
}
