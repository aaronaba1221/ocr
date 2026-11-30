// TesseractOcrEngine on a real Android runtime (native Tesseract4Android built from source). Both flavors.
// FUNCTIONAL evidence only when run on an emulator: no timing claims, no Samsung Galaxy S22 claims.
package app.ebook.ocr

import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ebook.ocr.DeviceTestAssets.DESKTOP_TESS_FAST_CER_LEN
import app.ebook.ocr.DeviceTestAssets.SINGLE_COLUMN_PAGES
import app.ebook.ocr.DeviceTestAssets.lenientCer
import app.ebook.ocr.tesseract.AssetOpener
import app.ebook.ocr.tesseract.Tess4AndroidBackend
import app.ebook.ocr.tesseract.TessBackend
import app.ebook.ocr.tesseract.TessData
import app.ebook.ocr.tesseract.TessSession
import app.ebook.ocr.tesseract.TessWord
import app.ebook.ocr.tesseract.TesseractOcrEngine
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** Wraps the real backend and counts native session lifecycle + concurrent recognitions. */
private class SpyBackend(private val real: TessBackend = Tess4AndroidBackend()) : TessBackend {
    val created = AtomicInteger()
    val recycled = AtomicInteger()
    val activeRecognitions = AtomicInteger()
    val peakRecognitions = AtomicInteger()
    val stopCalls = AtomicInteger()
    @Volatile var firstRecognitionStartNanos = 0L
    val lastStopNanos = AtomicLong()
    val lastRecycleNanos = AtomicLong()
    val lastRecognizeEndNanos = AtomicLong()
    val recycleThreads = CopyOnWriteArrayList<String>()
    private val recognizeEntered = AtomicReference(CountDownLatch(1))

    /** See [InstrumentedTessSpy.armRecognizeEntered]: fires at recognizeWords() entry (mid-layout). */
    fun armRecognizeEntered(): CountDownLatch {
        val latch = CountDownLatch(1)
        recognizeEntered.set(latch)
        return latch
    }

    fun awaitRecognizeEntered(timeoutMs: Long = 300_000L): Boolean =
        recognizeEntered.get().await(timeoutMs, TimeUnit.MILLISECONDS)

    override fun newSession(): TessSession {
        created.incrementAndGet()
        return Spy(real.newSession())
    }

    override fun preparePage(image: OcrImage, rotationDegrees: Int, maxLongSidePx: Int) = real.preparePage(image, rotationDegrees, maxLongSidePx)

    private inner class Spy(private val d: TessSession) : TessSession by d {
        private val stopRequested = AtomicBoolean(false)

        override fun recognizeWords(): List<TessWord> {
            recognizeEntered.get().countDown()
            val now = activeRecognitions.incrementAndGet()
            peakRecognitions.accumulateAndGet(now) { a, b -> maxOf(a, b) }
            if (firstRecognitionStartNanos == 0L) firstRecognitionStartNanos = System.nanoTime()
            try {
                return d.recognizeWords()
            } finally {
                lastRecognizeEndNanos.set(System.nanoTime())
                activeRecognitions.decrementAndGet()
            }
        }

        override fun stop() {
            if (!stopRequested.compareAndSet(false, true)) return
            stopCalls.incrementAndGet()
            lastStopNanos.set(System.nanoTime())
            d.stop()
        }

        override fun recycle() {
            recycleThreads.add(Thread.currentThread().name)
            d.recycle()
            lastRecycleNanos.set(System.nanoTime())
            recycled.incrementAndGet()
        }
    }
}

@RunWith(AndroidJUnit4::class)
class TesseractEngineInstrumentedTest {
    private val ctx get() = DeviceTestAssets.targetContext
    private val args get() = androidx.test.platform.app.InstrumentationRegistry.getArguments()

