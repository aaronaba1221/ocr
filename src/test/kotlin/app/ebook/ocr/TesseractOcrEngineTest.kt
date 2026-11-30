package app.ebook.ocr

import app.ebook.ocr.layout.PageAssembler
import app.ebook.ocr.tesseract.AssetOpener
import app.ebook.ocr.tesseract.BundledTessData
import app.ebook.ocr.tesseract.TessConst
import app.ebook.ocr.tesseract.TessData
import app.ebook.ocr.tesseract.TessDataInstaller
import app.ebook.ocr.tesseract.TessResultMapper
import app.ebook.ocr.tesseract.TessWord
import app.ebook.ocr.tesseract.TesseractOcrEngine
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

class TesseractOcrEngineTest {
    @TempDir lateinit var dir: File

    private val modelBytes = ByteArray(200_000) { (it * 31 % 251).toByte() }
    private val modelSha = MessageDigest.getInstance("SHA-256").digest(modelBytes).joinToString("") { "%02x".format(it) }
    private val fakeModel = BundledTessData("eng", "tessdata/eng.traineddata", modelSha, modelBytes.size.toLong())
    private var assetOpens = 0
    private val assets = AssetOpener { path ->
        assetOpens++
        if (path == fakeModel.assetPath) ByteArrayInputStream(modelBytes) else throw FileNotFoundException(path)
    }
    private val image = OcrImage.FileImage(File("page.jpg"))
    private val en = OcrRequest(languageHints = listOf(OcrLanguage("en")))

    private fun engine(
        backend: FakeTessBackend,
        maxInstances: Int = 1,
        hocr: Boolean = false,
        destroyTimeoutMs: Long = 10_000,
        pageTimeoutMs: Long? = null,
    ) = TesseractOcrEngine(
        dir, assets, backend,
        maxInstances = maxInstances,
        includeHocr = hocr,
        bundled = listOf(fakeModel),
        destroyTimeoutMs = destroyTimeoutMs,
        pageTimeoutMs = pageTimeoutMs,
    )

    @Test
    fun benchmarkSettingsPsm3Oem1EngAndRuntimeVersion() = runBlocking {
        val b = FakeTessBackend(words = TessFixtures.twoColumns())
        val r = engine(b).recognize(image, en)
        val s = b.sessions.single()
        assertEquals(TessConst.PSM_AUTO, s.psm)
        assertEquals(3, TessConst.PSM_AUTO)
        assertEquals(Triple(dir.path, "eng", 1), s.initArgs)
        assertEquals("tesseract4android", r.engineId)
        assertEquals("5.5.1-fake", r.engineVersion)
        assertEquals(listOf("en"), r.languages)
        assertNull(r.raw, "hOCR only behind the debug flag")
        assertEquals(TessConst.PSM_SINGLE_BLOCK, TesseractOcrEngine.psmFor(PageSegmentation.SINGLE_BLOCK))
        assertEquals(TessConst.PSM_AUTO, TesseractOcrEngine.psmFor(PageSegmentation.MULTI_COLUMN))
        assertEquals(TessConst.PSM_SPARSE_TEXT, TesseractOcrEngine.psmFor(PageSegmentation.SPARSE))
    }

    @Test
    fun mapsBlocksLinesWordsConfidenceAndScalesBack() = runBlocking {
        val b = FakeTessBackend(words = TessFixtures.twoColumns(n = 4, conf = 88f), scale = 0.5f, pageW = 2000, pageH = 2800)
        val r = engine(b).recognize(image, en)
        assertEquals(2, r.blocks.size)
        assertEquals(listOf(0, 1), r.blocks.map { it.readingOrderIndex })
        val first = r.blocks[0].lines[0]
        assertEquals("L0-0 L0-1 L0-2", first.text)
        assertEquals(3, first.words.size)
        assertEquals(OcrRect(200, 400, 400, 460), first.words[0].box, "prepared px / scale = caller px")
        assertEquals(OcrRect(200, 400, 880, 460), first.box)
        assertEquals(0.88f, first.confidence!!, 1e-6f)
        assertEquals(0.88f, first.words[0].confidence!!, 1e-6f)
        assertEquals(2000, r.imageWidth)
        assertEquals(0.88f, r.meanConfidence()!!, 1e-5f)
    }

