// :ocr/src/main/kotlin/app/ebook/ocr/layout/PageAssembler.kt
//
// OcrPageResult (engine output) -> OcrPage (document model): normalization, word synthesis, reading order,
// paragraphs, roles, paragraph joining and quality metrics. Pure Kotlin, deterministic, no I/O: the same input always
// gives the same page, which is what makes the cache key (content + engine + version + preprocessing + PIPELINE_VERSION)
// sound.

package app.ebook.ocr.layout

import app.ebook.ocr.BlockRole
import app.ebook.ocr.EngineInfo
import app.ebook.ocr.OcrBlock
import app.ebook.ocr.OcrBox
import app.ebook.ocr.OcrLine
import app.ebook.ocr.OcrPage
import app.ebook.ocr.OcrPageResult
import app.ebook.ocr.OcrParagraph
import app.ebook.ocr.OcrRect
import app.ebook.ocr.OcrWord
import app.ebook.ocr.PageQuality
import app.ebook.ocr.PreprocessingParams
import app.ebook.ocr.RawLine
import app.ebook.ocr.RawWord
import java.text.Normalizer
import kotlin.math.max
import kotlin.math.roundToInt

data class AssemblerParams(
    val order: ReadingOrderParams = ReadingOrderParams(),
    val paragraphs: ParagraphParams = ParagraphParams(),
    val roles: RoleParams = RoleParams(),
    val lowConfidence: Float = 0.5f,
    /** Page is flagged for review when its mean confidence is below this... */
    val reviewMeanConfidence: Float = 0.80f,
    /** ...or when more than this share of characters has confidence < [lowConfidence]. */
    val reviewLowFraction: Float = 0.15f,
)

class PageAssembler(private val params: AssemblerParams = AssemblerParams()) {

    private val resolver = ReadingOrderResolver(params.order)

    fun assemble(
        pageIndex: Int,
        result: OcrPageResult,
        rotationDegrees: Int = 0,
        preprocessing: PreprocessingParams = PreprocessingParams(),
        headerModel: HeaderFooterModel? = null,
        engineVariant: String? = null,
    ): OcrPage {
        val w = result.imageWidth
        val h = result.imageHeight
        val lines = result.blocks.flatMap { it.lines }.mapNotNull(::normalizeLine)
        val regions = resolver.resolve(lines, w, h)

        // Paragraph drafts, remembering which region each came from.
        val drafts = ArrayList<ParagraphDraft>()
        val regionOf = ArrayList<Int>()
        regions.forEachIndexed { ri, region ->
            for (paragraphLines in ParagraphBuilder.split(region.lines, params.paragraphs)) {
                val box = OcrRect.enclosing(paragraphLines.map { it.box }) ?: continue
                drafts += ParagraphDraft(paragraphLines, box, region.columnIndex, region.columnCount)
                regionOf += ri
            }
        }
        val decisions = RoleClassifier.classify(drafts, w, h, headerModel, params.roles)

        // Group consecutive drafts of the same region and role into blocks.
        val blocks = ArrayList<OcrBlock>()
        var i = 0
        while (i < drafts.size) {
            var j = i + 1
            while (j < drafts.size && regionOf[j] == regionOf[i] && decisions[j].role == decisions[i].role) j++
            val group = drafts.subList(i, j)
            val order = blocks.size
            val paragraphs = group.mapIndexed { pi, d -> toParagraph(pi, d, w, h) }
            val blockBox = OcrRect.enclosing(group.map { it.box }) ?: OcrRect(0, 0, 0, 0)
            val region = regions[regionOf[i]]
            blocks += OcrBlock(
                id = "p$pageIndex-b$order",
                readingOrder = order,
                role = decisions[i].role,
                roleConfidence = decisions.subList(i, j).minOf { it.confidence },
                box = OcrBox.of(blockBox, w, h),
                paragraphs = paragraphs,
                columnIndex = if (region.columnCount > 1) region.columnIndex else null,
            )
            i = j
        }

        val page = OcrPage(
            pageIndex = pageIndex,
            imageWidth = w,
            imageHeight = h,
            rotationDegrees = rotationDegrees,
            blocks = blocks,
            languages = languagesOf(result, lines),
            engine = EngineInfo(result.engineId, result.engineVersion, engineVariant),
            preprocessing = preprocessing,
            quality = quality(blocks, regions.maxOfOrNull { it.columnCount } ?: 1),
        )
        return ParagraphJoiner.apply(listOf(page)).first()
    }

    // ---- normalization -------------------------------------------------------------------------------------------

    private fun clean(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFC)
            .map { c -> if (c == '\u00A0') ' ' else if (c.isISOControl()) ' ' else c }
            .joinToString("")
            .trim()

    private fun normalizeLine(line: RawLine): RawLine? {
        val text = clean(line.text)
        if (text.isEmpty() || line.box.width <= 0 || line.box.height <= 0) return null
        val words = line.words.mapNotNull { wd ->
            val t = clean(wd.text)
            if (t.isEmpty()) null else wd.copy(text = t)
        }
        return line.copy(text = text, words = words)
    }

