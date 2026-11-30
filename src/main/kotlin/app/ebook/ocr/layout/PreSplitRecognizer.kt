// :ocr/src/main/kotlin/app/ebook/ocr/layout/PreSplitRecognizer.kt
//
// Android glue for ColumnPreSplitter: downsample -> InkMap -> crops -> one engine call per crop -> PreSplitMerge.
// Bitmaps created here are recycled here, only after every engine call has returned (never on cancellation while an engine
// may still read them: if the coroutine is cancelled the crops are left to the GC, same rule as MlKitOcrEngine).
// Not exercised on a device; the pure parts (ColumnPreSplitter, PreSplitMerge) are JVM-tested.

package app.ebook.ocr.layout

import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.core.graphics.scale
import app.ebook.ocr.OcrEngine
import app.ebook.ocr.OcrImage
import app.ebook.ocr.OcrPageResult
import app.ebook.ocr.OcrRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** When to run the image-level column pre-split in front of an engine. */
enum class PreSplitMode {
    /** Never (engine is trusted, or the page is known single column). */
    NEVER,

    /** Only for engines whose capabilities.readingOrder is false. */
    WHEN_ENGINE_LACKS_ORDER,

    /** Always (default for PP-OCR; the benchmark's 74-77 % CER on two-column pages). */
    ALWAYS,
}

class PreSplitRecognizer(
    private val params: PreSplitParams = PreSplitParams(),
    /** Working width for gutter detection. 1000 px is a heuristic (UNVERIFIED on phone scans). */
    private val workingWidth: Int = 1000,
) {
    fun shouldSplit(mode: PreSplitMode, engine: OcrEngine): Boolean = when (mode) {
        PreSplitMode.NEVER -> false
        PreSplitMode.ALWAYS -> true
        PreSplitMode.WHEN_ENGINE_LACKS_ORDER -> !engine.capabilities.readingOrder
    }

    suspend fun recognize(engine: OcrEngine, source: Bitmap, request: OcrRequest): OcrPageResult {
        val upright = withContext(Dispatchers.Default) { rotated(source, request.rotationDegrees) }
        val crops = withContext(Dispatchers.Default) { plan(upright) }
        val noRotation = request.copy(rotationDegrees = 0)
        if (crops.size == 1 && crops[0].kind == CropKind.WHOLE_PAGE) {
            val r = engine.recognize(OcrImage.BitmapImage(upright), noRotation)
            if (upright !== source) upright.recycle()
            return r
        }
        val bitmaps = mutableListOf<Bitmap>()
        try {
            val parts = crops.map { crop ->
                val r = crop.rect
                val bmp = Bitmap.createBitmap(upright, r.left, r.top, r.width, r.height)
                if (bmp !== upright) bitmaps += bmp
                CropResult(crop, engine.recognize(OcrImage.BitmapImage(bmp), noRotation))
            }
            val merged = PreSplitMerge.merge(parts, upright.width, upright.height)
            bitmaps.forEach { it.recycle() }
            if (upright !== source) upright.recycle()
            return merged
        } catch (e: CancellationException) {
            throw e // crops intentionally not recycled: an engine may still be reading one
        } catch (e: Throwable) {
            bitmaps.forEach { it.recycle() }
            if (upright !== source) upright.recycle()
            throw e
        }
    }

    /** Crops in the coordinates of [upright]. Cheap enough to also run from a settings preview. */
    fun plan(upright: Bitmap): List<PageCrop> {
        val ww = minOf(workingWidth, upright.width)
        val hh = maxOf(1, (upright.height.toLong() * ww / upright.width).toInt())
        val small = if (ww == upright.width) upright else upright.scale(ww, hh)
        val px = IntArray(ww * hh)
        small.getPixels(px, 0, ww, 0, 0, ww, hh)
        if (small !== upright) small.recycle()
        val lum = IntArray(px.size) { i ->
            val c = px[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            (299 * r + 587 * g + 114 * b) / 1000
        }
        val crops = ColumnPreSplitter.split(InkMap.fromLuminance(lum, ww, hh), params)
        return crops.map { it.scaled(ww, hh, upright.width, upright.height) }
    }

    private fun rotated(src: Bitmap, degrees: Int): Bitmap {
        val d = ((degrees % 360) + 360) % 360
        if (d == 0) return src
        val m = Matrix().apply { postRotate(d.toFloat()) }
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    }
}
