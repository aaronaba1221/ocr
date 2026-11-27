// Shared helpers for the device/emulator tests that need the BIG assets (bench page scans, extra tessdata, PDF samples).
// Those assets are not in git: scripts/prepare-device-assets.sh stages them, scripts/run-device-tests.sh adds them to the test APK.
// Tests that need them call require...() which SKIPS (Assume) when they are absent, so a plain connectedAndroidTest still works.
//
// Results are written to logcat (tag OCRLENS) and to <filesDir>/ocr-results.log so a run can be audited afterwards.
// Emulator runs are FUNCTIONAL evidence only: no timing claims, no Samsung Galaxy S22 claims.
package app.ebook.ocr

import android.content.Context
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import app.ebook.ocr.eval.OcrMetrics
import org.junit.Assume.assumeTrue
import java.io.File

object DeviceTestAssets {
    const val TAG = "OCRLENS"

    /** The test APK's own assets (androidTest source set + OCR_TEST_ASSETS directory (scripts/device-assets-init.gradle)). */
    val assetContext: Context get() = InstrumentationRegistry.getInstrumentation().context
    val targetContext: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    /** Single-column bench pages: p01-p03 and p07-p12 (the set Tesseract fast scored 2.3 % lenient mean CER on, desktop). */
    val SINGLE_COLUMN_PAGES = listOf("p01", "p02", "p03", "p07", "p08", "p09", "p10", "p11", "p12")

    /** Tesseract language the desktop benchmark used per page (default eng): /workspace/ocr-bench/tools/run_bench.py. */
    val DESKTOP_TESS_LANG = mapOf("p09" to "fra", "p10" to "lat", "p11" to "ita")
    val BCP47_FOR_TESS = mapOf("fra" to "fr", "lat" to "la", "ita" to "it", "eng" to "en")

    /** Desktop Tesseract 5.5.0 tessdata_fast lenient CER per page, /workspace/ocr-bench/results/metrics.csv (tess_fast, cer_len). */
    val DESKTOP_TESS_FAST_CER_LEN = mapOf(
        "p01" to 0.0020090406830738324, "p02" to 0.004806151874399231, "p03" to 0.007512019230769231,
        "p04" to 0.008086253369272238, "p05" to 0.010069101678183614, "p06" to 0.09064155385520895,
        "p07" to 0.008754863813229572, "p08" to 0.015523932729624839, "p09" to 0.00975816716164616,
        "p10" to 0.0671400903808909, "p11" to 0.08527648234510327, "p12" to 0.0065293822199899544,
    )

    fun exists(path: String): Boolean = runCatching { assetContext.assets.open(path).close(); true }.getOrDefault(false)

    fun requireAsset(path: String) = assumeTrue("asset $path missing: run scripts/prepare-device-assets.sh and run scripts/run-device-tests.sh", exists(path))

    fun readText(path: String): String = assetContext.assets.open(path).use { it.readBytes().toString(Charsets.UTF_8) }

    /** Copies a test-APK asset to the target app's cache and returns the file (JPEG scans are handed to the engines as FileImage). */
    fun copyToCache(path: String): File {
        val out = File(targetContext.cacheDir, "testassets/" + path.replace('/', '_'))
        out.parentFile!!.mkdirs()
        if (!out.isFile) assetContext.assets.open(path).use { i -> out.outputStream().use { o -> i.copyTo(o) } }
        return out
    }

    fun gt(id: String): String = readText("bench/$id/gt.txt")
    fun pageFile(id: String): File = copyToCache("bench/$id/page.jpg")

    /** Lenient CER with the benchmark's own normalisation (OcrMetrics is parity-tested against score.py). */
    fun lenientCer(reference: String, hypothesis: String): Double =
        OcrMetrics.cer(OcrMetrics.lenient(reference), OcrMetrics.lenient(hypothesis))

    @Synchronized
    fun log(line: String) {
        Log.i(TAG, line)
        runCatching { File(targetContext.filesDir, "ocr-results.log").appendText(line + "\n") }
    }
}
