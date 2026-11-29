// :ocr/src/main/kotlin/app/ebook/ocr/tesseract/TesseractOcrEngine.kt
//
// Tesseract4Android engine (both flavors; the FULL OCR path in the `free` flavor, the default engine of record in `play`).
// Library: Tesseract4Android 4.9.0 built FROM SOURCE (vendored third_party/Tesseract4Android, module :tesseract4android; Apache-2.0; Tesseract 5.5.1 + Leptonica 1.85.0), pinned by VENDOR.txt; see
// native/tesseract4android/build.gradle.kts. Model: tessdata_fast eng (Apache-2.0), bundled as an asset and installed on first use (TessData.kt).
//
// Settings = the benchmark that chose this engine (/workspace/ocr-bench/REPORT.md): OEM 1 (LSTM only), PSM 3 (automatic
// page segmentation, no OSD), single thread, tessdata_fast. Lenient CER there: 3.3 % over 12 pages on a desktop Xeon;
// NO S22 numbers exist yet.
//
// Threading: TessBaseAPI is not thread-safe. Each native instance ("worker") lives on its OWN single-thread executor
// and serves one page at a time; up to [maxInstances] workers (default 1, the single-thread artifact; raise only after
// an S22 thermal/memory test, each instance holds its own model, roughly tens of MB, UNVERIFIED on device).
// Cancellation: the coroutine returns immediately; TessBaseAPI.stop() is called (the only TessBaseAPI method allowed
// off the worker: it only sets the JNI cancel_ocr flag). A cancelled worker is recycled on its own thread instead of
// being reused. giveBack of a cancelled (dead) worker must not awaitTermination — the in-flight native call drains
// on the worker, the result is discarded, and recycle is queued on the same thread. (S22, 2026-11-29: stop() is
// only honoured after FindLines; giveBack used to wait that prefix, ~700 ms on p06@1400px, and would have blocked
// the caller for a similar fraction of a full-size page.) destroy() from close() may wait a bounded time for idle
// workers to recycle, but if the native call has not finished it must not recycle (or shutdownNow) from the caller
// thread — leave the queued recycle for the worker. stop() is checked only per word during recog_all_words, not
// during FindLines layout analysis, so the worker's remaining native time can be the whole layout pass (S22 p06 at
// 1400 px: ~700 ms; emulator: did not abort within 12 s). Optional pageTimeoutMs drops the session the same way
// rather than waiting. A cancelled worker is marked dead under the pool lock and evicted if giveBack already parked
// it in the idle list (those two can race).
// Native memory: clear() and page.release() run on the worker thread before recognize() resumes the caller; recycle()
// only as a task queued on the worker, on close() / after cancellation / after a page timeout; bitmap copies are recycled.

package app.ebook.ocr.tesseract

import app.ebook.ocr.OcrCapabilities
import app.ebook.ocr.OcrEngine
import app.ebook.ocr.OcrException
import app.ebook.ocr.OcrImage
import app.ebook.ocr.OcrLanguage
import app.ebook.ocr.OcrPageResult
import app.ebook.ocr.OcrProgress
import app.ebook.ocr.OcrRequest
import app.ebook.ocr.PageSegmentation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** BCP-47 primary subtag -> tessdata file stem. Partial; extend as languages are enabled. */
object TessLanguageCodes {
    private val MAP = mapOf(
        "en" to "eng", "fr" to "fra", "de" to "deu", "es" to "spa", "it" to "ita", "pt" to "por", "nl" to "nld",
        "sv" to "swe", "da" to "dan", "no" to "nor", "nb" to "nor", "fi" to "fin", "pl" to "pol", "cs" to "ces",
        "ru" to "rus", "uk" to "ukr", "el" to "ell", "la" to "lat", "tr" to "tur", "hu" to "hun", "ro" to "ron",
        "hi" to "hin", "sa" to "san", "mr" to "mar", "ar" to "ara", "he" to "heb", "ja" to "jpn", "ko" to "kor",
        "zh" to "chi_sim",
    )

    fun toTessdata(language: OcrLanguage): String? {
        if (language.script.equals("Hant", ignoreCase = true)) return "chi_tra"
        return MAP[language.primary]
    }

    /** Reverse mapping for reporting (first BCP-47 subtag that maps to [tessLang]). */
    fun toBcp47(tessLang: String): String? = when (tessLang) {
        "chi_tra" -> "zh-Hant"
        else -> MAP.entries.firstOrNull { it.value == tessLang }?.key
    }
}

