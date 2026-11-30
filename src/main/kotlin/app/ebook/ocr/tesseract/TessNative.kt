// :ocr/src/main/kotlin/app/ebook/ocr/tesseract/TessNative.kt
//
// Seam between TesseractOcrEngine and the native Tesseract4Android API, so the JVM tests can replace the native layer
// with a fake (FakeTessBackend in src/test). The real implementation ([Tess4AndroidBackend]) is a thin adapter over
// com.googlecode.tesseract.android.TessBaseAPI / ResultIterator; API surface verified with javap on the (originally vendored, now source-built; public API identical) 
// Tesseract4Android 4.9.0 classes.jar (2026-11-27). The adapter itself is compile-checked only (no device run yet).

package app.ebook.ocr.tesseract

import app.ebook.ocr.OcrImage
import app.ebook.ocr.OcrRect
import app.ebook.ocr.image.BitmapPrep
import app.ebook.ocr.image.PreparedBitmap
import com.googlecode.tesseract.android.ResultIterator
import com.googlecode.tesseract.android.TessBaseAPI
import com.googlecode.tesseract.android.TessBaseAPI.OcrEngineMode
import com.googlecode.tesseract.android.TessBaseAPI.PageIteratorLevel
import com.googlecode.tesseract.android.TessBaseAPI.PageSegMode
import java.util.concurrent.atomic.AtomicBoolean

/** A word as Tesseract's ResultIterator reports it, with its enclosing line/block (pixels of the PREPARED image). */
data class TessWord(
    val text: String,
    /** Tesseract's 0..100 scale; negative means "no confidence". */
    val confidence: Float,
    val box: OcrRect,
    val blockIndex: Int,
    val blockBox: OcrRect,
    val lineIndex: Int,
    val lineBox: OcrRect,
    val lineConfidence: Float,
)

/** An image ready for Tesseract, plus the mapping back to the caller's pixel space. */
interface TessPage {
    /** Size of the upright image in the caller's pixel space (before any downscale). */
    val uprightWidth: Int
    val uprightHeight: Int

    /** preparedWidth / uprightWidth (<= 1). Divide Tesseract coordinates by this. */
    val scale: Float

    /** Frees a bitmap copy the backend created; never the caller's own bitmap. Idempotent. */
    fun release()
}

/**
 * One native TessBaseAPI. NOT thread-safe: [TesseractOcrEngine] confines every session to its own single thread and
 * lends it to one recognition at a time. Only [stop] may be called from another thread (it sets Tesseract's cancel flag).
 */
interface TessSession {
    fun init(dataPath: String, language: String, oem: Int): Boolean
    fun setPageSegMode(psm: Int)
    fun setVariable(name: String, value: String): Boolean
    fun setImage(page: TessPage)

    /** Runs recognition and returns every word in Tesseract's iteration order (block > line > word). */
    fun recognizeWords(): List<TessWord>

    /** hOCR of the last recognition (debug flag only). */
    fun hocr(): String?

    fun version(): String?

    /** Thread-safe cancel request for a running recognition. Idempotent: a second call is a no-op and does not touch native again. */
    fun stop()

    /** Drops the image and results, keeps the loaded model. */
    fun clear()

    /** Frees native memory; the session is unusable afterwards. Idempotent. */
    fun recycle()
}

interface TessBackend {
    fun newSession(): TessSession
    fun preparePage(image: OcrImage, rotationDegrees: Int, maxLongSidePx: Int): TessPage
}

/** Tesseract constants mirrored here so the engine and the JVM tests do not need the AAR's classes. */
object TessConst {
    const val OEM_LSTM_ONLY = 1 // TessBaseAPI.OEM_LSTM_ONLY (benchmark: --oem 1)
    const val PSM_AUTO = 3 // TessBaseAPI.PageSegMode.PSM_AUTO (benchmark: --psm 3)
    const val PSM_SINGLE_BLOCK = 6
    const val PSM_SINGLE_LINE = 7
    const val PSM_SPARSE_TEXT = 11
    const val RIL_BLOCK = 0
    const val RIL_TEXTLINE = 2
    const val RIL_WORD = 3
}