    @Test
    fun negativeConfidenceIsNullAndMinConfidenceDropsWords() {
        assertNull(TessResultMapper.confidence(-1f))
        assertNull(TessResultMapper.confidence(Float.NaN))
        assertEquals(1f, TessResultMapper.confidence(100f))
        val words = TessFixtures.twoColumns(n = 3).mapIndexed { i, w -> if (i % 3 == 0) w.copy(confidence = 20f) else w }
        val blocks = TessResultMapper.map(words, 1f, 1000, 1400, wantWords = true, minConfidence = 0.5f)
        assertTrue(blocks.flatMap { it.lines }.all { it.words.size == 2 })
        val noWords = TessResultMapper.map(words, 1f, 1000, 1400, wantWords = false, minConfidence = null)
        assertTrue(noWords.flatMap { it.lines }.all { it.words.isEmpty() && it.text.split(' ').size == 3 })
        val allLow = TessResultMapper.map(words.map { it.copy(confidence = 10f) }, 1f, 1000, 1400, true, 0.5f)
        assertTrue(allLow.isEmpty(), "lines and blocks without surviving words are dropped")
    }

    @Test
    fun columnHintFeedsTheRouterAndTheAssembler() = runBlocking {
        val r = engine(FakeTessBackend(words = TessFixtures.twoColumns(n = 8))).recognize(image, en)
        assertEquals(PageColumnClass.MULTI, TessResultMapper.columnClass(r.blocks))
        assertTrue(PageAssembler().assemble(0, r).quality.columnCount >= 2)
        val single = TessFixtures.twoColumns(n = 8).filter { it.blockIndex == 0 }
        val r1 = engine(FakeTessBackend(words = single)).recognize(image, en)
        assertEquals(PageColumnClass.SINGLE, TessResultMapper.columnClass(r1.blocks))
    }

    @Test
    fun installsBundledTraineddataOnceWithChecksum() = runBlocking {
        val e = engine(FakeTessBackend(words = TessFixtures.twoColumns()))
        assertTrue(e.canServe(en), "bundled language is servable before install")
        val progress = e.prepare(listOf(OcrLanguage("en"))).toList()
        assertEquals(2, progress.size)
        val installed = File(dir, "tessdata/eng.traineddata")
        assertTrue(installed.isFile)
        assertEquals(modelBytes.size.toLong(), installed.length())
        assertFalse(File(dir, "tessdata/eng.traineddata.part").exists())
        e.recognize(image, en)
        e.prepare(listOf(OcrLanguage("en"))).toList()
        assertEquals(1, assetOpens, "second run must not re-copy")
    }

    @Test
    fun checksumMismatchLeavesNothingBehind() {
        val bad = fakeModel.copy(sha256 = "0".repeat(64))
        val inst = TessDataInstaller(dir, assets, listOf(bad))
        assertThrows(OcrException.EngineFailure::class.java) { inst.ensureInstalled("eng") }
        assertFalse(File(dir, "tessdata/eng.traineddata").exists())
        assertFalse(File(dir, "tessdata/eng.traineddata.part").exists())
        assertThrows(OcrException.ModelMissing::class.java) { inst.ensureInstalled("fra") }
        assertFalse(inst.isInstalled("eng"))
    }

