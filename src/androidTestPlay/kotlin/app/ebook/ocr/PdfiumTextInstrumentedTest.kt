// PdfiumAndroid 2.0.3 text probe on a real Android runtime, incl. U+FFFE -> soft hyphen via PdfiumText.clean. PLAY flavor only
// (the free flavor has no prebuilt PDFium: platform PdfRenderer there, see PdfRendererTextInstrumentedTest).
// Sample: 3 pages of the US Constitution (GPO, public domain; pages index 4-6 of constitution.pdf, 29 line-end hyphen
// markers), expected text = pypdfium2 5.15.2 (desktop PDFium) output stored next to it.
// FUNCTIONAL evidence only when run on an emulator: no timing claims, no Samsung Galaxy S22 claims.
package app.ebook.ocr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ebook.ocr.eval.OcrMetrics
import app.ebook.ocr.pdf.PdfPageTextSample
import app.ebook.ocr.pdf.PdfiumText
import app.ebook.ocr.pdf.PdfiumTextProbe
import app.ebook.ocr.pdf.TextLayerAssessor
import app.ebook.ocr.pdf.TextLayerVerdict
import io.legere.pdfiumandroid.PdfiumCore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class PdfiumTextInstrumentedTest {
    private val pdfAsset = "pdf/constitution-excerpt.pdf"
    private val fffe = '\uFFFE'
    private val softHyphen = '\u00AD'

    private fun requirePdf(): File {
        DeviceTestAssets.requireAsset(pdfAsset)
        return DeviceTestAssets.copyToCache(pdfAsset)
    }

    /** Desktop PDFium text per page, RAW (with U+FFFE markers). */
    private fun desktopRaw(): List<String> =
        Json.decodeFromString(ListSerializer(String.serializer()), DeviceTestAssets.readText("pdf/constitution-excerpt.pdfium-desktop.json"))

    private fun open(f: File): ParcelFileDescriptor = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)

    private fun count(s: String, c: Char) = s.count { it == c }

    private fun bagF1(a: String, b: String) = OcrMetrics.bagF1(a, b)

    // ------------------------------------------------------------------------------------------------ PdfiumAndroid 2.0.3

    @Test
    fun pdfiumAndroidReturnsTheU_FFFE_hyphenMarkerAndCleanMapsItToSoftHyphen() {
        val f = requirePdf()
        val desktop = desktopRaw()
        PdfiumCore().newDocument(open(f)).use { doc ->
            assertEquals(desktop.size, doc.getPageCount())
            for (i in 0 until doc.getPageCount()) {
                val raw = doc.openPage(i)!!.use { p -> p.openTextPage().use { tp -> tp.textPageGetText(0, tp.textPageCountChars()) ?: "" } }
                val cleaned = PdfiumText.clean(raw)
                val markers = count(raw, fffe)
                DeviceRunReporter.log(
                    "PDFIUM_FFFE",
                    "flavor" to "play",
                    "page" to i,
                    "raw_chars" to raw.length,
                    "fffe_raw" to markers,
                    "fffe_desktop" to count(desktop[i], fffe),
                    "soft_hyphen_after_clean" to count(cleaned, softHyphen),
                    "fffe_after_clean" to count(cleaned, fffe),
                )
                assertTrue("page $i: PdfiumAndroid produced no U+FFFE (assumption of PdfiumText.clean)", markers > 0)
                assertEquals("page $i: same PDFium marker count as desktop pypdfium2", count(desktop[i], fffe), markers)
                assertEquals("clean() leaves U+FFFE", 0, count(cleaned, fffe))
                assertEquals("each marker becomes one soft hyphen", markers, count(cleaned, softHyphen))
                assertEquals("no other text changed", raw.length, cleaned.length)
            }
        }
    }

    @Test
    fun pdfiumTextProbeGivesCleanedTextCloseToDesktopPdfium() = runBlocking {
        val f = requirePdf()
        val desktop = desktopRaw()
        PdfiumTextProbe.open(open(f), closeFd = true).use { probe ->
            assertEquals(3, probe.pageCount)
            for (i in 0 until probe.pageCount) {
                val s = probe.sample(i)
                val want = PdfiumText.clean(desktop[i])
                val cer = DeviceTestAssets.lenientCer(want, s.text)
                DeviceRunReporter.log(
                    "PDFIUM_PROBE",
                    "flavor" to "play",
                    "page" to i,
                    "chars" to s.text.length,
                    "w_pt" to s.widthPt,
                    "h_pt" to s.heightPt,
                    "cer_vs_desktop_pdfium" to "%.5f".format(cer),
                    "fffe" to count(s.text, fffe),
                    "softhyphen" to count(s.text, softHyphen),
                )
                assertFalse("U+FFFE leaked through the probe", s.text.contains(fffe))
                assertTrue(s.text.contains(softHyphen))
                assertTrue("page size ${s.widthPt} x ${s.heightPt}", s.widthPt > 100f && s.heightPt > 100f)
                assertTrue("cer $cer", cer < 0.01)
                assertEquals(TextLayerVerdict.GOOD, TextLayerAssessor.assessPage(s).verdict)
            }
        }
    }

    // ------------------------------------------------------------------------------------------------ pages without text

    /** A PDF whose only content is a bitmap of text (a "scan"): no probe may invent text, the assessor must say NONE. */
    private fun imageOnlyPdf(): File {
        val bmp = Bitmap.createBitmap(1200, 1600, Bitmap.Config.ARGB_8888)
        Canvas(bmp).apply {
            drawColor(Color.WHITE)
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 64f }
            drawText("This sentence is only pixels in a scan.", 80f, 300f, p)
        }
        val doc = PdfDocument()
        val page = doc.startPage(PdfDocument.PageInfo.Builder(612, 792, 1).create())
        page.canvas.drawBitmap(Bitmap.createScaledBitmap(bmp, 612, 792, true), 0f, 0f, null)
        doc.finishPage(page)
        val out = File(DeviceTestAssets.targetContext.cacheDir, "image-only.pdf")
        out.outputStream().use { doc.writeTo(it) }
        doc.close()
        bmp.recycle()
        return out
    }

    @Test
    fun imageOnlyPdfHasNoTextLayerInEveryProbe() = runBlocking {
        val f = imageOnlyPdf()
        val samples = mutableMapOf<String, PdfPageTextSample>()
        PdfiumTextProbe.open(open(f), closeFd = true).use { samples["pdfium"] = it.sample(0) }
        for ((name, s) in samples) {
            DeviceTestAssets.log("IMAGE_ONLY probe=$name chars=${s.text.length}")
            assertEquals("$name", TextLayerVerdict.NONE, TextLayerAssessor.assessPage(s).verdict)
        }
    }

    @Test
    fun corruptFileFailsWithIoExceptionNotACrash() {
        val bad = File(DeviceTestAssets.targetContext.cacheDir, "bad.pdf").apply { writeText("%PDF-1.4 this is not a pdf") }
        val failures = mutableListOf<String>()
        try { PdfiumTextProbe.open(open(bad), closeFd = true).close(); failures += "pdfium opened garbage" } catch (_: java.io.IOException) {}
        assertTrue(failures.toString(), failures.isEmpty())
    }
}
