package app.ebook.ocr

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** Flavor policies are plain data in src/main, so both are testable in every variant. */
class OcrFlavorPolicyTest {
    private val img = OcrImage.FileImage(File("."))
    private val req = OcrRequest(languageHints = listOf(OcrLanguage("en")))

    internal fun fake(id: String, calls: MutableList<String>, needsGms: Boolean = false, spdx: String = "Apache-2.0", can: Boolean = true) = object : OcrEngine {
        override val id = id
        override val displayName = id
        override val capabilities = OcrCapabilities(true, true, true, true, id == "tesseract4android", false, false, true, needsGms, setOf("en"), spdx)
        override suspend fun canServe(request: OcrRequest) = can
        override fun prepare(languages: List<OcrLanguage>): Flow<OcrProgress> = emptyFlow()
        override suspend fun recognize(image: OcrImage, request: OcrRequest): OcrPageResult {
            calls += id
            return TestPages.result(TestPages.column("A", 100, 200, 8, width = 700).map { it.copy(confidence = 0.9f) }, engine = id)
        }
        override fun close() {}
    }

    @Test
    fun freePolicyHasNoMlKitAndNoFastPath() {
        val p = OcrEnginePolicy.forFlavor(DistributionFlavor.FREE)
        assertFalse(p.order.contains("mlkit-v2"))
        assertFalse(p.mlKitFastPathOnSingleColumn)
        assertEquals(listOf("tesseract4android", "ppocrv5-onnx"), p.order)
        assertEquals(OcrEnginePolicy.SHIPPED, OcrEnginePolicy.forFlavor(DistributionFlavor.PLAY))
    }

    @Test
    fun tesseractAloneServesEveryPageClass() = runBlocking {
        val calls = mutableListOf<String>()
        val router = OcrPageRouter(FlavorEngineGuard.registryFor(DistributionFlavor.FREE, listOf(fake("tesseract4android", calls))), OcrEnginePolicy.FREE)
        val single = router.recognize(img, req, PageColumnClass.SINGLE)
        assertEquals(RouteReason.TESSERACT_FULL_PATH, single.decision.reason)
        assertEquals("tesseract4android", single.result.engineId)
        val multi = router.recognize(img, req, PageColumnClass.MULTI)
        assertEquals(RouteReason.MULTI_COLUMN_ALWAYS_TESSERACT, multi.decision.reason)
        assertEquals(listOf("tesseract4android", "tesseract4android"), calls)
        assertEquals(
            RoutingDecision("tesseract4android", RouteReason.TESSERACT_FULL_PATH, PageColumnClass.SINGLE),
            router.firstChoice(PageColumnClass.SINGLE, mlKitCanServe = true, tesseractCanServe = true),
        )
    }

    @Test
    fun shippedPolicyWithMlKitNotInstalledAlsoFallsBackToTesseract() = runBlocking {
        val calls = mutableListOf<String>()
        val out = OcrPageRouter(OcrEnginePolicy.SHIPPED.registryOf(listOf(fake("tesseract4android", calls))))
            .recognize(img, req, PageColumnClass.SINGLE)
        assertEquals(listOf("tesseract4android"), calls)
        assertEquals(RouteReason.TESSERACT_FULL_PATH, out.decision.reason)
    }

    @Test
    fun freeGuardRejectsGoogleAndProprietaryEngines() {
        val c = mutableListOf<String>()
        val bad = listOf(fake("tesseract4android", c), fake("mlkit-v2", c, spdx = "LicenseRef-Google-MLKit-APIs-Terms"), fake("x", c, needsGms = true))
        val v = FlavorEngineGuard.violations(DistributionFlavor.FREE, bad)
        assertEquals(2, v.size)
        assertTrue(v.any { it.startsWith("mlkit-v2") })
        assertThrows(IllegalStateException::class.java) { FlavorEngineGuard.registryFor(DistributionFlavor.FREE, bad) }
        assertTrue(FlavorEngineGuard.violations(DistributionFlavor.PLAY, bad).isEmpty())
        // PP-OCR (Apache-2.0 models, MIT runtime) is allowed in free and stays optional.
        assertTrue(FlavorEngineGuard.violations(DistributionFlavor.FREE, listOf(fake("ppocrv5-onnx", c))).isEmpty())
    }

    @Test
    fun freeFallsBackToPpOcrOnlyWhenTesseractCannotServe() = runBlocking {
        val calls = mutableListOf<String>()
        val router = OcrPageRouter(
            FlavorEngineGuard.registryFor(DistributionFlavor.FREE, listOf(fake("ppocrv5-onnx", calls), fake("tesseract4android", calls, can = false))),
            OcrEnginePolicy.FREE,
        )
        val out = router.recognize(img, req, PageColumnClass.MULTI)
        assertEquals(listOf("ppocrv5-onnx"), calls)
        assertEquals(RouteReason.FALLBACK_AFTER_TESSERACT, out.decision.reason)
    }
}