    @Test
    fun shippedEnglishModelIsPinned() {
        assertEquals("7d4322bd2a7749724879683fc3912cb542f19906c83bcc1a52132556427170b2", TessData.ENG_FAST.sha256)
        assertEquals(listOf("eng"), TessData.BUNDLED.map { it.tessLang })
        // If the module's asset is reachable from the test working dir, verify the real file too.
        val asset = File("src/main/assets/tessdata/eng.traineddata")
        if (asset.isFile) {
            val sha = MessageDigest.getInstance("SHA-256").digest(asset.readBytes()).joinToString("") { "%02x".format(it) }
            assertEquals(TessData.ENG_FAST.sha256, sha)
        }
    }

    @Test
    fun unsupportedLanguageAndInitFailure() = runBlocking {
        val e = engine(FakeTessBackend())
        assertFalse(e.canServe(OcrRequest(languageHints = listOf(OcrLanguage("fr")))), "fra is not bundled in v1")
        assertFalse(e.canServe(OcrRequest(languageHints = listOf(OcrLanguage("xx")))))
        assertThrows(OcrException.UnsupportedLanguage::class.java) {
            runBlocking { e.recognize(image, OcrRequest(languageHints = listOf(OcrLanguage("xx")))) }
        }
        val failing = engine(FakeTessBackend(initOk = false))
        assertThrows(OcrException.ModelMissing::class.java) { runBlocking { failing.recognize(image, en) } }
        Unit
    }

    @Test
    fun sessionIsConfinedToOneWorkerThreadAndNeverUsedConcurrently() = runBlocking {
        val b = FakeTessBackend(words = TessFixtures.twoColumns())
        val e = engine(b, maxInstances = 1)
        (1..8).map { async(kotlinx.coroutines.Dispatchers.Default) { e.recognize(image, en) } }.awaitAll()
        val s = b.sessions.single()
        assertEquals(1, s.maxConcurrent)
        assertEquals(1, s.threads.size, "all native calls on the session's own thread: ${s.threads}")
        assertTrue(s.threads.single().startsWith("tesseract-"))
        assertEquals(1, s.calls.count { it == "init" }, "model initialised once per worker")
        assertEquals(8, s.clears, "results cleared after every page")
        assertEquals(b.pagesPrepared.get(), b.pagesReleased.get(), "every prepared page released")
    }

    @Test
    fun twoInstancesRunInParallelEachOnItsOwnThread() = runBlocking {
        val b = FakeTessBackend(words = TessFixtures.twoColumns())
        val e = engine(b, maxInstances = 2)
        (1..10).map { async(kotlinx.coroutines.Dispatchers.Default) { e.recognize(image, en) } }.awaitAll()
        assertTrue(b.sessions.size in 1..2)
        b.sessions.forEach { assertEquals(1, it.maxConcurrent); assertEquals(1, it.threads.size) }
        assertTrue(e.liveInstances <= 2)
    }

    @Test
    fun cancellationStopsNativeRunAndRecyclesTheSession() = runBlocking {
        val b = FakeTessBackend(blockUntilStopped = true)
        val e = engine(b)
        val job = launch(kotlinx.coroutines.Dispatchers.Default) { e.recognize(image, en) }
        assertTrue(b.recognizing.await(5, TimeUnit.SECONDS))
        withTimeout(2_000) { job.cancelAndJoin() }
        val s = b.sessions.single()
        assertTrue("stop" in s.calls)
        assertEquals(1, s.calls.count { it == "stop" }, "stop() is idempotent; cancel+destroy must not call native twice")
        assertTrue(s.awaitRecycled(), "cancelled session must be recycled on the worker after stop() unblocks it")
        assertTrue(s.recycleThreads.all { it.startsWith("tesseract-") }, s.recycleThreads.toString())
        assertEquals(0, e.liveInstances)
        // Next page gets a fresh native instance.
        b.blockUntilStopped = false
        b.words = TessFixtures.twoColumns()
        val r = e.recognize(image, en)
        assertEquals(2, b.sessions.size)
        assertEquals(2, r.blocks.size)
        assertEquals(b.pagesPrepared.get(), b.pagesReleased.get())
    }

