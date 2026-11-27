// :ocr/src/testPlay -- runs only in the `play` variants.
package app.ebook.ocr

import app.ebook.ocr.flavor.FlavorOcr
import app.ebook.ocr.tesseract.AssetOpener
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class PlayFlavorTest {
    @TempDir lateinit var dir: File
    private val noAssets = AssetOpener { throw java.io.FileNotFoundException(it) }
    private val req = OcrRequest(languageHints = listOf(OcrLanguage("en")))

    @Test
    fun flavorIsPlayWithTesseractAndBundledMlKit() {
        assertEquals(DistributionFlavor.PLAY, FlavorOcr.flavor)
        assertTrue(FlavorOcr.policy.mlKitFastPathOnSingleColumn)
        val engines = FlavorOcr.engines(dir, noAssets, mlKitVersion = "16.0.1")
        assertEquals(listOf("tesseract4android", "mlkit-v2"), FlavorOcr.registry(engines).engines.map { it.id })
        assertEquals("LicenseRef-Google-MLKit-APIs-Terms", engines.first { it.id == "mlkit-v2" }.capabilities.licenseSpdx)
        Class.forName("com.google.mlkit.vision.text.TextRecognition") // present in play
    }

    @Test
    fun playKeepsTheSingleColumnFastPathAndTesseractForMultiColumn() = runBlocking {
        val calls = mutableListOf<String>()
        val f = OcrFlavorPolicyTest()
        val router = FlavorOcr.router(listOf(f.fake("mlkit-v2", calls), f.fake("tesseract4android", calls)))
        val img = OcrImage.FileImage(File("."))
        assertEquals(RouteReason.SINGLE_COLUMN_MLKIT_FAST_PATH, router.recognize(img, req, PageColumnClass.SINGLE).decision.reason)
        assertEquals(RouteReason.MULTI_COLUMN_ALWAYS_TESSERACT, router.recognize(img, req, PageColumnClass.MULTI).decision.reason)
        assertEquals(listOf("mlkit-v2", "tesseract4android"), calls)
    }

    @Test
    fun playWithMlKitUnableToServeFallsBackToTesseract() = runBlocking {
        val calls = mutableListOf<String>()
        val f = OcrFlavorPolicyTest()
        val out = FlavorOcr.router(listOf(f.fake("mlkit-v2", calls, can = false), f.fake("tesseract4android", calls)))
            .recognize(OcrImage.FileImage(File(".")), req, PageColumnClass.SINGLE)
        assertEquals(RouteReason.MLKIT_UNAVAILABLE, out.decision.reason)
        assertEquals(listOf("tesseract4android"), calls)
    }
}
