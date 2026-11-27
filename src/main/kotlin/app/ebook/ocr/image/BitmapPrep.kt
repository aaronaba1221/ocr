// :ocr/src/main/kotlin/app/ebook/ocr/image/BitmapPrep.kt
//
// Android-only helper shared by MlKitOcrEngine (play) and TesseractOcrEngine (both flavors): turns an OcrImage into an upright ARGB_8888 Bitmap no larger than a long-side cap, and reports
// the scale factor so recognizers can map boxes back to the pixel space of the image the caller passed in.
// Rotation is applied HERE (not by ML Kit's rotationDegrees) so the geometry contract does not depend on ML Kit's
// coordinate-space semantics for rotated input (UNVERIFIED; see MlKitCoordinateSpaceTest in the corpus plan).

package app.ebook.ocr.image

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import app.ebook.ocr.OcrException
import app.ebook.ocr.OcrImage
import kotlin.math.max

class PreparedBitmap internal constructor(
    val bitmap: Bitmap,
    /** Size of the upright image in the caller's pixel space (before any downscale). */
    val uprightWidth: Int,
    val uprightHeight: Int,
    /** decodedWidth / uprightWidth, <= 1. Divide recognizer coordinates by this to get caller pixels. */
    val scale: Float,
    /** True if [bitmap] is a copy we created and must recycle; false if it is the caller's bitmap. */
    private val owned: Boolean,
) {
    fun releaseIfOwned() {
        if (owned && !bitmap.isRecycled) bitmap.recycle()
    }
}

object BitmapPrep {

    fun prepare(image: OcrImage, rotationDegrees: Int, maxLongSidePx: Int): PreparedBitmap {
        require(rotationDegrees % 90 == 0) { "rotationDegrees must be a multiple of 90, got $rotationDegrees" }
        return try {
            when (image) {
                is OcrImage.BitmapImage -> fromBitmap(image.bitmap, rotationDegrees, maxLongSidePx)
                is OcrImage.FileImage -> fromFile(image, rotationDegrees, maxLongSidePx)
            }
        } catch (e: OutOfMemoryError) {
            throw OcrException.OutOfMemory(e)
        }
    }

    private fun fromBitmap(src: Bitmap, rotation: Int, maxLong: Int): PreparedBitmap {
        val swap = (rotation / 90) % 2 != 0
        val uw = if (swap) src.height else src.width
        val uh = if (swap) src.width else src.height
        val scale = scaleFor(uw, uh, maxLong)
        if (rotation == 0 && scale == 1f && src.config == Bitmap.Config.ARGB_8888) {
            return PreparedBitmap(src, uw, uh, 1f, owned = false)
        }
        val m = Matrix().apply {
            postRotate(((rotation % 360) + 360) % 360f)
            postScale(scale, scale)
        }
        val out = Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
        val converted = if (out.config == Bitmap.Config.ARGB_8888) {
            out
        } else {
            out.copy(Bitmap.Config.ARGB_8888, false) ?: throw OcrException.EngineFailure("bitmap copy to ARGB_8888 failed")
        }
        // createBitmap may hand back the caller's own bitmap for an identity transform: never recycle that one.
        if (converted !== out && out !== src) out.recycle()
        return PreparedBitmap(converted, uw, uh, converted.width.toFloat() / uw, owned = converted !== src)
    }

    private fun fromFile(image: OcrImage.FileImage, rotation: Int, maxLong: Int): PreparedBitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(image.file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw OcrException.EngineFailure("cannot decode image: ${image.file.name}")
        }
        val swap = (rotation / 90) % 2 != 0
        val uw = if (swap) bounds.outHeight else bounds.outWidth
        val uh = if (swap) bounds.outWidth else bounds.outHeight
        val target = scaleFor(uw, uh, maxLong)
        // Power-of-two subsampling at decode time keeps peak memory low; the exact scale is applied afterwards.
        var sample = 1
        while (target <= 1f / (sample * 2)) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeFile(image.file.path, opts)
            ?: throw OcrException.EngineFailure("cannot decode image: ${image.file.name}")
        val residual = target * sample
        val m = Matrix().apply {
            postRotate(((rotation % 360) + 360) % 360f)
            if (residual < 0.999f) postScale(residual, residual)
        }
        val out = if (rotation == 0 && residual >= 0.999f) decoded else {
            Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, m, true).also { if (it !== decoded) decoded.recycle() }
        }
        return PreparedBitmap(out, uw, uh, out.width.toFloat() / uw, owned = true)
    }

    private fun scaleFor(w: Int, h: Int, maxLong: Int): Float {
        val long = max(w, h)
        return if (long <= maxLong) 1f else maxLong.toFloat() / long
    }
}
