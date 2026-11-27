// :ocr/src/main/kotlin/app/ebook/ocr/layout/ParagraphJoiner.kt
//
// Decides whether a BODY paragraph continues the previous BODY paragraph across a block boundary
// (column break within a page, or page break) and sets OcrParagraph.continuesPrevious accordingly.
// Idempotent: it recomputes the flag for the first paragraph of every BODY block that has a predecessor.
//
// Rule (language-neutral, no dictionary): join when the previous paragraph does not end a sentence (or ends with a
// hyphen) AND the next one starts with a lower-case letter. A next paragraph that starts upper-case, with a digit or
// with an opening quote is treated as a new paragraph, accepting that a sentence that happens to break right before a
// proper noun will be split (the cost of a wrong split is a short pause; the cost of a wrong join would be a missing pause
// and wrong sentence boundaries).

package app.ebook.ocr.layout

import app.ebook.ocr.BlockRole
import app.ebook.ocr.OcrBlock
import app.ebook.ocr.OcrPage
import app.ebook.ocr.OcrParagraph
import app.ebook.ocr.text.DeHyphenator

object ParagraphJoiner {

    fun shouldJoin(previousText: String, nextText: String): Boolean {
        val prev = previousText.trimEnd()
        val next = nextText.trimStart()
        if (prev.isEmpty() || next.isEmpty()) return false
        if (DeHyphenator.endsWithHyphen(prev) && next.first().isLetter()) return true
        if (ParagraphBuilder.endsSentence(prev)) return false
        val first = next.firstOrNull { it.isLetter() } ?: return false
        return next.first().isLetter() && first.isLowerCase()
    }

    private fun text(p: OcrParagraph): String = p.lines.joinToString(" ") { it.text.trim() }

    /** [pages] must be in document order. Returns new pages; inputs are not mutated. */
    fun apply(pages: List<OcrPage>): List<OcrPage> {
        // Reading-order stream of BODY blocks across pages.
        data class Ref(val pageIdx: Int, val blockIdx: Int)
        val stream = ArrayList<Ref>()
        pages.forEachIndexed { pi, page ->
            page.blocks.forEachIndexed { bi, b -> if (b.role == BlockRole.BODY && b.paragraphs.isNotEmpty()) stream += Ref(pi, bi) }
        }
        val flags = HashMap<Ref, Boolean>()
        for (k in 1 until stream.size) {
            val prevRef = stream[k - 1]
            val ref = stream[k]
            val prevBlock = pages[prevRef.pageIdx].blocks[prevRef.blockIdx]
            val block = pages[ref.pageIdx].blocks[ref.blockIdx]
            // Pages must be adjacent in the source for a page-break join.
            val samePage = prevRef.pageIdx == ref.pageIdx
            val adjacent = samePage || pages[ref.pageIdx].pageIndex == pages[prevRef.pageIdx].pageIndex + 1
            flags[ref] = adjacent && shouldJoin(text(prevBlock.paragraphs.last()), text(block.paragraphs.first()))
        }
        return pages.mapIndexed { pi, page ->
            page.copy(
                blocks = page.blocks.mapIndexed { bi, b ->
                    val flag = flags[Ref(pi, bi)]
                    if (flag == null) b else b.withFirstParagraphContinues(flag)
                },
            )
        }
    }

    private fun OcrBlock.withFirstParagraphContinues(flag: Boolean): OcrBlock =
        copy(paragraphs = paragraphs.mapIndexed { i, p -> if (i == 0) p.copy(continuesPrevious = flag) else p })
}
