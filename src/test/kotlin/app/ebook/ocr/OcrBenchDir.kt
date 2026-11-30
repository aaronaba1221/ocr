package app.ebook.ocr

import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File

/**
 * Optional path to the ocr-bench tree (metrics.csv, data/pages/...).
 *
 * Resolved from, in order: the system property `ocr.bench.dir` (set by Gradle from
 * `-Pocr.benchDir` or the `OCR_BENCH_DIR` environment variable), then `OCR_BENCH_DIR`
 * itself when tests are launched without Gradle (`scripts/run-jvm-tests.sh`).
 * There is no default of `/workspace/ocr-bench`: when the path is unset or the
 * directory is missing, [resolve] is null and [require] skips the test so CI and
 * F-Droid do not depend on a box path.
 */
object OcrBenchDir {
    fun resolve(): File? {
        val raw = listOf(
            System.getProperty("ocr.bench.dir"),
            System.getProperty("ocr.benchDir"),
            System.getenv("OCR_BENCH_DIR"),
        ).firstOrNull { !it.isNullOrBlank() } ?: return null
        return File(raw.trim()).takeIf { it.isDirectory }
    }

    /** Skips the calling test when the bench tree is not configured or not present. */
    fun require(): File {
        val dir = resolve()
        assumeTrue(dir != null, "benchmark data not configured (set OCR_BENCH_DIR or -Pocr.benchDir / -Docr.bench.dir)")
        return dir!!
    }
}
