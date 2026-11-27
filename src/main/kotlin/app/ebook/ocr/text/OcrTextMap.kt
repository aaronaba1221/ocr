// :ocr/src/main/kotlin/app/ebook/ocr/text/OcrTextMap.kt
//
// Maps recognized pages to the single speakable string that :tts segments into sentences, with UTF-16 character
// offsets back to words, boxes and paragraphs. Also the source of truth for EPUB export (one <p> per ParagraphRange).
//
// Offsets are UTF-16 code-unit offsets into [OcrTextMap.text], i.e. exactly what java.text.BreakIterator and
// Kotlin String indexing use, so a sentence [start, end) from ICU can be passed straight to [OcrTextMap.boxesIn].
// Offsets are document-global: pages are concatenated in pageIndex order.
//
// Text construction rules:
//  * Only blocks whose role is in SpeechPolicy.roles are included.
//  * Words in a line are joined with ' ' (no space between two CJK characters).
//  * Lines are joined with ' ' (no newline inside a paragraph).
//  * Paragraph chains (a paragraph plus the following paragraphs flagged continuesPrevious) are one ParagraphRange,
//    separated from the next chain by SpeechPolicy.paragraphSeparator ("\n\n" by default: a hard sentence boundary).
//  * Line-end hyphens are resolved by DeHyphenator when SpeechPolicy.dehyphenate is true. A joined word produces two
//    spans (one per source word, both partial = true) so highlighting can follow it onto the next line.
//  * Soft hyphens (U+00AD) are removed.

package app.ebook.ocr.text

import app.ebook.ocr.BlockRole
import app.ebook.ocr.NormRect
import app.ebook.ocr.OcrBlock
import app.ebook.ocr.OcrBox
import app.ebook.ocr.OcrPage
import app.ebook.ocr.OcrParagraph
import app.ebook.ocr.OcrRect
import app.ebook.ocr.OcrWord

data class SpeechPolicy(
    val roles: Set<BlockRole> = DEFAULT_READ_ALOUD_ROLES,
    /**
     * User toggle for read-aloud. Default false: footnotes are omitted from the spoken string (and from the
     * default EPUB body) but they stay on [OcrPage] and appear in the text view ([textView]). When true, footnotes
     * are spoken too. This flag always wins over [roles] for [BlockRole.FOOTNOTE] specifically.
     */
    val includeFootnotes: Boolean = false,
    val dehyphenate: Boolean = true,
    val paragraphSeparator: String = "\n\n",
    /** Drop words below this confidence before building text (null keeps all; dropping risks silent omissions). */
    val minWordConfidence: Float? = null,
    val hyphenRules: DeHyphenationRules = DeHyphenationRules(),
    /** Must match [SpeakableTextNormalizer.VERSION] for this policy's string to be comparable. */
    val normalizerVersion: Int = SpeakableTextNormalizer.VERSION,
) {
    fun effectiveRoles(): Set<BlockRole> =
        if (includeFootnotes) roles + BlockRole.FOOTNOTE else roles - BlockRole.FOOTNOTE

    companion object {
        val DEFAULT_READ_ALOUD_ROLES: Set<BlockRole> = setOf(BlockRole.HEADING, BlockRole.BODY, BlockRole.CAPTION)

        /** On-screen text: body plus footnotes. Running heads, page numbers and margin numerals stay out. */
        val TEXT_VIEW_ROLES: Set<BlockRole> = DEFAULT_READ_ALOUD_ROLES + BlockRole.FOOTNOTE

        fun readAloud(includeFootnotes: Boolean = false): SpeechPolicy =
            SpeechPolicy(roles = DEFAULT_READ_ALOUD_ROLES, includeFootnotes = includeFootnotes)

        fun textView(): SpeechPolicy = SpeechPolicy(roles = TEXT_VIEW_ROLES, includeFootnotes = true)
    }
}

/** One word (or the part of a de-hyphenated word) in the text. [start]..[end] is exclusive of [end]. */
data class TextSpan(
    val start: Int,
    val end: Int,
    val pageIndex: Int,
    val blockId: String,
    val paragraphIndex: Int,
    val lineIndex: Int,
    val wordIndex: Int,
    val box: OcrBox,
    val role: BlockRole,
    val confidence: Float?,
    /** True when the span covers only the visible part of a word that was split across lines and re-joined. */
    val partial: Boolean = false,
)