// ------------------------------------------------------------------------------------------------------------------
// Real backend (Android). Compile-checked against Tesseract4Android 4.9.0 + android-all; never run on a device here.
// ------------------------------------------------------------------------------------------------------------------

class Tess4AndroidBackend : TessBackend {
    override fun newSession(): TessSession = Tess4AndroidSession(TessBaseAPI())

    override fun preparePage(image: OcrImage, rotationDegrees: Int, maxLongSidePx: Int): TessPage =
        BitmapTessPage(BitmapPrep.prepare(image, rotationDegrees, maxLongSidePx))
}

internal class BitmapTessPage(val prepared: PreparedBitmap) : TessPage {
    override val uprightWidth: Int get() = prepared.uprightWidth
    override val uprightHeight: Int get() = prepared.uprightHeight
    override val scale: Float get() = prepared.scale
    override fun release() = prepared.releaseIfOwned()
}

internal class Tess4AndroidSession(private val api: TessBaseAPI) : TessSession {
    @Volatile private var recycled = false
    private val stopRequested = AtomicBoolean(false)

    override fun init(dataPath: String, language: String, oem: Int): Boolean =
        api.init(dataPath, language, oemToApi(oem))

    override fun setPageSegMode(psm: Int) = api.setPageSegMode(psmToApi(psm))
    override fun setVariable(name: String, value: String): Boolean = api.setVariable(name, value)

    override fun setImage(page: TessPage) {
        val p = page as? BitmapTessPage ?: error("Tess4AndroidSession needs a BitmapTessPage, got ${page::class.java.name}")
        api.setImage(p.prepared.bitmap)
    }

    override fun recognizeWords(): List<TessWord> {
        // MUST be getHOCRText, not getUTF8Text: only nativeGetHOCRText (tessbaseapi.cpp) installs an ETEXT_DESC
        // cancel monitor; nativeGetUTF8Text calls GetUTF8Text() with no monitor, so stop() is a no-op on that path.
        // Measured on an emulator (docs/DEVICE_TEST_RESULTS.md): with getUTF8Text, 149 s of a 175 s recognition
        // still ran after stop(). GetHOCRText(monitor, page) (hocrrenderer.cpp) calls Recognize(monitor) when needed
        // and leaves page_res_ populated, so the ResultIterator below still has word boxes and confidences.
        // The hOCR HTML the JNI allocates is discarded here and is not parsed or stored (hocr() is a separate,
        // debug-only call). Tesseract 5.5.1 / Tesseract4Android 4.9.0 do wire ETEXT_DESC.cancel and
        // progress_callback2 on this GetHOCRText path (tessbaseapi.cpp: cancelFunc reads cancel_ocr),
        // but TessBaseAPI::Recognize calls FindLines() / SegmentPage with no monitor — those callbacks
        // are first consulted in recog_all_words / RecogAllWordsPassN, once per word. They do not fire
        // during layout. Patching upstream FindLines is not a trivial/justified change, so stop() mid-layout
        // still waits for FindLines to finish on the worker.
        api.getHOCRText(0)
        val it: ResultIterator = api.resultIterator ?: return emptyList()
        val out = ArrayList<TessWord>()
        try {
            it.begin()
            var block = -1
            var line = -1
            var blockBox = OcrRect(0, 0, 0, 0)
            var lineBox = OcrRect(0, 0, 0, 0)
            var lineConf = -1f
            do {
                if (it.isAtBeginningOf(PageIteratorLevel.RIL_BLOCK) || block < 0) {
                    block++
                    blockBox = rectOf(it.getBoundingRect(PageIteratorLevel.RIL_BLOCK))
                }
                if (it.isAtBeginningOf(PageIteratorLevel.RIL_TEXTLINE) || line < 0) {
                    line++
                    lineBox = rectOf(it.getBoundingRect(PageIteratorLevel.RIL_TEXTLINE))
                    lineConf = it.confidence(PageIteratorLevel.RIL_TEXTLINE)
                }
                val text = it.getUTF8Text(PageIteratorLevel.RIL_WORD) ?: continue
                out += TessWord(text, it.confidence(PageIteratorLevel.RIL_WORD), rectOf(it.getBoundingRect(PageIteratorLevel.RIL_WORD)), block, blockBox, line, lineBox, lineConf)
            } while (it.next(PageIteratorLevel.RIL_WORD))
        } finally {
            it.delete()
        }
        return out
    }


