// (b) destroy() after a mid-layout cancel: close() must return within its timeout, recycle
// only on the worker thread, the process must survive, and a later recognize() must work.
package app.ebook.ocr

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ebook.ocr.tesseract.AssetOpener
import app.ebook.ocr.tesseract.TesseractOcrEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class TesseractDestroyInstrumentedTest {
    private val ctx get() = DeviceTestAssets.targetContext

    private fun densePage(): String =
        if (DeviceTestAssets.exists("bench/p06/page.jpg")) "p06" else "p08"

    private fun engine(spy: InstrumentedTessSpy, dirName: String, destroyTimeoutMs: Long): TesseractOcrEngine {
        val dir = File(ctx.filesDir, dirName).apply { deleteRecursively(); mkdirs() }
        return TesseractOcrEngine(
            dir,
            AssetOpener { ctx.assets.open(it) },
            spy,
            maxInstances = 1,
            destroyTimeoutMs = destroyTimeoutMs,
        )
    }

    private suspend fun ocr(e: TesseractOcrEngine, id: String, maxLong: Int? = 1400): OcrPageResult =
        withTimeout(20 * 60_000L) {
            e.recognize(
                OcrImage.FileImage(DeviceTestAssets.pageFile(id)),
                OcrRequest(languageHints = listOf(OcrLanguage("en")), maxLongSidePx = maxLong),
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
    fun cancelMidLayoutThenDestroyDoesNotCrashAndLaterRecognizeWorks() = runBlocking {
        val page = densePage()
        DeviceTestAssets.requireAsset("bench/$page/page.jpg")
        val destroyTimeoutMs = 2_000L
        val spy = InstrumentedTessSpy()
        val e = engine(spy, "tess-destroy-1", destroyTimeoutMs)
        ocr(e, page) // warm: install model, load .so

        spy.armRecognizeEntered()
        val job = launch(Dispatchers.Default) { ocr(e, page) }
        assertTrue("recognizeWords never started", spy.awaitRecognizeEntered())
        // Mid-layout: cancel as soon as recognizeWords() has entered, then destroy() without
        // waiting for native return. (If the page already finished, skip rather than fail.)
        if (job.isCompleted) {
            DeviceRunReporter.log(
                "DESTROY_SKIPPED",
                "page" to page,
                "reason" to "job_completed_before_cancel",
            )
            assumeTrue("page finished before mid-layout cancel could land", false)
        }
        job.cancel()
        val t0 = System.nanoTime()
        e.close()
        val closeMs = (System.nanoTime() - t0) / 1_000_000L
        runCatching { job.join() }
        DeviceRunReporter.log(
            "DESTROY",
            "page" to page,
            "engine" to "tesseract",
            "mid_layout" to true,
            "destroy_timeout_ms" to destroyTimeoutMs,
            "close_ms" to closeMs,
            "close_within_timeout" to (closeMs <= destroyTimeoutMs + 1_000L),
            "stop_calls" to spy.stopCalls.get(),
            "recycled_at_close" to spy.recycled.get(),
            "recycle_threads" to spy.recycleThreads.joinToString(","),
            "off_thread_recycle" to spy.recycleThreads.any { !it.startsWith("tesseract-") },
        )
        assertTrue(
            "close()/destroy() must return within destroyTimeoutMs plus 1s slack (took ${closeMs}ms, timeout=${destroyTimeoutMs}ms)",
            closeMs <= destroyTimeoutMs + 1_000L,
        )
        assertFalse(
            "recycle() ran off the worker thread: ${spy.recycleThreads}",
            spy.recycleThreads.any { !it.startsWith("tesseract-") },
        )

        // Recycle may still be queued on the worker if close() timed out; wait for it, still on tesseract-*.
        settle(120_000) { spy.recycled.get() >= spy.created.get() || spy.recycled.get() >= 1 }
        DeviceRunReporter.log(
            "DESTROY_RECYCLE",
            "recycled" to spy.recycled.get(),
            "created" to spy.created.get(),
            "recycle_threads" to spy.recycleThreads.joinToString(","),
            "off_thread_recycle" to spy.recycleThreads.any { !it.startsWith("tesseract-") },
        )
        assertFalse(
            "recycle() ran off the worker thread after waiting: ${spy.recycleThreads}",
            spy.recycleThreads.any { !it.startsWith("tesseract-") },
        )

        // A later recognize() uses a fresh engine / session.
        val spy2 = InstrumentedTessSpy()
        val e2 = engine(spy2, "tess-destroy-2", destroyTimeoutMs)
        val again = DeviceRunReporter.withMemoryTiming { ocr(e2, page) }
        DeviceRunReporter.log(
            "DESTROY_LATER_RECOGNIZE",
            "page" to page,
            "engine" to "tesseract",
            "text_blank" to again.result.text.isBlank(),
            "sessions_created" to spy2.created.get(),
            "process_alive" to 1,
            *again.pairs(),
        )
        assertTrue("later recognize() produced no text", again.result.text.isNotBlank())
        assertTrue("later recognize() used a fresh session", spy2.created.get() >= 1)
        e2.close()
        DeviceRunReporter.log("PROCESS_ALIVE", "after" to "DESTROY", "alive" to 1)
    }
}