    /** Instrumentation arg ocr.pages=p07,p08 limits the CER pages (a no-KVM emulator needs minutes per page). Default: all nine. */
    private val cerPages get() = args.getString("ocr.pages")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: SINGLE_COLUMN_PAGES
    private val extraPages get() = args.getString("ocr.extra") != "false"
    private val engines = mutableListOf<TesseractOcrEngine>()
    private var seq = 0

    @Before
    fun cleanDirs() {
        ctx.filesDir.listFiles { f -> f.name.startsWith("tess-test-") }?.forEach { it.deleteRecursively() }
    }

    @After
    fun closeAll() = engines.forEach { it.close() }

    private fun newEngine(
        backend: TessBackend = Tess4AndroidBackend(),
        maxInstances: Int = 1,
        extraLangs: List<String> = emptyList(),
        includeHocr: Boolean = false,
    ): TesseractOcrEngine {
        val dir = File(ctx.filesDir, "tess-test-${seq++}").apply { deleteRecursively(); mkdirs() }
        // Languages that are not bundled are side-loaded by presence (TessDataInstaller.isInstalled), like a user-downloaded model.
        for (l in extraLangs) {
            val dst = File(dir, "tessdata/$l.traineddata").apply { parentFile!!.mkdirs() }
            DeviceTestAssets.assetContext.assets.open("tessdata-extra/$l.traineddata").use { i -> dst.outputStream().use { o -> i.copyTo(o) } }
        }
        return TesseractOcrEngine(dir, AssetOpener { ctx.assets.open(it) }, backend, maxInstances, includeHocr = includeHocr)
            .also { engines += it }
    }

    private fun requestFor(tessLang: String) =
        OcrRequest(languageHints = listOf(OcrLanguage(DeviceTestAssets.BCP47_FOR_TESS.getValue(tessLang))))

    /**
     * [maxLong]: long-side cap in px. Functional tests (stop, concurrency, close) use 1400 px: a no-KVM emulator needs ~4 min for a
     * full-size page, and these tests do not measure accuracy. Accuracy tests pass null = engine default (full size).
     */
    private suspend fun ocr(e: TesseractOcrEngine, id: String, tessLang: String = "eng", maxLong: Int? = 1400): OcrPageResult =
        withTimeout(20 * 60_000L) { e.recognize(OcrImage.FileImage(DeviceTestAssets.pageFile(id)), requestFor(tessLang).copy(maxLongSidePx = maxLong)) }