class TesseractOcrEngine(
    /** Directory that CONTAINS the "tessdata" folder (Tesseract4Android's dataPath argument), app-private storage. */
    private val dataPath: File,
    assets: AssetOpener,
    private val backend: TessBackend = Tess4AndroidBackend(),
    /** Native instances that may run in parallel, each on its own thread. 1 until an S22 test says otherwise. */
    private val maxInstances: Int = 1,
    /**
     * Long-side cap when the request gives none. 4300 px keeps the benchmark's largest page (2658 x 4212) at full
     * resolution; it is a memory guard, not a tuned value (UNVERIFIED on an S22).
     */
    private val defaultMaxLongSidePx: Int = 4300,
    /** Keep hOCR in OcrPageResult.raw. Debug builds only (raw engine output is not stored in release, product decision). */
    private val includeHocr: Boolean = false,
    bundled: List<BundledTessData> = TessData.BUNDLED,
    /**
     * How long [destroy] waits for the worker to finish the queued recycle. If the native call is still running,
     * destroy returns and leaves recycle queued on the worker; it never calls recycle() itself.
     */
    private val destroyTimeoutMs: Long = 10_000,
    /**
     * Optional default per-page cap; [OcrRequest.pageTimeoutMs] overrides when set. Null = no cap.
     */
    private val pageTimeoutMs: Long? = null,
) : OcrEngine {
    init {
        require(maxInstances >= 1) { "maxInstances must be >= 1" }
        require(destroyTimeoutMs >= 0) { "destroyTimeoutMs must be >= 0" }
        require(pageTimeoutMs == null || pageTimeoutMs > 0) { "pageTimeoutMs must be > 0 when set" }
    }

    private val installer = TessDataInstaller(dataPath, assets, bundled)
    private val installLock = Any()

    override val id: String = ENGINE_ID
    override val displayName: String = "Tesseract (offline)"

    override val capabilities: OcrCapabilities = OcrCapabilities(
        wordLevel = true,
        wordConfidence = true,
        lineConfidence = true,
        blockStructure = true,
        // PSM 3 block order kept column order on all three two-column benchmark pages (p04-p06); the pipeline re-checks.
        readingOrder = true,
        rotatedQuads = false,
        orientationDetection = false, // PSM 3 = no OSD; rotation comes from the scanner / EXIF via request.rotationDegrees
        fullyOffline = true,
        needsGooglePlayServices = false,
        supportedLanguages = bundled.mapNotNull { b -> TessLanguageCodes.toBcp47(b.tessLang) }.toSet(),
        licenseSpdx = "Apache-2.0",
    )

    // ---------------------------------------------------------------- worker pool (one native instance per thread)
    private class Worker(val session: TessSession, val executor: ExecutorService) {
        var initializedLang: String? = null
        @Volatile var dead = false
    }

    private val permits = Semaphore(maxInstances)
    private val poolLock = Any()
    private val idle = ArrayDeque<Worker>()
    private val busy = HashSet<Worker>()
    private var closeRequested = false
    private val threadCounter = AtomicInteger()
    @Volatile private var cachedVersion: String? = null

    /** Number of live native instances (idle + busy). For tests and diagnostics. */
    val liveInstances: Int get() = synchronized(poolLock) { idle.size + busy.size }

    private fun newWorker(): Worker = Worker(
        backend.newSession(),
        Executors.newSingleThreadExecutor { r -> Thread(r, "tesseract-${threadCounter.incrementAndGet()}").apply { isDaemon = true } },
    )

    private fun borrow(): Worker {
        val discarded = mutableListOf<Worker>()
        val w = synchronized(poolLock) {
            closeRequested = false
            var found: Worker? = null
            while (found == null) {
                val next = idle.removeFirstOrNull()
                when {
                    next == null -> found = newWorker().also { busy += it }
                    next.dead -> discarded += next
                    else -> found = next.also { busy += it }
                }
            }
            found
        }
        discarded.forEach(::destroy)
        return w
    }

    private fun giveBack(w: Worker) {
        var waitMs = 0L
        val discard = synchronized(poolLock) {
            busy -= w
            when {
                closeRequested -> {
                    // close() asked us to drain: wait up to the destroy timeout for recycle.
                    waitMs = destroyTimeoutMs
                    true
                }
                w.dead -> {
                    // Cancel or page timeout: return immediately. Recycle is queued on the worker
                    // and will run when the unschedulable FindLines / Recognize call returns.
                    waitMs = 0L
                    true
                }
                else -> {
                    idle.addLast(w)
                    false
                }
            }
        }
        if (discard) destroy(w, waitMs = waitMs)
    }

    /**
     * Marks [w] dead under [poolLock]. If cancellation or a failure races with [giveBack] and the worker
     * is already sitting in [idle], evict it and destroy it so a later [recognize] cannot reuse a stopped session.
     */
    private fun markDead(w: Worker) {
        val evicted = synchronized(poolLock) {
            w.dead = true
            idle.remove(w)
        }
        if (evicted) destroy(w)
    }

    /**
     * Signals stop() (cancel flag only) and queues recycle on the worker's executor, behind any in-flight
     * native call. May wait up to [waitMs] (default [destroyTimeoutMs]) for that work to finish. A cancelled
     * or timed-out recognize() passes waitMs = 0 so the caller is not blocked on FindLines. If the wait
     * times out or is zero, the session is left for the worker to recycle later; this method must not call
     * recycle() or shutdownNow() itself (TessBaseAPI is not safe to touch from the caller thread while
     * Recognize may still be running).
     */
    private fun destroy(w: Worker, waitMs: Long = destroyTimeoutMs) {
        w.dead = true
        // stop() is the only TessSession / TessBaseAPI call allowed off the worker: JNI nativeStop only sets
        // cancel_ocr. Idempotent if already stopped or recycled.
        runCatching { w.session.stop() }
        try {
            w.executor.execute { runCatching { w.session.recycle() } }
        } catch (_: RejectedExecutionException) {
            // Executor already shut down: a previous destroy already queued recycle (or the worker has finished).
            // Do not recycle on this thread.
        }
        w.executor.shutdown()
        if (waitMs > 0L) {
            try {
                w.executor.awaitTermination(waitMs, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        // On timeout or waitMs == 0: do not shutdownNow() and do not recycle here. The recycle task stays
        // queued behind the native call and will run when the worker returns.
    }

    // ---------------------------------------------------------------- OcrEngine
    private fun tessLangsFor(request: OcrRequest): List<String>? {
        val langs = request.languageHints.ifEmpty { listOf(OcrLanguage("en")) }
        return langs.map { TessLanguageCodes.toTessdata(it) ?: return null }.distinct()
    }

    private fun available(tessLang: String) = installer.isInstalled(tessLang) || installer.bundledFor(tessLang) != null

    override suspend fun canServe(request: OcrRequest): Boolean = tessLangsFor(request)?.all(::available) == true

    override fun prepare(languages: List<OcrLanguage>): Flow<OcrProgress> = flow {
        val tess = languages.ifEmpty { listOf(OcrLanguage("en")) }.map { l ->
            TessLanguageCodes.toTessdata(l) ?: throw OcrException.UnsupportedLanguage(l)
        }.distinct()
        for (t in tess) {
            emit(OcrProgress.Stage("install-tessdata-$t", 0f))
            synchronized(installLock) { installer.ensureInstalled(t) }
            emit(OcrProgress.Stage("install-tessdata-$t", 1f))
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun recognize(image: OcrImage, request: OcrRequest): OcrPageResult {
        val langs = tessLangsFor(request)
            ?: throw OcrException.UnsupportedLanguage(request.languageHints.first { TessLanguageCodes.toTessdata(it) == null })
        val langArg = langs.joinToString("+")
        return permits.withPermit {
            val worker = borrow()
            try {
                val timeout = request.pageTimeoutMs ?: pageTimeoutMs
                if (timeout != null && timeout > 0L) {
                    try {
                        withTimeout(timeout) { runOn(worker, image, request, langs, langArg) }
                    } catch (e: TimeoutCancellationException) {
                        // invokeOnCancellation already called stop() and markDead; giveBack will queue recycle
                        // on the worker. Do not wait for the native call (layout analysis is not cancellable).
                        throw OcrException.EngineFailure("Tesseract page timed out after $timeout ms", e)
                    }
                } else {
                    runOn(worker, image, request, langs, langArg)
                }
            } finally {
                giveBack(worker)
            }
        }
    }

    private suspend fun runOn(w: Worker, image: OcrImage, request: OcrRequest, langs: List<String>, langArg: String): OcrPageResult =
        suspendCancellableCoroutine { cont ->
            val cancelled = AtomicBoolean(false)
            val start = System.nanoTime()
            cont.invokeOnCancellation {
                cancelled.set(true)
                runCatching { w.session.stop() }
                markDead(w) // never reuse a session whose run was stopped; evict if giveBack already parked it in idle
            }
            try {
                w.executor.execute {
                    var page: TessPage? = null
                    try {
                        if (cancelled.get()) return@execute
                        ensureInitialized(w, langs, langArg)
                        if (cancelled.get()) return@execute
                        val prepared = backend.preparePage(image, request.rotationDegrees, request.maxLongSidePx ?: defaultMaxLongSidePx)
                        page = prepared
                        w.session.setPageSegMode(psmFor(request.segmentation))
                        w.session.setImage(prepared)
                        val words = w.session.recognizeWords()
                        if (cancelled.get()) return@execute
                        val blocks = TessResultMapper.map(words, prepared.scale, prepared.uprightWidth, prepared.uprightHeight, request.wantWords, request.minConfidence)
                        val version = cachedVersion ?: w.session.version().also { cachedVersion = it }
                        val result = OcrPageResult(
                            blocks = blocks,
                            imageWidth = prepared.uprightWidth,
                            imageHeight = prepared.uprightHeight,
                            detectedRotationDegrees = null,
                            languages = langs.mapNotNull(TessLanguageCodes::toBcp47),
                            engineId = ENGINE_ID,
                            engineVersion = version,
                            elapsedMillis = (System.nanoTime() - start) / 1_000_000,
                            raw = if (includeHocr) w.session.hocr() else null,
                        )
                        // Release the prepared page BEFORE resume so recognize() cannot return while native/bitmap
                        // memory is still live (and so tests are not racing the worker's finally).
                        runCatching { w.session.clear() }
                        prepared.release()
                        page = null
                        if (cancelled.get()) return@execute
                        cont.resume(result)
                    } catch (e: OutOfMemoryError) {
                        markDead(w)
                        cont.resumeIfActive { OcrException.OutOfMemory(e) }
                    } catch (e: OcrException) {
                        cont.resumeIfActive { e }
                    } catch (e: Exception) {
                        markDead(w)
                        cont.resumeIfActive { OcrException.EngineFailure("Tesseract failed: ${e.message}", e) }
                    } finally {
                        // Skipped on the success path, which already cleared and released before resume.
                        if (page != null) {
                            runCatching { w.session.clear() }
                            page.release()
                        }
                    }
                }
            } catch (e: RejectedExecutionException) {
                markDead(w)
                cont.resumeWithException(OcrException.EngineFailure("Tesseract worker is shut down", e))
            }
        }

    private inline fun kotlinx.coroutines.CancellableContinuation<OcrPageResult>.resumeIfActive(error: () -> Throwable) {
        if (isActive) resumeWithException(error())
    }

    /** Runs on the worker thread. Installs traineddata on first use and (re)initializes the native API for [langArg]. */
    private fun ensureInitialized(w: Worker, langs: List<String>, langArg: String) {
        if (w.initializedLang == langArg) return
        synchronized(installLock) { langs.forEach { installer.ensureInstalled(it) } }
        if (!w.session.init(dataPath.path, langArg, TessConst.OEM_LSTM_ONLY)) {
            markDead(w)
            throw OcrException.ModelMissing("tessdata:$langArg (TessBaseAPI.init failed)")
        }
        w.initializedLang = langArg
    }

    override fun close() {
        val toDestroy = synchronized(poolLock) {
            closeRequested = true // busy workers are destroyed when they are given back
            val all = idle.toList()
            idle.clear()
            all
        }
        toDestroy.forEach(::destroy)
    }

    companion object {
        const val ENGINE_ID: String = "tesseract4android"

        /** Benchmark setting is PSM 3 (AUTO). MULTI_COLUMN also uses AUTO: Tesseract's own layout analysis found the columns. */
        fun psmFor(s: PageSegmentation): Int = when (s) {
            PageSegmentation.AUTO, PageSegmentation.MULTI_COLUMN -> TessConst.PSM_AUTO
            PageSegmentation.SINGLE_BLOCK -> TessConst.PSM_SINGLE_BLOCK
            PageSegmentation.SPARSE -> TessConst.PSM_SPARSE_TEXT
            PageSegmentation.SINGLE_LINE -> TessConst.PSM_SINGLE_LINE
        }
    }
}
