// :ocr/src/main/kotlin/app/ebook/ocr/OcrGeometry.kt
//
// Geometry value types shared by the engine contract (OcrEngine.kt) and the document model (OcrDocumentModel.kt).
// Pure Kotlin + kotlinx.serialization, no Android types, so it is unit-testable on the JVM.
//
// Conventions (same as the benchmark draft /workspace/ocr-bench/OcrEngine.kt):
//  * Pixel space: origin top-left, x to the right, y down, in pixels of the *upright* image that was OCRed.
//  * OcrRect.right / .bottom are exclusive.
//  * Normalized space: 0f..1f of the upright image width/height, same origin.

package app.ebook.ocr

import kotlinx.serialization.Serializable

@Serializable
data class OcrPoint(val x: Float, val y: Float)

/** Axis-aligned box in image pixels. right/bottom are exclusive. Always satisfies right >= left and bottom >= top. */
@Serializable
data class OcrRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    init {
        require(right >= left && bottom >= top) { "inverted rect: $left,$top,$right,$bottom" }
    }

    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f
    val isEmpty: Boolean get() = width == 0 || height == 0

    fun union(other: OcrRect): OcrRect = OcrRect(
        minOf(left, other.left), minOf(top, other.top), maxOf(right, other.right), maxOf(bottom, other.bottom),
    )

    /** Length of the vertical overlap with [other], in pixels (0 if disjoint). */
    fun verticalOverlap(other: OcrRect): Int = maxOf(0, minOf(bottom, other.bottom) - maxOf(top, other.top))

    /** Length of the horizontal overlap with [other], in pixels (0 if disjoint). */
    fun horizontalOverlap(other: OcrRect): Int = maxOf(0, minOf(right, other.right) - maxOf(left, other.left))

    companion object {
        /** Builds a rect from any two opposite corners, so engines that emit inverted boxes cannot crash the pipeline. */
        fun ofCorners(x0: Int, y0: Int, x1: Int, y1: Int): OcrRect =
            OcrRect(minOf(x0, x1), minOf(y0, y1), maxOf(x0, x1), maxOf(y0, y1))

        /** Smallest rect containing all of [rects], or null for an empty input. */
        fun enclosing(rects: Iterable<OcrRect>): OcrRect? = rects.reduceOrNull { a, b -> a.union(b) }
    }
}

/** Optional rotated quad (clockwise from top-left) for skewed text; engines that only give AABBs leave it null. */
@Serializable
data class OcrQuad(val points: List<OcrPoint>) {
    init {
        require(points.size == 4) { "quad needs exactly 4 points, got ${points.size}" }
    }
}

/** Box in normalized page coordinates, 0f..1f. */
@Serializable
data class NormRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    fun union(other: NormRect): NormRect = NormRect(
        minOf(left, other.left), minOf(top, other.top), maxOf(right, other.right), maxOf(bottom, other.bottom),
    )
}

/**
 * A box in both coordinate systems. Pixels are authoritative for the page image stored in the cache;
 * normalized boxes survive re-rendering at another DPI and are what the Python render tool / overlays should use.
 */
@Serializable
data class OcrBox(val px: OcrRect, val norm: NormRect) {
    fun union(other: OcrBox): OcrBox = OcrBox(px.union(other.px), norm.union(other.norm))

    companion object {
        fun of(px: OcrRect, imageWidth: Int, imageHeight: Int): OcrBox {
            require(imageWidth > 0 && imageHeight > 0) { "image size must be positive" }
            val w = imageWidth.toFloat()
            val h = imageHeight.toFloat()
            return OcrBox(
                px,
                NormRect(
                    (px.left / w).coerceIn(0f, 1f),
                    (px.top / h).coerceIn(0f, 1f),
                    (px.right / w).coerceIn(0f, 1f),
                    (px.bottom / h).coerceIn(0f, 1f),
                ),
            )
        }
    }
}