    @Test
    fun failuresMapToOcrExceptionsAndDiscardTheWorker() = runBlocking {
        val b = FakeTessBackend(failWith = IllegalStateException("native boom"))
        val e = engine(b)
        val ex = assertThrows(OcrException.EngineFailure::class.java) { runBlocking { e.recognize(image, en) } }
        assertTrue(ex.message!!.contains("native boom"))
        b.failWith = OutOfMemoryError("big page")
        assertThrows(OcrException.OutOfMemory::class.java) { runBlocking { e.recognize(image, en) } }
        assertTrue(b.awaitAllRecycled(), "failed workers must be recycled before recognize() returns")
        assertEquals(0, e.liveInstances)
    }

    @Test
    fun closeReleasesNativeMemoryIsIdempotentAndEngineReinitializes() = runBlocking {
        val b = FakeTessBackend(words = TessFixtures.twoColumns())
        val e = engine(b)
        e.recognize(image, en)
        assertEquals(1, e.liveInstances)
        e.close()
        e.close()
        assertTrue(b.sessions[0].awaitRecycled(), "close() must finish recycle before returning")
        assertEquals(1, b.sessions[0].calls.count { it == "recycle" })
        assertEquals(0, e.liveInstances)
        e.recognize(image, en)
        assertEquals(2, b.sessions.size, "lazy re-init after close")
    }

    @Test
    fun timedOutDestroyDoesNotRecycleOffTheWorkerThread() = runBlocking {
        // Cancel mid-layout: the fake blocks in recognizeWords with no stop() check (real FindLines
        // has no per-word cancel). destroy() must time out without recycling off the worker.
        val b = FakeTessBackend(blockUntilStopped = true, stopUnblocksRecognize = false)
        val e = engine(b, destroyTimeoutMs = 50)
        val job = launch(kotlinx.coroutines.Dispatchers.Default) { e.recognize(image, en) }
        assertTrue(b.recognizing.await(5, TimeUnit.SECONDS))
        val t0 = System.nanoTime()
        withTimeout(2_000) { job.cancelAndJoin() }
        val waitedMs = (System.nanoTime() - t0) / 1_000_000
        assertTrue(waitedMs < 1_000, "destroy must return after its timeout, was ${waitedMs}ms")
        val s = b.sessions.single()
        assertTrue("stop" in s.calls)
        assertEquals(1, s.calls.count { it == "stop" }, "stop() is idempotent; cancel+destroy must not call native twice")
        assertFalse(s.recycled, "recycle must not run on the caller thread when destroy times out")
        assertTrue(s.recycleThreads.isEmpty(), s.recycleThreads.toString())
        // Native call finishes later: recycle must run exactly once, only on the worker thread.
        s.releaseRecognize()
        assertTrue(s.awaitRecycled(), "worker must recycle once recognize returns")
        assertEquals(1, s.calls.count { it == "recycle" })
        assertTrue(s.recycleThreads.isNotEmpty())
        assertTrue(s.recycleThreads.all { it.startsWith("tesseract-") }, s.recycleThreads.toString())
        assertEquals(0, e.liveInstances)
        // A later page gets a fresh native instance.
        b.blockUntilStopped = false
        b.words = TessFixtures.twoColumns()
        val r = e.recognize(image, en)
        assertEquals(2, b.sessions.size)
        assertEquals(2, r.blocks.size)
        assertEquals(1, b.sessions[0].calls.count { it == "recycle" })
    }

