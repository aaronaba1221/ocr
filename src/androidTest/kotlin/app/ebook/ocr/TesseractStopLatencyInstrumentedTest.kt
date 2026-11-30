// (a) stop() latency on a real device: recognise a dense page, call stop() at fixed offsets
// including mid-layout (as soon as recognizeWords() has entered; FindLines has no per-word
// cancel checks), and log ms from stop() until recognize returns / the native call ends.
package app.ebook.ocr

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ebook.ocr.tesseract.AssetOpener
import app.ebook.ocr.tesseract.TesseractOcrEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class TesseractStopLatencyInstrumentedTest {
    private val ctx get() = DeviceTestAssets.targetContext
    private val engines = mutableListOf<TesseractOcrEngine>()
    private var seq = 0

    @After
    fun closeAll() = engines.forEach { it.close() }

    private fun densePage(): String {
        // p06 is the dense EB1911 page; fall back to p08 which every asset set includes.
        return when {
            DeviceTestAssets.exists("bench/p06/page.jpg") -> "p06"
            else -> "p08"
        }
    }

    private fun newEngine(spy: InstrumentedTessSpy): TesseractOcrEngine {
        val dir = File(ctx.filesDir, "tess-stop-${seq++}").apply { deleteRecursively(); mkdirs() }
        return TesseractOcrEngine(dir, AssetOpener { ctx.assets.open(it) }, spy, maxInstances = 1)
            .also { engines += it }
    }

    private suspend fun ocr(e: TesseractOcrEngine, id: String): OcrPageResult =
        withTimeout(20 * 60_000L) {
            e.recognize(
                OcrImage.FileImage(DeviceTestAssets.pageFile(id)),
                OcrRequest(languageHints = listOf(OcrLanguage("en")), maxLongSidePx = 1400),
            )
        }

    private fun settle(timeoutMs: Long = 180_000, cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (cond()) return true
            Thread.sleep(20)
        }
        return cond()
    }

    @Test
    fun stopLatencyAtFixedOffsetsIncludingMidLayout() = runBlocking {
        val page = densePage()
        DeviceTestAssets.requireAsset("bench/$page/page.jpg")
        val spyWarm = InstrumentedTessSpy()
        val e = newEngine(spyWarm)
        val warm = DeviceRunReporter.withMemoryTiming { ocr(e, page) }
        DeviceRunReporter.log(
            "STOP_LATENCY_WARM",
            "page" to page,
            "engine" to "tesseract",
            *warm.pairs(),
        )
        assertTrue(warm.result.text.isNotBlank())

        // 0 ms after recognizeWords() enters is the mid-layout attempt (FindLines).
        val offsetsMs = listOf(0L, 50L, 100L, 250L, 500L, 1000L, 2000L)
        for (offset in offsetsMs) {
            val spy = InstrumentedTessSpy()
            val engine = newEngine(spy)
            // Install + a completed session so this offset does not include first-load cost.
            ocr(engine, page)
            spy.armRecognizeEntered()
            val job = launch(Dispatchers.Default) { ocr(engine, page) }
            assertTrue("offset=$offset: recognizeWords never started", spy.awaitRecognizeEntered())
            if (offset > 0L) delay(offset)
            if (job.isCompleted) {
                // Later offsets can outlive a cool-phone page (r3 p08 finished in 917 ms).
                DeviceRunReporter.log(
                    "STOP_LATENCY_SKIPPED",
                    "page" to page,
                    "engine" to "tesseract",
                    "offset_ms" to offset,
                    "reason" to "job_completed_before_cancel",
                    "mid_layout" to (offset == 0L),
                )
                engine.close()
                if (offset == 0L) {
                    assumeTrue("page finished before mid-layout cancel could land", false)
                }
                continue
            }
            val t0 = System.nanoTime()
            job.cancelAndJoin()
            val joinMs = (System.nanoTime() - t0) / 1_000_000L
            assertTrue("offset=$offset: stop() was not called", spy.stopCalls.get() >= 1)
            assertEquals("offset=$offset: stop() must be idempotent", 1, spy.stopCalls.get())
            // Join no longer waits for FindLines; lastRecognizeEndNanos is still the warm-up
            // page until the cancelled native call returns. Wait for recycle, then log drain time.
            assertTrue("offset=$offset: cancelled session not recycled", settle { spy.recycled.get() >= 1 })
            val stopNanos = spy.lastStopNanos.get()
            val nativeEnd = spy.lastRecognizeEndNanos.get()
            val stopToNativeMs = if (stopNanos > 0L && nativeEnd >= stopNanos) (nativeEnd - stopNanos) / 1_000_000L else -1L
            val offThread = spy.recycleThreads.filterNot { it.startsWith("tesseract-") }
            DeviceRunReporter.log(
                "STOP_LATENCY",
                "page" to page,
                "engine" to "tesseract",
                "offset_ms" to offset,
                "mid_layout" to (offset == 0L),
                "stop_to_join_ms" to joinMs,
                "stop_to_native_end_ms" to stopToNativeMs,
                "stop_calls" to spy.stopCalls.get(),
                "sessions_created" to spy.created.get(),
                "recycled" to spy.recycled.get(),
                "recycle_threads" to spy.recycleThreads.joinToString(","),
                "off_thread_recycle" to offThread.isNotEmpty(),
            )
            engine.close()
        }
        DeviceRunReporter.log("PROCESS_ALIVE", "after" to "STOP_LATENCY", "alive" to 1)
    }
}
