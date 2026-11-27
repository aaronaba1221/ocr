// :ocr/src/play/kotlin/app/ebook/ocr/mlkit/MlKitTextMapper.kt  (play flavor only: ML Kit is proprietary, see LICENSES.md)
//
// Maps ML Kit's com.google.mlkit.vision.text.Text hierarchy to the engine contract's RawBlock/RawLine/RawWord.
//
// Verified against the actual bytecode of com.google.android.gms:play-services-mlkit-text-recognition-common 19.1.0 and
// 19.1.1 (javap on the AARs from Google Maven, 2026-11-27): Text.getTextBlocks(), TextBlock.getLines(), Line.getElements(),
// Element.getSymbols(), and on Line/Element/Symbol: getText(), getBoundingBox(), getCornerPoints(), getRecognizedLanguage(),
// getConfidence(): float, getAngle(): float. TextBlock has no confidence or angle.
//
// UNVERIFIED (needs an instrumented test on a device, see CORPUS.md "MlKit contract tests"):
//   * the value range of getConfidence() (assumed 0..1) and that 0.0 means "not reported" (assumed; we map <= 0 to null);
//   * the unit/sign of getAngle() (assumed degrees); it only feeds PageQuality.medianLineAngleDegrees;
//   * whether symbol confidences are populated for every script.
// ML Kit does not guarantee column-aware block order, so readingOrderIndex is passed through only as a hint.

package app.ebook.ocr.mlkit

import android.graphics.Point
import android.graphics.Rect
import app.ebook.ocr.BlockKind
import app.ebook.ocr.OcrPoint
import app.ebook.ocr.OcrQuad
import app.ebook.ocr.OcrRect
import app.ebook.ocr.RawBlock
import app.ebook.ocr.RawLine
import app.ebook.ocr.RawWord
import com.google.mlkit.vision.text.Text
import kotlin.math.roundToInt

internal object MlKitTextMapper {

    /**
     * @param scale decodedWidth / uprightWidth of the bitmap that was recognized (<= 1); coordinates are divided by it.
     * @param imageWidth upright width in caller pixels, used to clamp boxes.
     */
    fun map(
        text: Text,
        scale: Float,
        imageWidth: Int,
        imageHeight: Int,
        wantWords: Boolean,
        minConfidence: Float?,
    ): List<RawBlock> {
        val inv = if (scale > 0f) 1f / scale else 1f
        val blocks = ArrayList<RawBlock>()
        for ((blockIndex, block) in text.textBlocks.withIndex()) {
            val lines = block.lines.mapNotNull { mapLine(it, inv, imageWidth, imageHeight, wantWords, minConfidence) }
            if (lines.isEmpty()) continue
            val blockBox = rect(block.boundingBox, block.cornerPoints, inv, imageWidth, imageHeight)
                ?: OcrRect.enclosing(lines.map { it.box })
                ?: continue
            blocks += RawBlock(
                readingOrderIndex = blockIndex,
                box = blockBox,
                lines = lines,
                kind = BlockKind.TEXT,
                confidence = weightedConfidence(lines.map { it.text.length to it.confidence }),
            )
        }
        return blocks
    }

    private fun mapLine(
        line: Text.Line,
        inv: Float,
        w: Int,
        h: Int,
        wantWords: Boolean,
        minConfidence: Float?,
    ): RawLine? {
        val lineText = line.text
        if (lineText.isBlank()) return null
        val lineBox = rect(line.boundingBox, line.cornerPoints, inv, w, h) ?: return null
        val words = if (wantWords) line.elements.mapNotNull { mapWord(it, inv, w, h) } else emptyList()
        val lineConfidence = confidence(line.confidence)
            ?: weightedConfidence(words.map { it.text.length to it.confidence })
        if (minConfidence != null && lineConfidence != null && lineConfidence < minConfidence) return null
        val keptWords = if (minConfidence == null) words else words.filter { (it.confidence ?: 1f) >= minConfidence }
        return RawLine(
            text = lineText,
            box = lineBox,
            confidence = lineConfidence,
            words = keptWords,
            quad = quad(line.cornerPoints, inv),
            language = language(line.recognizedLanguage),
            angleDegrees = line.angle.takeIf { it.isFinite() },
        )
    }

    private fun mapWord(element: Text.Element, inv: Float, w: Int, h: Int): RawWord? {
        val t = element.text
        if (t.isBlank()) return null
        val box = rect(element.boundingBox, element.cornerPoints, inv, w, h) ?: return null
        // Symbol confidences are the fallback when the element itself reports none.
        val c = confidence(element.confidence) ?: symbolMean(element)
        return RawWord(t, box, c, quad(element.cornerPoints, inv))
    }

    private fun symbolMean(element: Text.Element): Float? {
        val values = element.symbols.mapNotNull { confidence(it.confidence) }
        return if (values.isEmpty()) null else values.average().toFloat()
    }

    /** ML Kit reports 0.0 for "not available"; a genuine 0.0 is vanishingly unlikely, so <= 0 maps to null. */
    private fun confidence(raw: Float): Float? = if (raw.isNaN() || raw <= 0f) null else raw.coerceIn(0f, 1f)

    private fun weightedConfidence(items: List<Pair<Int, Float?>>): Float? {
        var chars = 0
        var weighted = 0.0
        for ((n, c) in items) {
            if (c == null) continue
            chars += n
            weighted += c * n
        }
        return if (chars == 0) null else (weighted / chars).toFloat()
    }

    /** "und" (undetermined) and blanks become null. */
    private fun language(raw: String?): String? = raw?.takeIf { it.isNotBlank() && it != "und" }

    private fun rect(box: Rect?, corners: Array<Point>?, inv: Float, w: Int, h: Int): OcrRect? {
        val bounds = box ?: boundsOf(corners) ?: return null
        val l = (bounds.left * inv).roundToInt().coerceIn(0, w)
        val t = (bounds.top * inv).roundToInt().coerceIn(0, h)
        val r = (bounds.right * inv).roundToInt().coerceIn(0, w)
        val b = (bounds.bottom * inv).roundToInt().coerceIn(0, h)
        return OcrRect.ofCorners(l, t, r, b).takeUnless { it.isEmpty }
    }

    private fun boundsOf(corners: Array<Point>?): Rect? {
        if (corners == null || corners.isEmpty()) return null
        return Rect(corners.minOf { it.x }, corners.minOf { it.y }, corners.maxOf { it.x }, corners.maxOf { it.y })
    }

    private fun quad(corners: Array<Point>?, inv: Float): OcrQuad? {
        if (corners == null || corners.size != 4) return null
        return OcrQuad(corners.map { OcrPoint(it.x * inv, it.y * inv) })
    }
}
