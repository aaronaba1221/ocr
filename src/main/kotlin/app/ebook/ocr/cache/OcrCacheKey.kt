// :ocr/src/main/kotlin/app/ebook/ocr/cache/OcrCacheKey.kt
//
// Cache identity of one OCR page. A cached OcrPage is reusable iff ALL of these match:
//   content (SHA-256 of the source file bytes, or of the image bytes for single-image imports), page index,
//   engine id, engine version (library/build config, never hand-typed), engine variant (script/model),
//   language hints (sorted), preprocessing parameters (PreprocessingParams.canonical()),
//   render DPI (inside the preprocessing string) and OcrSchema.PIPELINE_VERSION (layout heuristics).
// Anything that changes the output must change the key; anything that does not must not (e.g. file name, SAF URI).

package app.ebook.ocr.cache

import app.ebook.ocr.OcrPage
import app.ebook.ocr.OcrSchema
import app.ebook.ocr.PreprocessingParams
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

object ContentHash {
    /** Streams [input] through SHA-256 with a 64 KiB buffer; the caller closes the stream. Lower-case hex. */
    fun sha256(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
        return digest.digest().toHex()
    }

    fun sha256(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).toHex()

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}

data class OcrCacheKey(
    /** SHA-256 hex of the source document bytes. */
    val contentSha256: String,
    val pageIndex: Int,
    val engineId: String,
    val engineVersion: String?,
    val engineVariant: String?,
    val languageHints: List<String>,
    val preprocessing: PreprocessingParams,
    val pipelineVersion: Int = OcrSchema.PIPELINE_VERSION,
) {
    /** Everything except the page index: one directory per (document, engine configuration). */
    fun configCanonical(): String = listOf(
        "engine=$engineId",
        "ver=${engineVersion ?: "-"}",
        "var=${engineVariant ?: "-"}",
        "lang=${languageHints.map { it.lowercase() }.sorted().joinToString("+")}",
        "pre=${preprocessing.canonical()}",
        "pipe=$pipelineVersion",
        "schema=${OcrSchema.SCHEMA_VERSION}",
    ).joinToString("|")

    /** 16 hex chars (64 bits) of the configuration hash; collision-safe within one document's directory. */
    fun configDigest(): String = ContentHash.sha256(configCanonical()).take(16)

    /** Relative path: ab/abcdef.../<configDigest>/page-00012.json */
    fun relativePath(): String =
        "${contentSha256.take(2)}/$contentSha256/${configDigest()}/page-${pageIndex.toString().padStart(5, '0')}.json"
}

interface OcrPageStore {
    suspend fun get(key: OcrCacheKey): OcrPage?
    suspend fun put(key: OcrCacheKey, page: OcrPage)
    /**
     * Raw engine payload (hOCR, JSON, ...). The shipped default writes nothing and always reads null;
     * only a debug-build flag turns this on (see [FileOcrPageStore.storeRawEngineResults]).
     */
    suspend fun putRaw(key: OcrCacheKey, raw: String) {}
    suspend fun getRaw(key: OcrCacheKey): String? = null

    /** Page indices already stored for this document + configuration (resumable jobs skip these). */
    suspend fun completedPages(key: OcrCacheKey): Set<Int>
}

/**
 * JSON files under [root] (app-private, e.g. filesDir/ocr-cache). Writes go to a temp file in the same directory and
 * are renamed into place, so a killed WorkManager job never leaves a half-written page. Corrupt or invalid files are
 * deleted and treated as a miss. Blocking file I/O runs on [io]; pass Dispatchers.IO from :app.
 */
class FileOcrPageStore(
    private val root: File,
    private val io: kotlinx.coroutines.CoroutineDispatcher,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
    /**
     * When false (shipped default) no raw sidecar is written or read, and a leftover `*.raw` from an older
     * debug run is deleted on the next [put]. The app must pass `BuildConfig.DEBUG` (or an equivalent debug
     * flag) explicitly; this module never inspects the app's BuildConfig, so a release build cannot turn
     * this on by accident.
     */
    private val storeRawEngineResults: Boolean = false,
) : OcrPageStore {

    override suspend fun get(key: OcrCacheKey): OcrPage? = kotlinx.coroutines.withContext(io) {
        val file = File(root, key.relativePath())
        if (!file.isFile) return@withContext null
        try {
            val page = json.decodeFromString(OcrPage.serializer(), file.readText())
            if (page.validate().isEmpty() && page.pageIndex == key.pageIndex) page else null.also { file.delete() }
        } catch (e: kotlinx.serialization.SerializationException) {
            file.delete()
            null
        } catch (e: IOException) {
            null
        }
    }

    override suspend fun put(key: OcrCacheKey, page: OcrPage) {
        kotlinx.coroutines.withContext(io) {
            val target = File(root, key.relativePath())
            val dir = target.parentFile ?: throw IOException("no parent for $target")
            if (!dir.isDirectory && !dir.mkdirs()) throw IOException("cannot create $dir")
            val tmp = File(dir, target.name + ".tmp")
            tmp.writeText(json.encodeToString(OcrPage.serializer(), page))
            if (!tmp.renameTo(target)) {
                tmp.delete()
                throw IOException("cannot move $tmp to $target")
            }
            if (!storeRawEngineResults) rawFile(key).delete()
        }
    }

    private fun rawFile(key: OcrCacheKey): File =
        File(root, key.relativePath().removeSuffix(".json") + ".raw")

    override suspend fun putRaw(key: OcrCacheKey, raw: String) {
        if (!storeRawEngineResults) return
        kotlinx.coroutines.withContext(io) {
            val target = rawFile(key)
            val dir = target.parentFile ?: throw IOException("no parent for $target")
            if (!dir.isDirectory && !dir.mkdirs()) throw IOException("cannot create $dir")
            val tmp = File(dir, target.name + ".tmp")
            tmp.writeText(raw)
            if (!tmp.renameTo(target)) {
                tmp.delete()
                throw IOException("cannot move $tmp to $target")
            }
        }
    }

    override suspend fun getRaw(key: OcrCacheKey): String? {
        if (!storeRawEngineResults) return null
        return kotlinx.coroutines.withContext(io) {
            val file = rawFile(key)
            if (file.isFile) file.readText() else null
        }
    }

    override suspend fun completedPages(key: OcrCacheKey): Set<Int> = kotlinx.coroutines.withContext(io) {
        val dir = File(root, key.relativePath()).parentFile ?: return@withContext emptySet()
        val names = dir.listFiles { f -> f.name.startsWith("page-") && f.name.endsWith(".json") } ?: return@withContext emptySet()
        names.mapNotNull { it.name.removePrefix("page-").removeSuffix(".json").toIntOrNull() }.toSet()
    }
}
