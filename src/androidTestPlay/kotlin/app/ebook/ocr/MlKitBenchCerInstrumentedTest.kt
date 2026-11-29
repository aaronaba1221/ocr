// ML Kit v2 (bundled, play flavor) on the single-column bench pages p01-p03, p07-p12: the first real ML Kit CER, same
// pages, same lenient normalisation (OcrMetrics, parity-tested with the benchmark's score.py) and same raw-engine-text
// method as the Tesseract fast desktop numbers (2.3 % lenient mean) in /workspace/ocr-bench/results/metrics.csv.
// EMULATOR RUNS ARE FUNCTIONAL EVIDENCE: the numbers say how well ML Kit reads these pages, not how fast, and are not S22 numbers.
// Requires the big assets (scripts/prepare-device-assets.sh); skips without them.
package app.ebook.ocr

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ebook.ocr.DeviceTestAssets.DESKTOP_TESS_FAST_CER_LEN
import app.ebook.ocr.DeviceTestAssets.SINGLE_COLUMN_PAGES
import app.ebook.ocr.DeviceTestAssets.lenientCer
import app.ebook.ocr.mlkit.MlKitOcrEngine
import app.ebook.ocr.mlkit.MlKitScript
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MlKitBenchCerInstrumentedTest {
    private val engine = MlKitOcrEngine(setOf(MlKitScript.LATIN), bundled = true, libraryVersion = BuildConfig.MLKIT_VERSION)

    @After
    fun tearDown() = engine.close()

    @Test
    fun mlKitCerOnSingleColumnBenchPages() = runBlocking {
        DeviceTestAssets.requireAsset("bench/p01/page.jpg")
        val cers = mutableListOf<Double>()
        val pages = androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("ocr.pages")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: SINGLE_COLUMN_PAGES
        for (id in pages) {
            // Latin-script model: no per-language hint needed; the same request for every page (p09-p11 are French/Latin/Italian).
            val timed = DeviceRunReporter.withMemoryTiming {
                withTimeout(20 * 60_000L) { engine.recognize(OcrImage.FileImage(DeviceTestAssets.pageFile(id))) }
            }
            val r = timed.result
            val cer = lenientCer(DeviceTestAssets.gt(id), r.text)
            cers += cer
            DeviceRunReporter.log(
                "CER",
                "engine" to "mlkit",
                "flavor" to "play",
                "page" to id,
                "cer_len" to "%.4f".format(cer),
                "tess_fast_desktop" to "%.4f".format(DESKTOP_TESS_FAST_CER_LEN.getValue(id)),
                "blocks" to r.blocks.size,
                "img" to "${r.imageWidth}x${r.imageHeight}",
                "v" to r.engineVersion,
                "mean_conf" to r.meanConfidence(),
                *timed.pairs(),
            )
            assertTrue("$id: no text", r.text.isNotBlank())
        }
        val mean = cers.average()
        val tess = pages.map { DESKTOP_TESS_FAST_CER_LEN.getValue(it) }.average()
        DeviceRunReporter.log(
            "CER_MEAN",
            "engine" to "mlkit",
            "flavor" to "play",
            "n" to cers.size,
            "mean_cer_len" to "%.4f".format(mean),
            "tess_fast_desktop_mean" to "%.4f".format(tess),
        )
    }
}
