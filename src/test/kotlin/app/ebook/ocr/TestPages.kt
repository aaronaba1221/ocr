package app.ebook.ocr

import kotlin.math.roundToInt

/** Synthetic line/page builders for JVM tests. Characters are 14 px wide, lines 30 px high. */
internal object TestPages {
    const val CHAR_W = 14
    const val LINE_H = 30

    fun line(
        text: String,
        x: Int,
        y: Int,
        h: Int = LINE_H,
        conf: Float? = 0.95f,
        width: Int = text.length * CHAR_W,
        language: String? = "en",
        withWords: Boolean = true,
    ): RawLine {
        val box = OcrRect(x, y, x + width, y + h)
        val words = if (withWords) wordsOf(text, box, conf) else emptyList()
        return RawLine(text = text, box = box, confidence = conf, words = words, language = language)
    }

    fun wordsOf(text: String, box: OcrRect, conf: Float?): List<RawWord> {
        val tokens = text.split(' ').filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()
        val total = tokens.sumOf { it.length } + tokens.size - 1
        var cursor = 0
        return tokens.map { t ->
            val x0 = box.left + (box.width.toFloat() * cursor / total).roundToInt()
            cursor += t.length
            val x1 = box.left + (box.width.toFloat() * cursor / total).roundToInt()
            cursor += 1
            RawWord(t, OcrRect(x0, box.top, maxOf(x0 + 1, x1), box.bottom), conf)
        }
    }

    /** n lines "<tag>01 lorem ipsum dolor sit" stacked at 40 px pitch (10 px gap) starting at (x, y0). */
    fun column(tag: String, x: Int, y0: Int, n: Int, pitch: Int = 40, width: Int = 340): List<RawLine> =
        (1..n).map { i -> line("$tag${i.toString().padStart(2, '0')} lorem ipsum dolor sit amet", x, y0 + (i - 1) * pitch, width = width) }

    fun result(lines: List<RawLine>, w: Int = 1000, h: Int = 1400, engine: String = "test-engine"): OcrPageResult =
        OcrPageResult(
            blocks = listOf(RawBlock(readingOrderIndex = 0, box = OcrRect.enclosing(lines.map { it.box }) ?: OcrRect(0, 0, 1, 1), lines = lines)),
            imageWidth = w,
            imageHeight = h,
            detectedRotationDegrees = null,
            languages = listOf("en"),
            engineId = engine,
            engineVersion = "0",
            elapsedMillis = 1,
        )
}
