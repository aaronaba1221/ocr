// :ocr/src/main/kotlin/app/ebook/ocr/layout/PreSplitMerge.kt
//
// Merges per-crop OcrPageResults (from ColumnPreSplitter crops) back into one page result in full-page pixel coordinates.
// Pure Kotlin. Block order = crop order (header band, left, right); readingOrderIndex is renumbered globally so that
// ReadingOrderResolver, which does not trust engine order anyway, still sees consistent hints.

package app.ebook.ocr.layout

import app.ebook.ocr.OcrPageResult
import app.ebook.ocr.OcrPoint
import app.ebook.ocr.OcrQuad
import app.ebook.ocr.OcrRect
import app.ebook.ocr.RawBlock
import app.ebook.ocr.RawLine
import app.ebook.ocr.RawWord

class CropResult(val crop: PageCrop, val result: OcrPageResult)

object PreSplitMerge {
    fun merge(parts: List<CropResult>, pageWidth: Int, pageHeight: Int): OcrPageResult {
        require(parts.isNotEmpty()) { "nothing to merge" }
        if (parts.size == 1 && parts[0].crop.kind == CropKind.WHOLE_PAGE) return parts[0].result.copy(imageWidth = pageWidth, imageHeight = pageHeight)
        var order = 0
        val blocks = parts.flatMap { part ->
            val dx = part.crop.rect.left
            val dy = part.crop.rect.top
            part.result.blocks.map { b ->
                RawBlock(
                    readingOrderIndex = order++,
                    box = b.box.shift(dx, dy),
                    lines = b.lines.map { it.shift(dx, dy) },
                    kind = b.kind,
                    confidence = b.confidence,
                )
            }
        }
        val first = parts.first().result
        return OcrPageResult(
            blocks = blocks,
            imageWidth = pageWidth,
            imageHeight = pageHeight,
            detectedRotationDegrees = first.detectedRotationDegrees,
            languages = parts.flatMap { it.result.languages }.distinct(),
            engineId = first.engineId,
            engineVersion = first.engineVersion,
            elapsedMillis = parts.sumOf { it.result.elapsedMillis },
            raw = null,
        )
    }

    private fun OcrRect.shift(dx: Int, dy: Int) = OcrRect(left + dx, top + dy, right + dx, bottom + dy)

    private fun OcrQuad.shift(dx: Int, dy: Int) = OcrQuad(points.map { OcrPoint(it.x + dx, it.y + dy) })

    private fun RawWord.shift(dx: Int, dy: Int) = copy(box = box.shift(dx, dy), quad = quad?.shift(dx, dy))

    private fun RawLine.shift(dx: Int, dy: Int) =
        copy(box = box.shift(dx, dy), quad = quad?.shift(dx, dy), words = words.map { it.shift(dx, dy) })
}
