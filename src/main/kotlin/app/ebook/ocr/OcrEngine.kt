// :ocr/src/main/kotlin/app/ebook/ocr/OcrEngine.kt
//
// Engine contract. Adopted from the benchmark task's draft (/workspace/ocr-bench/OcrEngine.kt, read-only, not modified)
// with these deliberate deviations, all listed in DESIGN.md section 1.4:
//   * Engine-level hierarchy renamed OcrBlock/OcrLine/OcrWord -> RawBlock/RawLine/RawWord, because the names
//     OcrPage/OcrBlock/OcrLine/OcrWord are reserved for the enriched document model (OcrDocumentModel.kt).
//   * OcrQuad uses a List<OcrPoint> instead of two FloatArrays (data-class equality + serialization).
//   * OcrEngineRouter is replaced by OcrEngineRegistry (OcrEngineRegistry.kt), which adds a quality gate.
//   * OcrPageResult.meanConfidence() helper.
// Everything else (OcrRequest, OcrCapabilities, OcrProgress, OcrImage, OcrException, OcrEngine) is kept name-for-name.
//
// Rules for implementations:
//  * Geometry is in PIXELS of the image handed to recognize(), after the engine applied request.rotationDegrees,
//    even when the engine internally downscaled (scale back before returning).
//  * Engines only report what they see. Column/reading-order reconstruction, header/footer removal, de-hyphenation and
//    paragraph joining are done by the pipeline (layout package), never by an engine.
//  * Confidence is 0f..1f or null (= engine does not report one). Never fabricate 1.0.
//  * recognize() is a suspend function, never blocks the caller's thread, and cooperates with cancellation
//    (see each engine for what "cancel" can and cannot abort natively). No GlobalScope, no `!!`.
//  * close() releases native models; it is idempotent and engines stay reusable afterwards (lazy re-init).

package app.ebook.ocr

import android.graphics.Bitmap
import kotlinx.coroutines.flow.Flow
import java.io.File

/** Hierarchy level for engines that cannot report it ("synthesized" blocks) is stated in [OcrCapabilities]. */
data class RawWord(
    val text: String,
    val box: OcrRect,
    /** 0f..1f, null if unavailable. */
    val confidence: Float?,
    val quad: OcrQuad? = null,
)

data class RawLine(
    /** Engine's own line text (may differ from words joined by ' ' for CJK / no-space scripts). */
    val text: String,
    val box: OcrRect,
    val confidence: Float?,
    /** Empty if [OcrCapabilities.wordLevel] is false. */
    val words: List<RawWord> = emptyList(),
    val quad: OcrQuad? = null,
    /** BCP-47 or ISO 15924 (e.g. "fr", "Latn"); null if unknown. ML Kit reports "und" for undetermined: map to null. */
    val language: String? = null,
    /** Baseline angle in degrees, clockwise-positive after upright rotation; null if unknown. */
    val angleDegrees: Float? = null,
)

enum class BlockKind { TEXT, TABLE, FIGURE_CAPTION, HEADER, FOOTER, PAGE_NUMBER, UNKNOWN }

data class RawBlock(
    /** Engine-provided reading order (0-based) or null. Never trusted on multi-column pages. */
    val readingOrderIndex: Int?,
    val box: OcrRect,
    val lines: List<RawLine>,
    val kind: BlockKind = BlockKind.TEXT,
    val confidence: Float? = null,
) {
    val text: String get() = lines.joinToString("\n") { it.text }
}

data class OcrPageResult(
    val blocks: List<RawBlock>,
    /** Size of the (rotated) image the geometry refers to. */
    val imageWidth: Int,
    val imageHeight: Int,
    /** Rotation the engine applied/detected so that text is upright (0/90/180/270); null = engine did not look. */
    val detectedRotationDegrees: Int?,
    /** Languages actually used or detected (BCP-47). */
    val languages: List<String>,
    val engineId: String,
    /** Filled from the library/build config at runtime; never a hand-typed literal. */
    val engineVersion: String?,
    val elapsedMillis: Long,
    /** Engine-native raw payload for debugging / re-export (e.g. hOCR from Tesseract). Not persisted by default. */
    val raw: String? = null,
) {
    /** Plain text in the order given. The pipeline reorders before using text for export or TTS. */
    val text: String get() = blocks.joinToString("\n\n") { it.text }

    /** Character-weighted mean of line confidences; null when no line reports one. */
    fun meanConfidence(): Float? {
        var weighted = 0.0
        var chars = 0
        for (block in blocks) {
            for (line in block.lines) {
                val c = line.confidence ?: continue
                val n = line.text.length
                weighted += c * n
                chars += n
            }
        }
        return if (chars == 0) null else (weighted / chars).toFloat()
    }
}

