// :ocr/src/play/kotlin/app/ebook/ocr/mlkit/MlKitOcrEngine.kt  (play flavor only: ML Kit is proprietary, see LICENSES.md)
//
// Default OcrEngine: ML Kit Text Recognition v2. One engine instance serves several scripts (Latin always; Devanagari,
// Chinese, Japanese, Korean optionally) by creating one TextRecognizer per script lazily.
//
// Cancellation: TextRecognizer.process() returns a Task that cannot be cancelled. Cancelling the coroutine stops waiting
// (await() is cancellable) and the late result is discarded; the in-flight inference still finishes in the background
// (typically a second or less per page; UNVERIFIED on low-end devices).
// Threading: no thread is blocked while waiting; decoding runs on [decodeDispatcher]; ML Kit inference runs on
// [inferenceExecutor] if given, else on ML Kit's internal executor.
// Lifetime: recognizers hold native models. close() releases them (deferred until in-flight calls finish) and the engine
// re-creates them lazily on the next use, so the app can call close() whenever the OCR queue goes idle.
// Licence: the ML Kit SDK is proprietary, governed by the ML Kit APIs Terms of Service (not open source). It is a
// runtime dependency of this module, not vendored code. See LICENSES.md.

package app.ebook.ocr.mlkit

import app.ebook.ocr.OcrCapabilities
import app.ebook.ocr.OcrEngine
import app.ebook.ocr.OcrException
import app.ebook.ocr.OcrImage
import app.ebook.ocr.OcrLanguage
import app.ebook.ocr.OcrPageResult
import app.ebook.ocr.image.BitmapPrep
import app.ebook.ocr.OcrProgress
import app.ebook.ocr.OcrRequest
import app.ebook.ocr.RawBlock
import com.google.android.gms.tasks.Task
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.TextRecognizerOptionsInterface
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class MlKitOcrEngine(
    private val enabledScripts: Set<MlKitScript> = setOf(MlKitScript.LATIN),
    /**
     * Must stay true. v1 ships the bundled `com.google.mlkit:text-recognition` artifacts only (offline, no Play
     * services, no on-demand model download). The unbundled Play-services line is not a supported configuration.
     */
    private val bundled: Boolean = true,
    /** Library version string from build config (generated from the version catalog), never hand-typed. */
    private val libraryVersion: String? = null,
    private val inferenceExecutor: Executor? = null,
    private val decodeDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** Long-side cap when the request gives none (about 300 DPI on Letter/A4; heuristic, memory guard). */
    private val defaultMaxLongSidePx: Int = 3300,
) : OcrEngine {

    init {
        require(enabledScripts.isNotEmpty()) { "at least one ML Kit script must be enabled" }
        require(bundled) {
            "v1 ships bundled ML Kit only (com.google.mlkit:text-recognition). Unbundled Play-services artifacts are not supported."
        }
    }

    override val id: String = ENGINE_ID
    override val displayName: String = "ML Kit text recognition"

    override val capabilities: OcrCapabilities = OcrCapabilities(
        wordLevel = true,
        wordConfidence = true,
        lineConfidence = true,
        blockStructure = true,
        readingOrder = false,
        rotatedQuads = true,
        orientationDetection = false,
        fullyOffline = true,
        needsGooglePlayServices = false,
        supportedLanguages = MlKitScript.advertised(enabledScripts),
        licenseSpdx = "LicenseRef-Google-MLKit-APIs-Terms",
    )

    private val lock = Any()
    private val recognizers = HashMap<MlKitScript, TextRecognizer>()
    private val inFlight = AtomicInteger(0)

    @Volatile
    private var closeRequested = false

    /** The script to use for [request], or null if the first-priority language has no enabled ML Kit script. */
    internal fun scriptFor(request: OcrRequest): MlKitScript? {
        val first = request.languageHints.firstOrNull() ?: return MlKitScript.LATIN.takeIf { it in enabledScripts }
        return MlKitScript.forLanguage(first)?.takeIf { it in enabledScripts }
    }

    override suspend fun canServe(request: OcrRequest): Boolean = scriptFor(request) != null

    override fun prepare(languages: List<OcrLanguage>): Flow<OcrProgress> = flow {
        // Bundled models need no preparation. For the unbundled variant, a ModuleInstallClient request belongs here
        // (API names UNVERIFIED, see DESIGN.md 3.4); until then the first recognize() call triggers the download.
        languages.firstOrNull { MlKitScript.forLanguage(it)?.let { s -> s in enabledScripts } != true }
            ?.let { throw OcrException.UnsupportedLanguage(it) }
        emit(OcrProgress.Stage("ready", 1f))
    }

    override suspend fun recognize(image: OcrImage, request: OcrRequest): OcrPageResult {
        val script = scriptFor(request)
            ?: throw OcrException.UnsupportedLanguage(request.languageHints.firstOrNull() ?: OcrLanguage("und"))
        val startNanos = System.nanoTime()
        inFlight.incrementAndGet()
        try {
            val prepared = withContext(decodeDispatcher) {
                BitmapPrep.prepare(image, request.rotationDegrees, request.maxLongSidePx ?: defaultMaxLongSidePx)
            }
            // If the caller cancels while ML Kit is still reading the bitmap, we must NOT recycle it (native use-after-free);
            // the garbage collector frees it once the late task finishes.
            var cancelled = false
            try {
                coroutineContext.ensureActive()
                val text = try {
                    recognizerFor(script).process(InputImage.fromBitmap(prepared.bitmap, 0)).await()
                } catch (e: MlKitException) {
                    throw OcrException.EngineFailure("ML Kit failed (code ${e.errorCode}): ${e.message}", e)
                }
                val blocks = MlKitTextMapper.map(
                    text = text,
                    scale = prepared.scale,
                    imageWidth = prepared.uprightWidth,
                    imageHeight = prepared.uprightHeight,
                    wantWords = request.wantWords,
                    minConfidence = request.minConfidence,
                )
                return OcrPageResult(
                    blocks = blocks,
                    imageWidth = prepared.uprightWidth,
                    imageHeight = prepared.uprightHeight,
                    detectedRotationDegrees = null,
                    languages = detectedLanguages(blocks),
                    engineId = "$ENGINE_ID-${script.variant}",
                    engineVersion = libraryVersion,
                    elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000,
                    raw = null,
                )
            } catch (e: CancellationException) {
                cancelled = true
                throw e
            } finally {
                if (!cancelled) prepared.releaseIfOwned()
            }
        } finally {
            if (inFlight.decrementAndGet() == 0 && closeRequested) closeNow()
        }
    }

    /** Languages reported on lines, most characters first. Empty when ML Kit says "und" everywhere. */
    private fun detectedLanguages(blocks: List<RawBlock>): List<String> =
        blocks.flatMap { it.lines }
            .filter { it.language != null }
            .groupBy { it.language.orEmpty() }
            .entries.sortedByDescending { e -> e.value.sumOf { it.text.length } }
            .map { it.key }

    private fun recognizerFor(script: MlKitScript): TextRecognizer = synchronized(lock) {
        closeRequested = false
        recognizers.getOrPut(script) { TextRecognition.getClient(optionsFor(script)) }
    }

    private fun optionsFor(script: MlKitScript): TextRecognizerOptionsInterface = when (script) {
        MlKitScript.LATIN -> TextRecognizerOptions.Builder().apply { inferenceExecutor?.let(::setExecutor) }.build()
        MlKitScript.CHINESE -> ChineseTextRecognizerOptions.Builder().apply { inferenceExecutor?.let(::setExecutor) }.build()
        MlKitScript.DEVANAGARI -> DevanagariTextRecognizerOptions.Builder().apply { inferenceExecutor?.let(::setExecutor) }.build()
        MlKitScript.JAPANESE -> JapaneseTextRecognizerOptions.Builder().apply { inferenceExecutor?.let(::setExecutor) }.build()
        MlKitScript.KOREAN -> KoreanTextRecognizerOptions.Builder().apply { inferenceExecutor?.let(::setExecutor) }.build()
    }

    override fun close() {
        if (inFlight.get() > 0) {
            closeRequested = true // the last in-flight recognize() releases the models
            return
        }
        closeNow()
    }

    private fun closeNow() {
        val toClose = synchronized(lock) {
            val all = recognizers.values.toList()
            recognizers.clear()
            closeRequested = false
            all
        }
        toClose.forEach { it.close() }
    }

    companion object {
        const val ENGINE_ID: String = "mlkit-v2"
    }
}

/** Cancellable wait for a Play-services Task without pulling kotlinx-coroutines-play-services into the public API. */
private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { cont ->
    addOnSuccessListener { result -> cont.resume(result) }
    addOnFailureListener { error -> cont.resumeWithException(error) }
    addOnCanceledListener { cont.cancel() }
}
