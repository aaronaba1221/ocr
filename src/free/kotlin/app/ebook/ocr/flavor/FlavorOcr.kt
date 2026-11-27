// :ocr/src/free/kotlin/app/ebook/ocr/flavor/FlavorOcr.kt -- `free` flavor (F-Droid). NO Google SDKs in this source set
// or in the freeRuntimeClasspath (scripts/check-free-classpath.sh, FreeClasspathTest).
package app.ebook.ocr.flavor

import app.ebook.ocr.DistributionFlavor
import app.ebook.ocr.FlavorEngineGuard
import app.ebook.ocr.OcrEngine
import app.ebook.ocr.OcrEnginePolicy
import app.ebook.ocr.OcrEngineRegistry
import app.ebook.ocr.OcrPageRouter
import app.ebook.ocr.tesseract.AssetOpener
import app.ebook.ocr.tesseract.TesseractOcrEngine
import java.io.File

object FlavorOcr {
    val flavor: DistributionFlavor = DistributionFlavor.FREE
    val policy: OcrEnginePolicy = OcrEnginePolicy.FREE

    /** Tesseract is the full OCR path. PP-OCR (Apache-2.0 models, MIT runtime) may be appended once implemented; optional. */
    fun engines(tessDataPath: File, assets: AssetOpener, debugRawOutput: Boolean = false, extra: List<OcrEngine> = emptyList()): List<OcrEngine> =
        listOf(TesseractOcrEngine(tessDataPath, assets, includeHocr = debugRawOutput)) + extra

    fun registry(engines: List<OcrEngine>): OcrEngineRegistry = FlavorEngineGuard.registryFor(flavor, engines)

    fun router(engines: List<OcrEngine>): OcrPageRouter = OcrPageRouter(registry(engines), policy)
}