    private fun languagesOf(result: OcrPageResult, lines: List<RawLine>): List<String> {
        val declared = result.languages.filter { it.isNotBlank() && it != "und" }
        if (declared.isNotEmpty()) return declared.distinct()
        return lines.filter { !it.language.isNullOrBlank() && it.language != "und" }
            .groupBy { it.language.orEmpty() }
            .entries.sortedByDescending { e -> e.value.sumOf { it.text.length } }
            .map { it.key }
    }

    // ---- conversion ----------------------------------------------------------------------------------------------

    private fun toParagraph(index: Int, d: ParagraphDraft, w: Int, h: Int): OcrParagraph =
        OcrParagraph(
            index = index,
            lines = d.lines.map { toLine(it, w, h) },
            box = OcrBox.of(d.box, w, h),
        )

    private fun toLine(line: RawLine, w: Int, h: Int): OcrLine {
        val language = line.language?.takeIf { it.isNotBlank() && it != "und" }
        val rawWords = line.words
        val words = if (rawWords.isNotEmpty()) {
            rawWords.map { wd ->
                OcrWord(wd.text, OcrBox.of(clampInto(wd.box, line.box), w, h), wd.confidence, language, wd.quad, synthesized = false)
            }
        } else {
            synthesizeWords(line, language, w, h)
        }
        return OcrLine(line.text, OcrBox.of(line.box, w, h), line.confidence, words, language, line.angleDegrees)
    }

    private fun clampInto(box: OcrRect, outer: OcrRect): OcrRect =
        // Engines occasionally return a word box that pokes out of its line box by a pixel or two; keep geometry nested.
        OcrRect.ofCorners(
            box.left.coerceIn(outer.left, outer.right), box.top.coerceIn(outer.top, outer.bottom),
            box.right.coerceIn(outer.left, outer.right), box.bottom.coerceIn(outer.top, outer.bottom),
        )

    /** Splits a word-less line proportionally to character counts. Boxes are approximate and flagged synthesized. */
    private fun synthesizeWords(line: RawLine, language: String?, w: Int, h: Int): List<OcrWord> {
        val tokens = tokenize(line.text)
        if (tokens.isEmpty()) return emptyList()
        val totalChars = max(1, tokens.sumOf { it.length } + (tokens.size - 1))
        val width = line.box.width.toFloat()
        var cursor = 0
        return tokens.map { t ->
            val x0 = line.box.left + (width * cursor / totalChars).roundToInt()
            cursor += t.length
            val x1 = line.box.left + (width * cursor / totalChars).roundToInt()
            cursor += 1 // the separating space
            val box = OcrRect(x0.coerceAtMost(line.box.right), line.box.top, max(x0, x1).coerceAtMost(line.box.right), line.box.bottom)
            OcrWord(t, OcrBox.of(box, w, h), line.confidence, language, quad = null, synthesized = true)
        }
    }

    private fun tokenize(text: String): List<String> {
        val parts = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        // Scripts written without spaces: one token per code point so highlighting has a usable granularity.
        if (parts.size == 1 && parts[0].any { isNoSpaceScript(it) }) {
            return parts[0].codePoints().toArray().map { String(Character.toChars(it)) }
        }
        return parts
    }

    private fun isNoSpaceScript(c: Char): Boolean = when (Character.UnicodeScript.of(c.code)) {
        Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA, Character.UnicodeScript.THAI -> true
        else -> false
    }

    // ---- quality -------------------------------------------------------------------------------------------------

    private fun quality(blocks: List<OcrBlock>, columns: Int): PageQuality {
        var chars = 0
        var words = 0
        var confChars = 0
        var weighted = 0.0
        var lowChars = 0
        val angles = ArrayList<Float>()
        for (b in blocks) for (l in b.lines) {
            l.angleDegrees?.let { angles += it }
            for (wd in l.words) {
                words++
                chars += wd.text.length
                val c = wd.confidence ?: l.confidence ?: continue
                confChars += wd.text.length
                weighted += c * wd.text.length
                if (c < params.lowConfidence) lowChars += wd.text.length
            }
        }
        val mean = if (confChars == 0) null else (weighted / confChars).toFloat()
        val low = if (confChars == 0) null else lowChars.toFloat() / confChars
        val needsReview = words == 0 ||
            (mean != null && mean < params.reviewMeanConfidence) ||
            (low != null && low > params.reviewLowFraction)
        return PageQuality(
            meanConfidence = mean,
            lowConfidenceFraction = low,
            wordCount = words,
            charCount = chars,
            columnCount = columns,
            medianLineAngleDegrees = if (angles.isEmpty()) null else ReadingOrderResolver.median(angles),
            needsReview = needsReview,
        )
    }
}

/** Convenience for tests and tools: a RawWord list for a line from text split on spaces with proportional boxes. */
internal fun rawWordsOf(text: String, box: OcrRect, confidence: Float?): List<RawWord> {
    val tokens = text.split(' ').filter { it.isNotEmpty() }
    if (tokens.isEmpty()) return emptyList()
    val total = tokens.sumOf { it.length } + tokens.size - 1
    var cursor = 0
    return tokens.map { t ->
        val x0 = box.left + (box.width.toFloat() * cursor / total).roundToInt()
        cursor += t.length
        val x1 = box.left + (box.width.toFloat() * cursor / total).roundToInt()
        cursor += 1
        RawWord(t, OcrRect(x0, box.top, max(x0, x1), box.bottom), confidence)
    }
}