    @OcrEngineMode
    private fun oemToApi(oem: Int): Int = when (oem) {
        TessBaseAPI.OEM_TESSERACT_ONLY -> TessBaseAPI.OEM_TESSERACT_ONLY
        TessBaseAPI.OEM_LSTM_ONLY -> TessBaseAPI.OEM_LSTM_ONLY
        TessBaseAPI.OEM_TESSERACT_LSTM_COMBINED -> TessBaseAPI.OEM_TESSERACT_LSTM_COMBINED
        TessBaseAPI.OEM_DEFAULT -> TessBaseAPI.OEM_DEFAULT
        else -> error("unsupported Tesseract OEM $oem")
    }

    @PageSegMode.Mode
    private fun psmToApi(psm: Int): Int = when (psm) {
        PageSegMode.PSM_OSD_ONLY -> PageSegMode.PSM_OSD_ONLY
        PageSegMode.PSM_AUTO_OSD -> PageSegMode.PSM_AUTO_OSD
        PageSegMode.PSM_AUTO_ONLY -> PageSegMode.PSM_AUTO_ONLY
        PageSegMode.PSM_AUTO -> PageSegMode.PSM_AUTO
        PageSegMode.PSM_SINGLE_COLUMN -> PageSegMode.PSM_SINGLE_COLUMN
        PageSegMode.PSM_SINGLE_BLOCK_VERT_TEXT -> PageSegMode.PSM_SINGLE_BLOCK_VERT_TEXT
        PageSegMode.PSM_SINGLE_BLOCK -> PageSegMode.PSM_SINGLE_BLOCK
        PageSegMode.PSM_SINGLE_LINE -> PageSegMode.PSM_SINGLE_LINE
        PageSegMode.PSM_SINGLE_WORD -> PageSegMode.PSM_SINGLE_WORD
        PageSegMode.PSM_CIRCLE_WORD -> PageSegMode.PSM_CIRCLE_WORD
        PageSegMode.PSM_SINGLE_CHAR -> PageSegMode.PSM_SINGLE_CHAR
        PageSegMode.PSM_SPARSE_TEXT -> PageSegMode.PSM_SPARSE_TEXT
        PageSegMode.PSM_SPARSE_TEXT_OSD -> PageSegMode.PSM_SPARSE_TEXT_OSD
        PageSegMode.PSM_RAW_LINE -> PageSegMode.PSM_RAW_LINE
        else -> error("unsupported Tesseract PSM $psm")
    }

    /** PageIterator.getBoundingRect returns android.graphics.Rect (javap); ofCorners tolerates inverted boxes. */
    private fun rectOf(r: android.graphics.Rect?): OcrRect =
        if (r == null) OcrRect(0, 0, 0, 0) else OcrRect.ofCorners(r.left, r.top, r.right, r.bottom)

    override fun hocr(): String? = api.getHOCRText(0)
    override fun version(): String? = api.version
    override fun stop() {
        if (recycled) return
        // invokeOnCancellation and destroy() both call stop(); only the first one may hit JNI.
        if (!stopRequested.compareAndSet(false, true)) return
        api.stop()
    }
    override fun clear() { if (!recycled) api.clear() }
    override fun recycle() {
        if (recycled) return
        recycled = true
        api.recycle()
    }
}
