package app.ebook.ocr

import app.ebook.ocr.cache.FileOcrPageStore
import app.ebook.ocr.cache.OcrCacheKey
import app.ebook.ocr.layout.PageAssembler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class FileOcrPageStoreTest {
    private val key = OcrCacheKey(
        contentSha256 = "a".repeat(64),
        pageIndex = 3,
        engineId = "tesseract4android",
        engineVersion = "4.9.0",
        engineVariant = null,
        languageHints = listOf("en"),
        preprocessing = PreprocessingParams(),
    )

    private fun page() = PageAssembler().assemble(3, TestPages.result(TestPages.column("A", 100, 200, 4, width = 700)))

    @Test
    fun rawSidecarIsNotWrittenUnlessDebugFlagIsOn(@TempDir dir: File) = runBlocking {
        val shipped = FileOcrPageStore(dir, Dispatchers.Unconfined, storeRawEngineResults = false)
        shipped.put(key, page())
        shipped.putRaw(key, "<hocr>secret</hocr>")
        assertNull(shipped.getRaw(key))
        val raw = File(dir, key.relativePath().removeSuffix(".json") + ".raw")
        assertFalse(raw.exists(), "shipped store must not write a raw sidecar")
        assertTrue(File(dir, key.relativePath()).isFile)
    }

    @Test
    fun debugFlagWritesAndReadsRawAndReleasePutDeletesLeftovers(@TempDir dir: File) = runBlocking {
        val debug = FileOcrPageStore(dir, Dispatchers.Unconfined, storeRawEngineResults = true)
        debug.put(key, page())
        debug.putRaw(key, "<hocr>debug-only</hocr>")
        assertEquals("<hocr>debug-only</hocr>", debug.getRaw(key))
        val raw = File(dir, key.relativePath().removeSuffix(".json") + ".raw")
        assertTrue(raw.isFile)

        val shipped = FileOcrPageStore(dir, Dispatchers.Unconfined, storeRawEngineResults = false)
        assertNull(shipped.getRaw(key), "a release store must not read a leftover sidecar")
        shipped.put(key, page())
        assertFalse(raw.exists(), "a release put must delete a leftover debug sidecar")
    }
}