/** One speakable paragraph (a chain of source paragraphs). */
data class ParagraphRange(
    val start: Int,
    val end: Int,
    /** Id of the first source paragraph, usable as the XHTML element id and Readium fragment. */
    val paragraphId: String,
    val sourceParagraphIds: List<String>,
    val pageIndex: Int,
    val role: BlockRole,
)

/** One highlight rectangle: the union of consecutive spans on one source line. */
data class HighlightBox(
    val pageIndex: Int,
    val blockId: String,
    val paragraphIndex: Int,
    val lineIndex: Int,
    val px: OcrRect,
    val norm: NormRect,
)

class OcrTextMap(
    val text: String,
    val spans: List<TextSpan>,
    val paragraphs: List<ParagraphRange>,
    /** [SpeakableTextNormalizer.VERSION] that produced [text]. */
    val normalizerVersion: Int = SpeakableTextNormalizer.VERSION,
) {
    init {
        require(spans.zipWithNext().all { (a, b) -> a.end <= b.start }) { "spans must be sorted and non-overlapping" }
    }

    /** First and last offset (end exclusive) covered by each page's spans. */
    val pageRanges: Map<Int, IntRange> by lazy {
        val out = LinkedHashMap<Int, IntRange>()
        for (s in spans) {
            val cur = out[s.pageIndex]
            out[s.pageIndex] = if (cur == null) s.start until s.end else cur.first until s.end
        }
        out
    }

    /** Index of the span containing [offset], or -1 if [offset] is on a separator or out of range. */
    fun spanIndexAt(offset: Int): Int {
        var lo = 0
        var hi = spans.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val s = spans[mid]
            when {
                offset < s.start -> hi = mid - 1
                offset >= s.end -> lo = mid + 1
                else -> return mid
            }
        }
        return -1
    }

    fun spanAt(offset: Int): TextSpan? = spanIndexAt(offset).let { if (it >= 0) spans[it] else null }

    /** Spans overlapping [start, end). */
    fun spansIn(start: Int, end: Int): List<TextSpan> {
        if (end <= start) return emptyList()
        var lo = 0
        var hi = spans.size
        while (lo < hi) { // first span with s.end > start
            val mid = (lo + hi) ushr 1
            if (spans[mid].end > start) hi = mid else lo = mid + 1
        }
        val out = ArrayList<TextSpan>()
        var i = lo
        while (i < spans.size && spans[i].start < end) {
            out += spans[i]
            i++
        }
        return out
    }

    /** Highlight rectangles for [start, end): spans on the same source line are merged into one box. */
    fun boxesIn(start: Int, end: Int): List<HighlightBox> {
        val out = ArrayList<HighlightBox>()
        var cur: HighlightBox? = null
        for (s in spansIn(start, end)) {
            val c = cur
            if (c != null && c.pageIndex == s.pageIndex && c.blockId == s.blockId &&
                c.paragraphIndex == s.paragraphIndex && c.lineIndex == s.lineIndex
            ) {
                val merged = OcrBox(c.px, c.norm).union(s.box)
                cur = c.copy(px = merged.px, norm = merged.norm)
            } else {
                if (c != null) out += c
                cur = HighlightBox(s.pageIndex, s.blockId, s.paragraphIndex, s.lineIndex, s.box.px, s.box.norm)
            }
        }
        cur?.let { out += it }
        return out
    }

    /** The paragraph range containing [offset] (or the nearest following one when on a separator), or null at the end. */
    fun paragraphAt(offset: Int): ParagraphRange? {
        var lo = 0
        var hi = paragraphs.size
        while (lo < hi) { // first paragraph with end > offset
            val mid = (lo + hi) ushr 1
            if (paragraphs[mid].end > offset) hi = mid else lo = mid + 1
        }
        return paragraphs.getOrNull(lo)
    }
}

object OcrTextMapBuilder {

    private data class WordRef(
        val word: OcrWord,
        val text: String,
        val pageIndex: Int,
        val blockId: String,
        val role: BlockRole,
        val paragraphIndex: Int,
        val lineIndex: Int,
        val wordIndex: Int,
    ) {
        fun sameLine(o: WordRef): Boolean =
            pageIndex == o.pageIndex && blockId == o.blockId && paragraphIndex == o.paragraphIndex && lineIndex == o.lineIndex
    }

    private class ChainItem(val page: OcrPage, val block: OcrBlock, val paragraph: OcrParagraph)

