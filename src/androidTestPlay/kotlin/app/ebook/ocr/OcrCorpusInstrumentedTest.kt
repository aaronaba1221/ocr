// UNCOMPILED against a device build and NEVER RUN: needs the mini corpus in src/androidTest/assets/corpus-mini (CORPUS.md)
// and a device or emulator. Official timing and threshold-calibration unit: Samsung Galaxy S22 (ReferenceDevice).
// ML Kit's accuracy and speed on these pages are UNKNOWN until this runs: it is the missing half of the benchmark in /workspace/ocr-bench.
// Do not invent S22 timings; log Build.MODEL / HARDWARE so an S22 run is distinguishable from any other unit.
package app.ebook.ocr

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.ebook.ocr.eval.OcrMetrics
import app.ebook.ocr.layout.PageAssembler
import app.ebook.ocr.layout.PreSplitMode
import app.ebook.ocr.layout.PreSplitRecognizer
import app.ebook.ocr.mlkit.MlKitOcrEngine
import app.ebook.ocr.mlkit.MlKitScript
// BuildConfig.MLKIT_VERSION exists in the play flavor only (build.gradle.kts productFlavors.play).
import app.ebook.ocr.text.OcrTextMapBuilder
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class OcrCorpusInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val assets = instrumentation.context // androidTest APK assets
    private val engine = MlKitOcrEngine(setOf(MlKitScript.LATIN), bundled = true, libraryVersion = BuildConfig.MLKIT_VERSION)

    @After
    fun tearDown() = engine.close()

    @Test
    fun mlKitOnMiniCorpus() = runBlocking {
        val ids = CorpusAssets.ids(assets)
        assumeTrue("mini corpus not installed", ids.isNotEmpty())
        val thresholds = CorpusAssets.thresholds(assets)
        val assembler = PageAssembler()
        val rows = StringBuilder("engine,page,category,cer_len,wer_len,bagf1,reading_order,paragraph_f1,ms,device,hardware,reference\n")
        println("REFERENCE_DEVICE=${ReferenceDevice.NAME} RAM_GB=${ReferenceDevice.RAM_GB} CPU_NOTE=${ReferenceDevice.CPU_NOTE} UNIT model=${Build.MODEL} hardware=${Build.HARDWARE} board=${Build.BOARD} manufacturer=${Build.MANUFACTURER}")
        val failures = mutableListOf<String>()

        for (id in ids) {
            val gt = CorpusAssets.gt(assets, id)
            val bitmap = CorpusAssets.page(assets, id)
            val request = OcrRequest(languageHints = listOf(OcrLanguage(gt.language)))
            val start = System.nanoTime()
            val result = engine.recognize(OcrImage.BitmapImage(bitmap), request)
            val ms = (System.nanoTime() - start) / 1_000_000
            val page = assembler.assemble(0, result, engineVariant = "latin")
            check(page.validate().isEmpty()) { "$id: ${page.validate()}" }
            val hyp = OcrTextMapBuilder.build(listOf(page)).text.split("\n\n").filter { it.isNotBlank() }
            val s = OcrMetrics.score(gt.speakable.map { it.text }, hyp)
            rows.append("mlkit-v2,$id,${gt.category},${s.cerLenient},${s.werLenient},${s.bagF1},${s.readingOrderAccuracy},${s.paragraphBoundaryF1},$ms,${Build.MODEL},${Build.HARDWARE},${ReferenceDevice.NAME}\n")

            val t = thresholds.perCategory[gt.category]
            if (t == null) {
                failures += "$id: no thresholds for category ${gt.category}"
            } else {
                if (s.cerLenient > t.maxCerLenient) failures += "$id CER ${s.cerLenient} > ${t.maxCerLenient}"
                if (s.werLenient > t.maxWerLenient) failures += "$id WER ${s.werLenient} > ${t.maxWerLenient}"
                if (s.readingOrderAccuracy < t.minReadingOrder) failures += "$id reading order ${s.readingOrderAccuracy} < ${t.minReadingOrder}"
                if (s.paragraphBoundaryF1 < t.minParagraphF1) failures += "$id paragraph F1 ${s.paragraphBoundaryF1} < ${t.minParagraphF1}"
            }
            bitmap.recycle()
        }
        val out = File(instrumentation.targetContext.getExternalFilesDir("ocr-report") ?: instrumentation.targetContext.filesDir, "mlkit-corpus.csv")
        out.writeText(rows.toString())
        println("OCR report: ${out.absolutePath}")
        // Thresholds marked status=provisional only warn; once status=="calibrated" they fail the build.
        if (thresholds.status == "calibrated") assertTrue(failures.joinToString("\n"), failures.isEmpty())
        else failures.forEach { println("PROVISIONAL THRESHOLD MISS: $it") }
    }

    /** Same pages with the image-level column pre-split in front of ML Kit, to find out whether ML Kit needs it (UNKNOWN). */
    @Test
    fun mlKitWithPreSplitOnTwoColumnPages() = runBlocking {
        val ids = CorpusAssets.ids(assets).filter { CorpusAssets.gt(assets, it).columns >= 2 }
        assumeTrue("no two-column pages in the mini corpus", ids.isNotEmpty())
        val splitter = PreSplitRecognizer()
        val assembler = PageAssembler()
        for (id in ids) {
            val gt = CorpusAssets.gt(assets, id)
            val bitmap = CorpusAssets.page(assets, id)
            val request = OcrRequest(languageHints = listOf(OcrLanguage(gt.language)))
            fun score(r: OcrPageResult): Double {
                val hyp = OcrTextMapBuilder.build(listOf(assembler.assemble(0, r))).text.split("\n\n").filter { it.isNotBlank() }
                return OcrMetrics.score(gt.speakable.map { it.text }, hyp).readingOrderAccuracy
            }
            val plain = score(engine.recognize(OcrImage.BitmapImage(bitmap), request))
            val split = score(splitter.recognize(engine, bitmap, request))
            println("RESULT $id readingOrder plain=$plain presplit=$split (decides PreSplitMode for mlkit-v2)")
            assertTrue("pre-split must not make reading order worse by more than 0.05 on $id", split >= plain - 0.05)
            bitmap.recycle()
        }
        assertTrue(PreSplitMode.entries.isNotEmpty())
    }
}