enum class PageSegmentation {
    /** Let the engine decide (Tesseract PSM_AUTO; ML Kit and PP-OCR ignore). */
    AUTO,
    /** One uniform block of text, one column. */
    SINGLE_BLOCK,
    /** Multi-column page, request column-aware ordering where the engine supports it. */
    MULTI_COLUMN,
    /** Sparse text: find as much as possible in no particular order. */
    SPARSE,
    SINGLE_LINE,
}

enum class OcrSpeedHint { FAST, BALANCED, ACCURATE }

/** BCP-47 tag plus optional explicit ISO 15924 script. Engines map to their own model ids. */
data class OcrLanguage(val bcp47: String, val script: String? = null) {
    /** Primary language subtag, lower-case ("fr-CA" -> "fr"). */
    val primary: String get() = bcp47.substringBefore('-').lowercase()
}

data class OcrRequest(
    /** Ordered by priority. Empty = engine default (Latin/English). Hints, not guarantees. */
    val languageHints: List<OcrLanguage> = emptyList(),
    val segmentation: PageSegmentation = PageSegmentation.AUTO,
    val speed: OcrSpeedHint = OcrSpeedHint.BALANCED,
    /** Clockwise rotation to apply before recognition (from scanner/EXIF). */
    val rotationDegrees: Int = 0,
    /** Downscale the long side to at most this many px before inference (null = engine default). Memory/battery guard. */
    val maxLongSidePx: Int? = null,
    /** Ask for word-level boxes if the engine can; may cost time. */
    val wantWords: Boolean = true,
    /** Cap CPU threads; the app lowers this under thermal throttling. null = engine default. */
    val maxThreads: Int? = null,
    /** Drop words/lines below this confidence (0f..1f); null keeps everything and lets the pipeline decide. */
    val minConfidence: Float? = null,
    /**
     * Optional per-page cap for engines that honour it (Tesseract does). When set, the engine stops the
     * native run, drops the session on the worker thread, and fails the page rather than waiting for a
     * recognize that may not abort (layout analysis has no cancel check). null = no cap. Added 2026-11-27.
     */
    val pageTimeoutMs: Long? = null,
)

data class OcrCapabilities(
    val wordLevel: Boolean,
    val wordConfidence: Boolean,
    val lineConfidence: Boolean,
    /** True if blocks are real layout blocks, false if synthesized. */
    val blockStructure: Boolean,
    /** Engine attempts column-aware ordering. */
    val readingOrder: Boolean,
    val rotatedQuads: Boolean,
    val orientationDetection: Boolean,
    /** False if models are fetched on demand (e.g. unbundled ML Kit via Play services). */
    val fullyOffline: Boolean,
    val needsGooglePlayServices: Boolean,
    /** BCP-47 primary subtags or ISO 15924 script names the engine can serve right now. */
    val supportedLanguages: Set<String>,
    /** SPDX id of the engine library; models may differ, see LICENSES.md. */
    val licenseSpdx: String,
)

sealed interface OcrProgress {
    /** e.g. "detect", "recognize". */
    data class Stage(val name: String, val fraction: Float) : OcrProgress
    data class ModelDownload(val modelId: String, val bytesDone: Long, val bytesTotal: Long?) : OcrProgress
}

sealed interface OcrImage {
    /** Caller keeps ownership; engines must not recycle it. */
    data class BitmapImage(val bitmap: Bitmap) : OcrImage

    /** JPEG/PNG file in app-private storage. Preferred for big pages: engines can decode with sampling. */
    data class FileImage(val file: File) : OcrImage
}

sealed class OcrException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class ModelMissing(val modelId: String) : OcrException("OCR model not available: $modelId")
    class UnsupportedLanguage(val language: OcrLanguage) : OcrException("Language not supported: ${language.bcp47}")
    class OutOfMemory(cause: Throwable) : OcrException("Out of memory during OCR", cause)
    class EngineFailure(message: String, cause: Throwable? = null) : OcrException(message, cause)
}

interface OcrEngine : AutoCloseable {
    /** Stable id used in settings and saved per-page state: "mlkit-v2", "tesseract4android", "ppocrv5-onnx". */
    val id: String
    val displayName: String
    val capabilities: OcrCapabilities

    /**
     * Cheap check: can this engine serve [request] right now (models present, language supported, Play services
     * available)? Must not block on I/O beyond a file-exists check. Used by the registry to pick a fallback.
     */
    suspend fun canServe(request: OcrRequest): Boolean

    /**
     * Load/download whatever is needed for [languages]. Idempotent. Long downloads must be resumable and report
     * progress. Fails with [OcrException.ModelMissing] if it cannot be satisfied.
     */
    fun prepare(languages: List<OcrLanguage>): Flow<OcrProgress>

    /**
     * Recognize one page. Suspends off the main thread, is cancellable, returns geometry in pixels of the (rotated)
     * input. Throws [OcrException]; never returns partial results silently.
     */
    suspend fun recognize(image: OcrImage, request: OcrRequest = OcrRequest()): OcrPageResult

    /** Release native models/memory. Safe to call twice; the engine lazily re-initializes on the next use. */
    override fun close()
}
