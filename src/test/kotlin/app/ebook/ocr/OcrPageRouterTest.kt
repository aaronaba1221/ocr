package app.ebook.ocr

import app.ebook.ocr.TestPages.column
import app.ebook.ocr.layout.CropKind
import app.ebook.ocr.layout.PageAssembler
import app.ebook.ocr.layout.PageCrop
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class OcrPageRouterTest {
    private val dummyImage = OcrImage.FileImage(File("."))
    private val request = OcrRequest(languageHints = listOf(OcrLanguage("en")))
    private val singleCrops = listOf(PageCrop(CropKind.WHOLE_PAGE, OcrRect(0, 0, 1000, 1400)))
    private val multiCrops = listOf(
        PageCrop(CropKind.HEADER_BAND, OcrRect(0, 0, 1000, 80)),
        PageCrop(CropKind.LEFT_COLUMN, OcrRect(0, 80, 480, 1400)),
        PageCrop(CropKind.RIGHT_COLUMN, OcrRect(520, 80, 1000, 1400)),
    )

    private fun caps(readingOrder: Boolean = true) = OcrCapabilities(
        wordLevel = true, wordConfidence = true, lineConfidence = true, blockStructure = true,
        readingOrder = readingOrder, rotatedQuads = false, orientationDetection = false,
        fullyOffline = true, needsGooglePlayServices = false, supportedLanguages = setOf("en"),
        licenseSpdx = "Apache-2.0",
    )

    private fun engine(
        id: String,
        can: Boolean = true,
        lines: List<RawLine> = column("A", 100, 200, 8, width = 700),
        conf: Float? = 0.95f,
        fail: OcrException? = null,
        calls: MutableList<String> = mutableListOf(),
    ): OcrEngine = object : OcrEngine {
        override val id = id
        override val displayName = id
        override val capabilities = caps(readingOrder = id == "tesseract4android")
        override suspend fun canServe(request: OcrRequest) = can
        override fun prepare(languages: List<OcrLanguage>): Flow<OcrProgress> = emptyFlow()
        override suspend fun recognize(image: OcrImage, request: OcrRequest): OcrPageResult {
            calls += id
            if (fail != null) throw fail
            val adjusted = if (conf == null) lines.map { it.copy(confidence = null, words = it.words.map { w -> w.copy(confidence = null) }) }
            else lines.map { it.copy(confidence = conf, words = it.words.map { w -> w.copy(confidence = conf) }) }
            return TestPages.result(adjusted, engine = id)
        }
        override fun close() {}
    }

    private fun router(vararg engines: OcrEngine, policy: OcrEnginePolicy = OcrEnginePolicy.SHIPPED) =
        OcrPageRouter(policy.registryOf(engines.toList()), policy)

    @Test
    fun shippedPolicyIsEvidenceOrderWithFastPathEnabled() {
        val p = OcrEnginePolicy()
        assertEquals(OcrEnginePolicy.EVIDENCE_ORDER, p.order)
        assertEquals(OcrEnginePolicy.EVIDENCE_ORDER, OcrEnginePolicy.SHIPPED.order)
        assertEquals(listOf("tesseract4android", "mlkit-v2", "ppocrv5-onnx"), p.order)
        assertTrue(p.mlKitFastPathOnSingleColumn)
        assertEquals(0.80f, p.mlKitMinMeanConfidence)
        assertEquals(OcrEnginePolicy.SPEC_ORDER, OcrEnginePolicy.DEFAULT_ORDER)
        assertEquals(listOf("mlkit-v2", "tesseract4android", "ppocrv5-onnx"), OcrEnginePolicy.SPEC_ORDER)
        val installed = listOf(engine("mlkit-v2"), engine("ppocrv5-onnx"), engine("tesseract4android"))
        assertEquals(listOf("tesseract4android", "mlkit-v2", "ppocrv5-onnx"), p.registryOf(installed).engines.map { it.id })
    }

    @Test
    fun columnClassifier() {
        assertEquals(PageColumnClass.SINGLE, PageColumnClassifier.of(singleCrops))
        assertEquals(PageColumnClass.SINGLE, PageColumnClassifier.of(emptyList()))
        assertEquals(PageColumnClass.MULTI, PageColumnClassifier.of(multiCrops))
        assertEquals(
            PageColumnClass.MULTI,
            PageColumnClassifier.of(
                listOf(
                    PageCrop(CropKind.LEFT_COLUMN, OcrRect(0, 0, 400, 1000)),
                    PageCrop(CropKind.RIGHT_COLUMN, OcrRect(500, 0, 1000, 1000)),
                ),
            ),
        )
        assertEquals(PageColumnClass.MULTI, PageColumnClassifier.of(2))
        assertEquals(PageColumnClass.SINGLE, PageColumnClassifier.of(1))
    }

    @Test
    fun firstChoicePrefersMlKitOnlyOnSingleColumn() {
        val r = router(engine("mlkit-v2"), engine("tesseract4android"))
        assertEquals(
            RoutingDecision("mlkit-v2", RouteReason.SINGLE_COLUMN_MLKIT_FAST_PATH, PageColumnClass.SINGLE),
            r.firstChoice(PageColumnClass.SINGLE, mlKitCanServe = true, tesseractCanServe = true),
        )
        assertEquals(
            RoutingDecision("tesseract4android", RouteReason.MULTI_COLUMN_ALWAYS_TESSERACT, PageColumnClass.MULTI),
            r.firstChoice(PageColumnClass.MULTI, mlKitCanServe = true, tesseractCanServe = true),
        )
        assertEquals(
            RoutingDecision("tesseract4android", RouteReason.MLKIT_UNAVAILABLE, PageColumnClass.SINGLE),
            r.firstChoice(PageColumnClass.SINGLE, mlKitCanServe = false, tesseractCanServe = true),
        )
        assertEquals(
            RoutingDecision("ppocrv5-onnx", RouteReason.FALLBACK_AFTER_TESSERACT, PageColumnClass.MULTI),
            r.firstChoice(PageColumnClass.MULTI, mlKitCanServe = true, tesseractCanServe = false),
        )
    }

    @Test
    fun multiColumnAlwaysCallsTesseractAndNeverMlKit() = runBlocking {
        val calls = mutableListOf<String>()
        val ml = engine("mlkit-v2", calls = calls)
        val tess = engine("tesseract4android", calls = calls)
        val out = router(ml, tess).recognize(dummyImage, request, PageColumnClassifier.of(multiCrops))
        assertEquals(listOf("tesseract4android"), calls)
        assertEquals("tesseract4android", out.result.engineId)
        assertEquals(RouteReason.MULTI_COLUMN_ALWAYS_TESSERACT, out.decision.reason)
        assertNull(out.rejectedFastPath)
    }

    @Test
    fun singleColumnHighConfidenceStaysOnMlKit() = runBlocking {
        val calls = mutableListOf<String>()
        val out = router(engine("mlkit-v2", calls = calls, conf = 0.95f), engine("tesseract4android", calls = calls))
            .recognize(dummyImage, request, PageColumnClass.SINGLE)
        assertEquals(listOf("mlkit-v2"), calls)
        assertEquals(RouteReason.SINGLE_COLUMN_MLKIT_FAST_PATH, out.decision.reason)
        assertEquals("mlkit-v2", out.result.engineId)
    }

    @Test
    fun singleColumnLowConfidenceFallsBackToTesseract() = runBlocking {
        val calls = mutableListOf<String>()
        val out = router(engine("mlkit-v2", calls = calls, conf = 0.40f), engine("tesseract4android", calls = calls, conf = 0.92f))
            .recognize(dummyImage, request, PageColumnClass.SINGLE)
        assertEquals(listOf("mlkit-v2", "tesseract4android"), calls)
        assertEquals(RouteReason.MLKIT_LOW_CONFIDENCE, out.decision.reason)
        assertEquals("tesseract4android", out.result.engineId)
        assertEquals("mlkit-v2", out.rejectedFastPath?.engineId)
    }

    @Test
    fun nullConfidenceIsNotTreatedAsLow() = runBlocking {
        val calls = mutableListOf<String>()
        val out = router(engine("mlkit-v2", calls = calls, conf = null), engine("tesseract4android", calls = calls))
            .recognize(dummyImage, request, PageColumnClass.SINGLE)
        assertEquals(listOf("mlkit-v2"), calls)
        assertEquals(RouteReason.SINGLE_COLUMN_MLKIT_FAST_PATH, out.decision.reason)
        assertNull(out.page.quality.meanConfidence)
        assertFalse(out.page.quality.needsReview)
    }

    @Test
    fun mlKitTwoColumnLinesFallBackEvenWhenConfident() = runBlocking {
        val left = column("L", 100, 200, 12)
        val right = column("R", 560, 200, 12)
        val mixed = left.zip(right).flatMap { (a, b) -> listOf(a, b) }
        // Sanity: the assembler itself would mark this page as two-column.
        assertTrue(PageAssembler().assemble(0, TestPages.result(mixed, engine = "mlkit-v2")).quality.columnCount >= 2)
        val calls = mutableListOf<String>()
        val out = router(
            engine("mlkit-v2", calls = calls, lines = mixed, conf = 0.97f),
            engine("tesseract4android", calls = calls, lines = left + right, conf = 0.90f),
        ).recognize(dummyImage, request, PageColumnClass.SINGLE)
        assertEquals(listOf("mlkit-v2", "tesseract4android"), calls)
        assertEquals(RouteReason.MLKIT_RESOLVED_AS_MULTI_COLUMN, out.decision.reason)
        assertEquals("tesseract4android", out.result.engineId)
    }

    @Test
    fun mlKitUnavailableGoesStraightToTesseract() = runBlocking {
        val calls = mutableListOf<String>()
        val out = router(engine("mlkit-v2", can = false, calls = calls), engine("tesseract4android", calls = calls))
            .recognize(dummyImage, request, PageColumnClass.SINGLE)
        assertEquals(listOf("tesseract4android"), calls)
        assertEquals(RouteReason.MLKIT_UNAVAILABLE, out.decision.reason)
    }

    @Test
    fun mlKitEngineFailureFallsBackToTesseract() = runBlocking {
        val calls = mutableListOf<String>()
        val out = router(
            engine("mlkit-v2", calls = calls, fail = OcrException.EngineFailure("boom")),
            engine("tesseract4android", calls = calls),
        ).recognize(dummyImage, request, PageColumnClass.SINGLE)
        assertEquals(listOf("mlkit-v2", "tesseract4android"), calls)
        assertEquals(RouteReason.MLKIT_FAILED, out.decision.reason)
        assertEquals("tesseract4android", out.result.engineId)
    }

    @Test
    fun outOfMemoryAndMissingEngines() = runBlocking {
        assertThrows(OcrException.OutOfMemory::class.java) {
            runBlocking {
                router(engine("mlkit-v2", fail = OcrException.OutOfMemory(RuntimeException("oom"))))
                    .recognize(dummyImage, request, PageColumnClass.SINGLE)
            }
        }
        val missing = assertThrows(OcrException.ModelMissing::class.java) {
            runBlocking {
                router(engine("mlkit-v2", can = false), engine("tesseract4android", can = false))
                    .recognize(dummyImage, request, PageColumnClass.SINGLE)
            }
        }
        assertTrue(missing.message!!.contains("no engine"))
    }

    @Test
    fun shouldFallbackRespectsColumnCountAndReviewGate() {
        val r = router(engine("mlkit-v2"), engine("tesseract4android"))
        val good = PageAssembler().assemble(0, TestPages.result(column("A", 100, 200, 8, width = 700)))
        assertFalse(r.shouldFallbackFromMlKit(good))
        val bad = PageAssembler().assemble(
            0,
            TestPages.result(column("A", 100, 200, 8, width = 700).map { it.copy(confidence = 0.3f, words = it.words.map { w -> w.copy(confidence = 0.3f) }) }),
        )
        assertTrue(r.shouldFallbackFromMlKit(bad))
    }

    @Test
    fun fastPathCanBeDisabled() = runBlocking {
        val calls = mutableListOf<String>()
        val policy = OcrEnginePolicy(mlKitFastPathOnSingleColumn = false)
        val out = router(engine("mlkit-v2", calls = calls), engine("tesseract4android", calls = calls), policy = policy)
            .recognize(dummyImage, request, PageColumnClass.SINGLE)
        assertEquals(listOf("tesseract4android"), calls)
        assertEquals(RouteReason.MLKIT_UNAVAILABLE, out.decision.reason)
    }

    @Test
    fun referenceDeviceIsTheS22AndDoesNotInventTimings() {
        assertEquals("Samsung Galaxy S22", ReferenceDevice.NAME)
        assertEquals(8, ReferenceDevice.RAM_GB)
        val req = ReferenceDevice.defaultRequest()
        assertNull(req.maxThreads)
        assertNull(req.maxLongSidePx)
        assertSame(OcrEnginePolicy.SHIPPED.order, OcrEnginePolicy().order)
    }

    @Test
    fun englishOnlyCoercesHintsBeforeEngineCall() = runBlocking {
        val seen = mutableListOf<List<String>>()
        val calls = mutableListOf<String>()
        val inner = engine("tesseract4android", calls = calls)
        val wrapped = object : OcrEngine {
            override val id = inner.id
            override val displayName = inner.displayName
            override val capabilities = inner.capabilities
            override suspend fun canServe(request: OcrRequest) = inner.canServe(request)
            override fun prepare(languages: List<OcrLanguage>) = inner.prepare(languages)
            override suspend fun recognize(image: OcrImage, request: OcrRequest): OcrPageResult {
                seen += request.languageHints.map { it.primary }
                return inner.recognize(image, request)
            }
            override fun close() = inner.close()
        }
        router(engine("mlkit-v2", can = false), wrapped)
            .recognize(dummyImage, OcrRequest(languageHints = listOf(OcrLanguage("fr"), OcrLanguage("de"))), PageColumnClass.SINGLE)
        assertEquals(listOf(listOf("en")), seen)
        assertEquals(listOf("tesseract4android"), calls)
    }
}