    @Test
    fun cancelReturnsWithoutWaitingForLayoutAnalysis() = runBlocking {
        // Real FindLines ignores stop(); the fake stays blocked until releaseRecognize().
        // recognize()'s finally/giveBack must not awaitTermination of that prefix.
        val b = FakeTessBackend(blockUntilStopped = true, stopUnblocksRecognize = false)
        val e = engine(b) // default destroyTimeoutMs is 10 s; joining must not approach that
        val job = launch(kotlinx.coroutines.Dispatchers.Default) { e.recognize(image, en) }
        assertTrue(b.recognizing.await(5, TimeUnit.SECONDS))
        val t0 = System.nanoTime()
        withTimeout(2_000) { job.cancelAndJoin() }
        val joinMs = (System.nanoTime() - t0) / 1_000_000
        assertTrue(joinMs < 250, "cancel must return without waiting for FindLines, was ${joinMs}ms")
        val s = b.sessions.single()
        assertTrue("stop" in s.calls)
        assertEquals(1, s.calls.count { it == "stop" }, "stop() is idempotent; cancel+destroy must not call native twice")
        assertFalse(s.recycled, "recycle stays on the worker behind the in-flight layout pass")
        // A later page can start a fresh session while the cancelled native call is still running.
        b.blockUntilStopped = false
        b.words = TessFixtures.twoColumns()
        val r = e.recognize(image, en)
        assertEquals(2, b.sessions.size)
        assertEquals(2, r.blocks.size)
        s.releaseRecognize()
        assertTrue(s.awaitRecycled(), "cancelled session must still recycle on the worker")
        assertTrue(s.recycleThreads.all { it.startsWith("tesseract-") }, s.recycleThreads.toString())
        assertEquals(b.pagesPrepared.get(), b.pagesReleased.get())
    }

    @Test
    fun aSecondStopOnTheSameSessionIsANoOp() = runBlocking {
        val b = FakeTessBackend(blockUntilStopped = true, stopUnblocksRecognize = false)
        val e = engine(b)
        val job = launch(kotlinx.coroutines.Dispatchers.Default) { e.recognize(image, en) }
        assertTrue(b.recognizing.await(5, TimeUnit.SECONDS))
        withTimeout(2_000) { job.cancelAndJoin() }
        val s = b.sessions.single()
        s.stop()
        s.stop()
        assertEquals(1, s.calls.count { it == "stop" })
        s.releaseRecognize()
        assertTrue(s.awaitRecycled())
        e.close()
        assertEquals(1, s.calls.count { it == "stop" })
    }

    @Test
    fun pageTimeoutDropsTheSessionOnTheWorkerRatherThanWaiting() = runBlocking {
        val b = FakeTessBackend(blockUntilStopped = true, stopUnblocksRecognize = false)
        val e = engine(b, destroyTimeoutMs = 50, pageTimeoutMs = 80)
        val ex = supervisorScope {
            val result = async(kotlinx.coroutines.Dispatchers.Default) { e.recognize(image, en) }
            assertTrue(b.recognizing.await(5, TimeUnit.SECONDS))
            runCatching { result.await() }.exceptionOrNull()
        }
        assertTrue(ex is OcrException.EngineFailure, "expected EngineFailure, was $ex")
        assertTrue(ex!!.message!!.contains("timed out"), ex.message)
        val s = b.sessions.single()
        assertTrue("stop" in s.calls)
        // destroy may have timed out; recycle is still the worker's job.
        assertTrue(s.recycleThreads.isEmpty() || s.recycleThreads.all { it.startsWith("tesseract-") }, s.recycleThreads.toString())
        s.releaseRecognize()
        assertTrue(s.awaitRecycled())
        assertTrue(s.recycleThreads.all { it.startsWith("tesseract-") }, s.recycleThreads.toString())
        assertEquals(0, e.liveInstances)
    }

    @Test
    fun hocrOnlyWhenDebugFlagIsSet() = runBlocking {
        val r = engine(FakeTessBackend(words = TessFixtures.twoColumns()), hocr = true).recognize(image, en)
        assertNotNull(r.raw)
        val caps = engine(FakeTessBackend()).capabilities
        assertEquals("Apache-2.0", caps.licenseSpdx)
        assertFalse(caps.needsGooglePlayServices)
        assertEquals(setOf("en"), caps.supportedLanguages)
    }
}