    fun build(pages: List<OcrPage>, policy: SpeechPolicy = SpeechPolicy()): OcrTextMap {
        val sb = StringBuilder()
        val spans = ArrayList<TextSpan>()
        val ranges = ArrayList<ParagraphRange>()
        for (chain in chains(pages, policy)) {
            val words = flatten(chain, policy)
            if (words.isEmpty()) continue
            if (sb.isNotEmpty()) sb.append(policy.paragraphSeparator)
            val start = sb.length
            emitWords(words, policy, sb, spans)
            if (sb.length == start) continue
            val first = chain.first()
            ranges += ParagraphRange(
                start = start,
                end = sb.length,
                paragraphId = first.page.paragraphId(first.block, first.paragraph),
                sourceParagraphIds = chain.map { it.page.paragraphId(it.block, it.paragraph) },
                pageIndex = first.page.pageIndex,
                role = first.block.role,
            )
        }
        return OcrTextMap(sb.toString(), spans, ranges, normalizerVersion = policy.normalizerVersion)
    }

    private fun chains(pages: List<OcrPage>, policy: SpeechPolicy): List<List<ChainItem>> {
        val chains = ArrayList<MutableList<ChainItem>>()
        for (page in pages.sortedBy { it.pageIndex }) {
            for (block in page.blocks.sortedBy { it.readingOrder }) {
                if (block.role !in policy.effectiveRoles()) continue
                for (paragraph in block.paragraphs) {
                    val item = ChainItem(page, block, paragraph)
                    val last = chains.lastOrNull()
                    if (paragraph.continuesPrevious && last != null) last += item else chains += mutableListOf(item)
                }
            }
        }
        return chains
    }

    private fun flatten(chain: List<ChainItem>, policy: SpeechPolicy): List<WordRef> {
        val out = ArrayList<WordRef>()
        for (item in chain) {
            item.paragraph.lines.forEachIndexed { li, line ->
                line.words.forEachIndexed { wi, word ->
                    val minConf = policy.minWordConfidence
                    val conf = word.confidence
                    if (minConf != null && conf != null && conf < minConf) return@forEachIndexed
                    val cleaned = SpeakableTextNormalizer.cleanToken(word.text)
                    if (cleaned.isEmpty()) return@forEachIndexed
                    out += WordRef(word, cleaned, item.page.pageIndex, item.block.id, item.block.role, item.paragraph.index, li, wi)
                }
            }
        }
        return out
    }

    private fun emitWords(words: List<WordRef>, policy: SpeechPolicy, sb: StringBuilder, spans: MutableList<TextSpan>) {
        var i = 0
        var firstInParagraph = true
        while (i < words.size) {
            val a = words[i]
            val b = words.getOrNull(i + 1)
            val decision = if (policy.dehyphenate && b != null && !a.sameLine(b)) {
                DeHyphenator.decide(a.text, b.text, policy.hyphenRules)
            } else {
                HyphenDecision.NO_JOIN
            }
            val leftText = if (decision == HyphenDecision.JOIN_DROP_HYPHEN) a.text.dropLast(1) else a.text
            if (!firstInParagraph && SpeakableTextNormalizer.needsSpace(sb.last(), leftText.first())) sb.append(' ')
            firstInParagraph = false
            when (decision) {
                HyphenDecision.NO_JOIN -> {
                    emit(a, leftText, partial = false, sb, spans)
                    i += 1
                }
                HyphenDecision.JOIN_DROP_HYPHEN -> {
                    val second = checkNotNull(b)
                    emit(a, leftText, partial = true, sb, spans)
                    emit(second, second.text, partial = true, sb, spans)
                    i += 2
                }
                HyphenDecision.JOIN_KEEP_HYPHEN -> {
                    val second = checkNotNull(b)
                    emit(a, leftText, partial = false, sb, spans)
                    emit(second, second.text, partial = false, sb, spans)
                    i += 2
                }
            }
        }
    }

    private fun emit(ref: WordRef, text: String, partial: Boolean, sb: StringBuilder, spans: MutableList<TextSpan>) {
        val start = sb.length
        sb.append(text)
        spans += TextSpan(
            start = start,
            end = sb.length,
            pageIndex = ref.pageIndex,
            blockId = ref.blockId,
            paragraphIndex = ref.paragraphIndex,
            lineIndex = ref.lineIndex,
            wordIndex = ref.wordIndex,
            box = ref.word.box,
            role = ref.role,
            confidence = ref.word.confidence,
            partial = partial,
        )
    }

    internal fun needsSpace(prev: Char, next: Char): Boolean = SpeakableTextNormalizer.needsSpace(prev, next)
}
