// :ocr/src/main/kotlin/app/ebook/ocr/tesseract/TessData.kt
//
// First-run installation of bundled traineddata: copy from APK assets to app-private storage (Tesseract reads a file
// path), verify SHA-256, then atomically rename. Pure JVM (asset access is injected), so it is unit-tested on the box.

package app.ebook.ocr.tesseract

import app.ebook.ocr.OcrException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/** One traineddata file the APK bundles. */
data class BundledTessData(
    /** Tesseract language code, e.g. "eng". */
    val tessLang: String,
    /** Path inside the APK assets. */
    val assetPath: String,
    /** Lower-case hex SHA-256 of the file. */
    val sha256: String,
    val sizeBytes: Long,
)

object TessData {
    /**
     * tessdata_fast eng (Apache-2.0), the exact file the benchmark scored (3.3 % lenient CER, /workspace/ocr-bench).
     * SHA-256 measured on the box 2026-11-27.
     */
    val ENG_FAST = BundledTessData(
        tessLang = "eng",
        assetPath = "tessdata/eng.traineddata",
        sha256 = "7d4322bd2a7749724879683fc3912cb542f19906c83bcc1a52132556427170b2",
        sizeBytes = 4_113_088L,
    )

    /** v1 is English only. */
    val BUNDLED: List<BundledTessData> = listOf(ENG_FAST)
}

/** Opens an APK asset. In the app: `{ path -> context.assets.open(path) }`. */
fun interface AssetOpener {
    @Throws(IOException::class)
    fun open(path: String): InputStream
}

/**
 * Installs bundled traineddata into `<dataPath>/tessdata/`. [dataPath] is the directory that CONTAINS `tessdata`
 * (Tesseract4Android's `init(dataPath, ...)` argument).
 *
 * A `<lang>.traineddata.sha256` sidecar records a verified install so later launches do not re-hash 4 MB; if the sidecar
 * is missing or disagrees with the pinned checksum (app update shipped a new model), the file is re-copied.
 * Not thread-safe by itself: callers serialize through [TesseractOcrEngine]'s install lock.
 */
class TessDataInstaller(
    private val dataPath: File,
    private val assets: AssetOpener,
    private val bundled: List<BundledTessData> = TessData.BUNDLED,
) {
    val tessdataDir: File get() = File(dataPath, "tessdata")

    fun bundledFor(tessLang: String): BundledTessData? = bundled.firstOrNull { it.tessLang == tessLang }

    fun targetFile(tessLang: String): File = File(tessdataDir, "$tessLang.traineddata")

    private fun sidecar(tessLang: String): File = File(tessdataDir, "$tessLang.traineddata.sha256")

    /** Cheap check (two file reads, no hashing): installed and recorded as verified against the pinned checksum. */
    fun isInstalled(tessLang: String): Boolean {
        val b = bundledFor(tessLang) ?: return targetFile(tessLang).isFile // side-loaded language: trust presence
        val f = targetFile(tessLang)
        val s = sidecar(tessLang)
        return f.isFile && f.length() == b.sizeBytes && s.isFile && s.readText().trim() == b.sha256
    }

    /**
     * Ensures [tessLang] is installed. Returns true if a copy happened. Throws [OcrException.ModelMissing] when the
     * language is neither bundled nor present, and [OcrException.EngineFailure] on a checksum mismatch (the
     * temp file is deleted; nothing half-written is ever left under the final name).
     */
    fun ensureInstalled(tessLang: String, onProgress: (bytesDone: Long, bytesTotal: Long?) -> Unit = { _, _ -> }): Boolean {
        if (isInstalled(tessLang)) return false
        val b = bundledFor(tessLang) ?: throw OcrException.ModelMissing("tessdata:$tessLang")
        if (!tessdataDir.isDirectory && !tessdataDir.mkdirs()) {
            throw OcrException.EngineFailure("cannot create ${tessdataDir.path}")
        }
        val tmp = File(tessdataDir, "$tessLang.traineddata.part")
        val digest = MessageDigest.getInstance("SHA-256")
        var done = 0L
        try {
            assets.open(b.assetPath).use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        digest.update(buf, 0, n)
                        out.write(buf, 0, n)
                        done += n
                        onProgress(done, b.sizeBytes)
                    }
                    out.fd.sync()
                }
            }
        } catch (e: IOException) {
            tmp.delete()
            throw OcrException.ModelMissing("tessdata:$tessLang (asset ${b.assetPath}: ${e.message})")
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (actual != b.sha256) {
            tmp.delete()
            throw OcrException.EngineFailure("tessdata $tessLang checksum mismatch: got $actual, expected ${b.sha256}")
        }
        val target = targetFile(tessLang)
        if (target.exists() && !target.delete()) throw OcrException.EngineFailure("cannot replace ${target.path}")
        if (!tmp.renameTo(target)) {
            tmp.delete()
            throw OcrException.EngineFailure("cannot move ${tmp.path} to ${target.path}")
        }
        sidecar(tessLang).writeText(b.sha256 + "\n")
        return true
    }
}
