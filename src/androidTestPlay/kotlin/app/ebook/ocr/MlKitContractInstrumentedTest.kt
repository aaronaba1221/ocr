// Instrumented contract tests for ML Kit (play flavor): each test pins one assumption that MlKitOcrEngine / MlKitTextMapper make
// about ML Kit. First run: see docs/DEVICE_TEST_RESULTS.md (emulator, functional only; the real S22 run is still open).
package app.ebook.ocr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Typeface
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ebook.ocr.mlkit.MlKitOcrEngine
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MlKitContractInstrumentedTest {
    private val engine = MlKitOcrEngine()

    @After
    fun tearDown() = engine.close()

    /** White 1200x1600 page with two black lines of 56 px sans text at known positions. */
    private fun syntheticPage(): Bitmap {
        val bmp = Bitmap.createBitmap(1200, 1600, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.WHITE)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 56f; typeface = Typeface.SANS_SERIF }
        c.drawText("Reading order matters", 100f, 300f, p)
        c.drawText("for the audiobook", 100f, 420f, p)
        return bmp
    }

    @Test
    fun textBoxesAndConfidenceAreInPixelSpaceAndRange() = runBlocking {
        val bmp = syntheticPage()
        val r = engine.recognize(OcrImage.BitmapImage(bmp))
        assertEquals(1200, r.imageWidth)
        assertEquals(1600, r.imageHeight)
        assertTrue("text: ${r.text}", r.text.lowercase().contains("reading order"))
        val first = r.blocks.flatMap { it.lines }.minBy { it.box.top }
        // CONTRACT: pixel coordinates, origin top-left. Baseline 300 => box.bottom within ~25 px of 300 + descent.
        assertTrue("first line box ${first.box}", first.box.left in 80..130 && first.box.top in 230..300 && first.box.bottom in 290..345)
        val confidences = r.blocks.flatMap { it.lines }.flatMap { l -> listOfNotNull(l.confidence) + l.words.mapNotNull { it.confidence } }
        // CONTRACT: null (unavailable) or within 0..1. If ML Kit reports 0 for "no confidence", MlKitTextMapper maps it to null.
        assertTrue(confidences.all { it in 0f..1f })
        println("RESULT confidences present: ${confidences.size}, min=${confidences.minOrNull()}, max=${confidences.maxOrNull()}")
        bmp.recycle()
    }

    /** Rotation is applied by our BitmapPrep, never by ML Kit, so geometry must be in the ROTATED image's pixel space. */
    @Test
    fun rotationHintProducesGeometryInRotatedSpace() = runBlocking {
        val upright = syntheticPage()
        val sideways = Bitmap.createBitmap(upright, 0, 0, upright.width, upright.height, Matrix().apply { postRotate(90f) }, true)
        // sideways is the upright page rotated 90 clockwise; rotating it by 270 clockwise makes it upright again.
        val r = engine.recognize(OcrImage.BitmapImage(sideways), OcrRequest(rotationDegrees = 270))
        assertEquals(1200, r.imageWidth)
        assertEquals(1600, r.imageHeight)
        assertTrue("text: ${r.text}", r.text.lowercase().contains("reading order"))
        upright.recycle()
        sideways.recycle()
    }

    @Test
    fun blankPageReturnsEmptyResultNotAnException() = runBlocking {
        val bmp = Bitmap.createBitmap(800, 1000, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val r = engine.recognize(OcrImage.BitmapImage(bmp))
        assertTrue(r.blocks.isEmpty())
        bmp.recycle()
    }

    @Test
    fun cancellationDoesNotCrashAndEngineStaysUsable() = runBlocking {
        val bmp = syntheticPage()
        val job = launch(start = CoroutineStart.UNDISPATCHED) { engine.recognize(OcrImage.BitmapImage(bmp)) }
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        // late result of the cancelled call must be discarded and a new call must work
        val r = async { engine.recognize(OcrImage.BitmapImage(bmp)) }.await()
        assertTrue(r.text.isNotBlank())
    }

    @Test
    fun closeIsIdempotentAndEngineReinitializes() = runBlocking {
        val bmp = syntheticPage()
        engine.recognize(OcrImage.BitmapImage(bmp))
        engine.close()
        engine.close()
        assertTrue(engine.recognize(OcrImage.BitmapImage(bmp)).text.isNotBlank())
        bmp.recycle()
    }

    @Test
    fun unsupportedScriptIsRefusedSoRegistryFallsBack() = runBlocking {
        assertFalse(engine.canServe(OcrRequest(languageHints = listOf(OcrLanguage("ru")))))
        assertFalse(engine.canServe(OcrRequest(languageHints = listOf(OcrLanguage("ar")))))
        assertTrue(engine.canServe(OcrRequest(languageHints = listOf(OcrLanguage("fr")))))
        assertNotNull(engine.capabilities.supportedLanguages)
    }
}