    private fun settle(timeoutMs: Long = 180_000, cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) { if (cond()) return true; Thread.sleep(100) }
        return cond()
    }

    private fun tesseractThreads() = Thread.getAllStackTraces().keys.count { it.name.startsWith("tesseract-") && it.isAlive }

    /** p06 is the dense EB1911 page (slowest layout in the packed set); p08 is in every asset set. */
    private fun densePage(): String =
        if (DeviceTestAssets.exists("bench/p06/page.jpg")) "p06" else "p08"

    // ------------------------------------------------------------------------------------------------ basic / native load

    @Test
    fun nativeLibraryLoadsAndVersionIsReported() = runBlocking {
        DeviceTestAssets.requireAsset("bench/p08/page.jpg")
        val e = newEngine()
        val r = ocr(e, "p08")
        DeviceTestAssets.log("TESS_VERSION engineVersion=${r.engineVersion} abi=${android.os.Build.SUPPORTED_ABIS.joinToString()} sdk=${android.os.Build.VERSION.SDK_INT}")
        assertTrue("version: ${r.engineVersion}", r.engineVersion?.startsWith("5.") == true)
        assertEquals(TesseractOcrEngine.ENGINE_ID, r.engineId)
        assertTrue(r.blocks.isNotEmpty())
        assertTrue(e.canServe(OcrRequest()))
    }

    @Test
    fun hocrIsOnlyReturnedWhenDebugFlagIsSet() = runBlocking {
        DeviceTestAssets.requireAsset("bench/p08/page.jpg")
        val off = newEngine()
        assertEquals(null, ocr(off, "p08").raw)
        val on = newEngine(includeHocr = true)
        val raw = ocr(on, "p08").raw
        assertTrue(raw != null && raw.contains("ocr_page"))
    }

    // ------------------------------------------------------------------------------------------------ CER vs desktop

    /** Desktop language per page (fra/lat/ita for p09-p11), like the benchmark. Tolerance: desktop CER + 1.0 point absolute per page. */
    @Test
    fun singleColumnBenchPagesMatchDesktopCerInBenchLanguages() = runBlocking {
        DeviceTestAssets.requireAsset("bench/p01/page.jpg")
        val e = newEngine(extraLangs = listOf("fra", "lat", "ita"))
        val cers = mutableListOf<Double>()
        val failures = mutableListOf<String>()
        for (id in cerPages) {
            val lang = DeviceTestAssets.DESKTOP_TESS_LANG[id] ?: "eng"
            val timed = DeviceRunReporter.withMemoryTiming { ocr(e, id, lang, null) }
            val r = timed.result
            val cer = lenientCer(DeviceTestAssets.gt(id), r.text)
            cers += cer
            val desk = DESKTOP_TESS_FAST_CER_LEN.getValue(id)
            DeviceRunReporter.log(
                "CER",
                "engine" to "tesseract",
                "flavor" to BuildConfig.DISTRIBUTION,
                "lang" to lang,
                "page" to id,
                "cer_len" to "%.4f".format(cer),
                "desktop" to "%.4f".format(desk),
                "blocks" to r.blocks.size,
                "img" to "${r.imageWidth}x${r.imageHeight}",
                "v" to r.engineVersion,
                *timed.pairs(),
            )
            if (cer > desk + 0.01) failures += "$id cer=$cer desktop=$desk"
            assertTrue("$id: no text", r.text.isNotBlank())
        }
        val mean = cers.average()
        DeviceRunReporter.log(
            "CER_MEAN",
            "engine" to "tesseract",
            "flavor" to BuildConfig.DISTRIBUTION,
            "n" to cers.size,
            "mean_cer_len" to "%.4f".format(mean),
            "desktop_mean" to "%.4f".format(cerPages.map { DESKTOP_TESS_FAST_CER_LEN.getValue(it) }.average()),
        )
        assertTrue("pages above desktop+1pt: $failures", failures.isEmpty())
    }

    /** The shipped v1 policy is English only: p09-p11 (French/Latin/Italian) read with eng. Logged, not compared to desktop. */
    @Test
    fun foreignBenchPagesWithEnglishModelOnlyArePolicyBaseline() = runBlocking {
        assumeTrue("ocr.extra=false", extraPages)
        DeviceTestAssets.requireAsset("bench/p09/page.jpg")
        val e = newEngine()
        for (id in listOf("p09", "p10", "p11")) {
            val r = ocr(e, id, "eng", null)
            val cer = lenientCer(DeviceTestAssets.gt(id), r.text)
            DeviceTestAssets.log("CER tesseract4android-device lang=eng(v1 policy) page=$id cer_len=${"%.4f".format(cer)}")
            assertTrue(cer < 0.5)
        }
    }

    /** Two-column pages go to Tesseract in the router (ML Kit never sees them). p06 (dense EB1911) is skipped on purpose. */
    @Test
    fun twoColumnBenchPagesKeepColumnOrder() = runBlocking {
        assumeTrue("ocr.extra=false", extraPages)
        DeviceTestAssets.requireAsset("bench/p04/page.jpg")
        val e = newEngine()
        for (id in listOf("p04", "p05")) {
            val r = ocr(e, id, "eng", null)
            val cer = lenientCer(DeviceTestAssets.gt(id), r.text)
            val desk = DESKTOP_TESS_FAST_CER_LEN.getValue(id)
            DeviceTestAssets.log("CER tesseract4android-device two-column page=$id cer_len=${"%.4f".format(cer)} desktop=${"%.4f".format(desk)}")
            assertTrue("$id cer=$cer desktop=$desk", cer <= desk + 0.01)
        }
    }

    // ------------------------------------------------------------------------------------------------ stop() / cancellation

    @Test
    fun cancelMidRecognitionReturnsPromptlyAbortsNativeWorkAndEngineStaysUsable() = runBlocking {
        val page = densePage()
        DeviceTestAssets.requireAsset("bench/$page/page.jpg")
        val spy = InstrumentedTessSpy()
        val e = newEngine(spy)

        // reference duration of a complete recognition of the same page on THIS device (relative scale only)
        val fullStart = System.nanoTime()
        val full = ocr(e, page)
        val fullNanos = System.nanoTime() - fullStart
        assertTrue(full.text.isNotBlank())
        assertEquals("a completed run keeps its session for reuse", 1, e.liveInstances)
        assertEquals(1, spy.created.get())

        // Cancel on the first honest in-progress signal: recognizeWords() has entered, i.e. mid-layout
        // (FindLines). The Tesseract 4.9.0 ETEXT_DESC monitor fires only per word after layout, so a
        // first-progress latch would be later than this and would miss the unschedulable prefix.
        spy.armRecognizeEntered()
        val job = launch(Dispatchers.Default) { ocr(e, page) }
        assertTrue("native recognition never started", spy.awaitRecognizeEntered())
        if (job.isCompleted) {
            DeviceRunReporter.log(
                "CANCEL_PROMPTLY_SKIPPED",
                "page" to page,
                "reason" to "job_completed_before_cancel",
                "cancel_phase" to "recognizeWords_entered_mid_layout",
                "full_run_ms_same_device" to fullNanos / 1_000_000L,
            )
            assumeTrue("page finished before cancel could land (too fast for a mid-recognition cancel)", false)
        }
        val t0 = System.nanoTime()
        job.cancelAndJoin()
        val joinMs = (System.nanoTime() - t0) / 1_000_000L
        assertTrue(job.isCancelled)
        assertTrue("cancelAndJoin must return immediately (joined in ${joinMs} ms)", joinMs < 250)
        assertEquals("stop() must have been requested", 1, spy.stopCalls.get())

        // the interrupted native instance is recycled (never reused) once its thread is out of Tesseract
        // the idle session from the full run was REUSED for the cancelled run, so it is the one that gets recycled
        assertTrue("cancelled session was never recycled", settle { spy.recycled.get() == 1 })
        assertTrue(
            "recycle must run on the worker: ${spy.recycleThreads}",
            spy.recycleThreads.isNotEmpty() && spy.recycleThreads.all { it.startsWith("tesseract-") },
        )
        val stopToEndNanos = spy.lastRecognizeEndNanos.get() - spy.lastStopNanos.get()
        DeviceRunReporter.log(
            "CANCEL_PROMPTLY",
            "page" to page,
            "engine" to "tesseract",
            "cancel_phase" to "recognizeWords_entered_mid_layout",
            "cancel_join_ms" to joinMs,
            "native_recognize_ended_after_stop_ms" to stopToEndNanos / 1_000_000L,
            "full_run_ms_same_device" to fullNanos / 1_000_000L,
            "stop_calls" to spy.stopCalls.get(),
            "sessions_created" to spy.created.get(),
            "recycled" to spy.recycled.get(),
            "recycle_threads" to spy.recycleThreads.joinToString(","),
            "off_thread_recycle" to spy.recycleThreads.any { !it.startsWith("tesseract-") },
        )
        DeviceTestAssets.log(
            "STOP cancel_join_ms=$joinMs native_recognize_ended_after_stop_ms=${stopToEndNanos / 1_000_000} " +
                "full_run_ms_same_device=${fullNanos / 1_000_000} sessions_created=${spy.created.get()} recycled=${spy.recycled.get()}",
        )
        assertTrue("native recognition kept running after stop() for as long as a full run", stopToEndNanos < fullNanos / 2)
        assertEquals(0, e.liveInstances)
        assertEquals("the cancelled session must not be reused", 1, spy.created.get())

        // engine is usable again (fresh native session) and gives the same quality as before
        val again = ocr(e, page)
        assertEquals(2, spy.created.get())
        assertTrue(lenientCer(DeviceTestAssets.gt(page), again.text) < 0.10)
    }

    @Test
    fun repeatedCancelsDoNotLeakNativeMemoryOrThreads() = runBlocking {
        DeviceTestAssets.requireAsset("bench/p08/page.jpg")
        val spy = SpyBackend()
        val e = newEngine(spy)
        ocr(e, "p08") // warm: install tessdata, load native libs, touch allocators
        e.close()
        assertTrue(settle { spy.recycled.get() == spy.created.get() })
        System.gc(); Thread.sleep(500)
        val baseline = Debug.getNativeHeapAllocatedSize()

        val cycles = 3
        repeat(cycles) { i ->
            spy.armRecognizeEntered()
            val job = launch(Dispatchers.Default) { ocr(e, "p08") }
            assertTrue("cycle $i: recognition never started", spy.awaitRecognizeEntered())
            if (job.isCompleted) {
                DeviceRunReporter.log(
                    "CANCEL_LEAK_CYCLE_SKIPPED",
                    "cycle" to i,
                    "reason" to "job_completed_before_cancel",
                )
                assumeTrue("cycle $i: page finished before cancel could land", false)
            }
            job.cancelAndJoin()
            assertTrue("cycle $i: not recycled", settle { spy.recycled.get() == spy.created.get() })
        }
        e.close()
        assertTrue(settle { spy.recycled.get() == spy.created.get() })
        assertTrue("tesseract threads still alive: ${tesseractThreads()}", settle(30_000) { tesseractThreads() == 0 })
        System.gc(); Thread.sleep(500)
        val after = Debug.getNativeHeapAllocatedSize()
        val deltaKb = (after - baseline) / 1024
        DeviceTestAssets.log("LEAK_CHECK cancel_cycles=$cycles native_heap_baseline_kb=${baseline / 1024} after_kb=${after / 1024} delta_kb=$deltaKb sessions=${spy.created.get()} recycled=${spy.recycled.get()}")
        assertEquals("every created native session must be recycled", spy.created.get(), spy.recycled.get())
        assertTrue("native heap grew by $deltaKb KB over $cycles cancelled runs", deltaKb < 16 * 1024)
    }

    @Test
    fun cancelBeforeNativeStartAndWhileQueuedBehindOtherRun() = runBlocking {
        DeviceTestAssets.requireAsset("bench/p08/page.jpg")
        val spy = SpyBackend()
        val e = newEngine(spy, maxInstances = 1)
        // cancelled before it ever got a worker: must not crash or leave a session behind
        val early = launch(start = CoroutineStart.UNDISPATCHED) { ocr(e, "p08") }
        early.cancelAndJoin()
        assertTrue(settle { spy.recycled.get() == spy.created.get() })
        val stopsAfterEarly = spy.stopCalls.get()
        // B waits on the single permit behind A; cancelling B must not disturb A
        val a = async(Dispatchers.Default) { ocr(e, "p08") }
        assertTrue(settle(300_000) { spy.activeRecognitions.get() > 0 })
        val b = launch(Dispatchers.Default) { ocr(e, "p08") }
        delay(300)
        b.cancelAndJoin()
        val ra = a.await()
        assertTrue(lenientCer(DeviceTestAssets.gt("p08"), ra.text) < 0.10)
        assertEquals("only A's session may be alive", 1, e.liveInstances)
        assertEquals("neither A nor the queued B (never started) may trigger stop()", stopsAfterEarly, spy.stopCalls.get())
    }

    // ------------------------------------------------------------------------------------------------ maxInstances / concurrency

    @Test
    fun maxInstancesOneSerializesConcurrentCalls() = runBlocking {
        DeviceTestAssets.requireAsset("bench/p08/page.jpg")
        val spy = SpyBackend()
        val e = newEngine(spy, maxInstances = 1)
        val results = (1..2).map { async(Dispatchers.Default) { ocr(e, "p08") } }.awaitAll()
        DeviceRunReporter.log(
            "MAX_INSTANCES",
            "maxInstances" to 1,
            "callers" to 2,
            "peak_parallel_native" to spy.peakRecognitions.get(),
            "sessions" to spy.created.get(),
            "flavor" to BuildConfig.DISTRIBUTION,
        )
        assertEquals(1, spy.peakRecognitions.get())
        assertEquals(1, spy.created.get())
        assertEquals(1, e.liveInstances)
        assertEquals(1, results.map { it.text }.distinct().size)
    }

    @Test
    fun maxInstancesTwoRunsTwoInParallelAndReusesWorkers() = runBlocking {
        DeviceTestAssets.requireAsset("bench/p08/page.jpg")
        val spy = SpyBackend()
        val e = newEngine(spy, maxInstances = 2)
        var maxLive = 0
        val sampler = Thread { try { while (true) { maxLive = maxOf(maxLive, e.liveInstances); Thread.sleep(20) } } catch (_: InterruptedException) {} }.apply { isDaemon = true; start() }
        val results = (1..2).map { async(Dispatchers.Default) { ocr(e, "p08") } }.awaitAll()
        sampler.interrupt()
        DeviceRunReporter.log(
            "MAX_INSTANCES",
            "maxInstances" to 2,
            "callers" to 2,
            "peak_parallel_native" to spy.peakRecognitions.get(),
            "max_live_instances" to maxLive,
            "sessions" to spy.created.get(),
            "flavor" to BuildConfig.DISTRIBUTION,
        )
        assertTrue("peak ${spy.peakRecognitions.get()} > 2", spy.peakRecognitions.get() <= 2)
        assertEquals("two native recognitions should overlap on a multi-core device", 2, spy.peakRecognitions.get())
        assertTrue(maxLive <= 2)
        assertEquals(2, spy.created.get())
        assertEquals("same page, same model: all workers agree", 1, results.map { it.text }.distinct().size)
        assertTrue(lenientCer(DeviceTestAssets.gt("p08"), results[0].text) < 0.10)

        // close() frees everything; the engine re-initializes lazily
        e.close()
        e.close() // idempotent
        assertTrue(settle { spy.recycled.get() == spy.created.get() })
        assertEquals(0, e.liveInstances)
        assertTrue(settle(30_000) { tesseractThreads() == 0 })
        val again = ocr(e, "p08")
        assertTrue(again.text.isNotBlank())
        assertEquals(3, spy.created.get())
    }

    @Test
    fun closeWhileRecognizingDestroysTheBusyWorkerWhenItIsGivenBack() = runBlocking {
        DeviceTestAssets.requireAsset("bench/p08/page.jpg")
        val spy = SpyBackend()
        val e = newEngine(spy)
        val run = async(Dispatchers.Default) { ocr(e, "p08") }
        assertTrue(settle(300_000) { spy.activeRecognitions.get() > 0 })
        e.close() // busy worker: destroyed on give-back, current page still completes
        val r = run.await()
        assertTrue(r.text.isNotBlank())
        assertTrue("busy worker not destroyed after close", settle { spy.recycled.get() == spy.created.get() })
        assertEquals(0, e.liveInstances)
        assertFalse(r.blocks.isEmpty())
    }

    @Test
    fun bundledEnglishModelChecksumMatchesInstalledFile() {
        val e = newEngine()
        runBlocking { e.prepare(listOf(OcrLanguage("en"))).collect { } }
        val f = File(ctx.filesDir, "tess-test-${seq - 1}/tessdata/eng.traineddata")
        assertTrue(f.isFile)
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
        assertEquals(TessData.ENG_FAST.sha256, sha)
        assertEquals(TessData.ENG_FAST.sizeBytes, f.length())
    }
}
