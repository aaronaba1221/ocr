// :ocr/src/play/kotlin/app/ebook/ocr/flavor/FlavorOcr.kt -- `play` flavor (Google Play). ML Kit (proprietary, bundled)
// is linked under the app's GPLv3 section 7 additional permission (docs/GPL_EXCEPTION.md, finalized 2026-11-29).
package app.ebook.ocr.flavor

import app.ebook.ocr.DistributionFlavor
import app.ebook.ocr.FlavorEngineGuard
import app.ebook.ocr.OcrEngine
import app.ebook.ocr.OcrEnginePolicy
import app.ebook.ocr.OcrEngineRegistry
import app.ebook.ocr.OcrPageRouter
import app.ebook.ocr.mlkit.MlKitOcrEngine
import app.ebook.ocr.mlkit.MlKitScript
import app.ebook.ocr.tesseract.AssetOpener
import app.ebook.ocr.tesseract.TesseractOcrEngine
import java.io.File

object FlavorOcr {
    val flavor: DistributionFlavor = DistributionFlavor.PLAY
    val policy: OcrEnginePolicy = OcrEnginePolicy.PLAY

    /**
     * Tesseract (engine of record) + ML Kit (single-column fast path). [mlKitVersion] / [mlKitScripts] come from the
     * play flavor's BuildConfig (MLKIT_VERSION, MLKIT_SCRIPTS), passed in by :app so :ocr never reads BuildConfig itself.
     */
    fun engines(
        tessDataPath: File,
        assets: AssetOpener,
        mlKitVersion: String?,
        mlKitScripts: String = "latin",
        debugRawOutput: Boolean = false,
        extra: List<OcrEngine> = emptyList(),
    ): List<OcrEngine> = listOf(
        TesseractOcrEngine(tessDataPath, assets, includeHocr = debugRawOutput),
        MlKitOcrEngine(MlKitScript.parseVariants(mlKitScripts), bundled = true, libraryVersion = mlKitVersion),
    ) + extra

    fun registry(engines: List<OcrEngine>): OcrEngineRegistry = FlavorEngineGuard.registryFor(flavor, engines)

    fun router(engines: List<OcrEngine>): OcrPageRouter = OcrPageRouter(registry(engines), policy)
}
