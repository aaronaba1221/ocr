// Platform PDF text probes on a real Android runtime: PdfRenderer (API 35+) and PdfRendererPreV (S-extension 13+). Both flavors
// (PdfiumAndroid is play-only: see PdfiumTextInstrumentedTest in src/androidTestPlay).
// Sample: 3 pages of the US Constitution (GPO, public domain; pages index 4-6 of constitution.pdf, 29 line-end hyphen
// markers), expected text = pypdfium2 5.15.2 (desktop PDFium) output stored next to it.
// FUNCTIONAL evidence only when run on an emulator: no timing claims, no Samsung Galaxy S22 claims.
package app.ebook.ocr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ebook.ocr.eval.OcrMetrics
import app.ebook.ocr.pdf.PdfPageTextSample
import app.ebook.ocr.pdf.PdfRendererPreVTextProbe
import app.ebook.ocr.pdf.PdfRendererTextProbe
import app.ebook.ocr.pdf.PdfTextApi
import app.ebook.ocr.pdf.PdfTextProbe
import app.ebook.ocr.pdf.PdfTextProbeFactory
import app.ebook.ocr.pdf.TextLayerAssessor
import app.ebook.ocr.pdf.TextLayerVerdict
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class PdfRendererTextInstrumentedTest {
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

    // ------------------------------------------------------------------------------------------------ platform PdfRenderer (API 35+)

    @Test
    fun factoryPicksPdfRendererOnApi35AndItsTextMatchesDesktop() = runBlocking {
        assumeTrue("PdfRenderer text API needs API 35", Build.VERSION.SDK_INT >= 35)
        val f = requirePdf()
        val desktop = desktopRaw()
        assertEquals(PdfTextApi.Kind.PDF_RENDERER, PdfTextProbeFactory.kind())
        val probe = PdfTextProbeFactory.open(open(f))
        probe.use {
            assertTrue("factory returned ${it::class.java.simpleName}", it is PdfRendererTextProbe)
            checkPlatformProbe(it, desktop, "PDFRENDERER")
        }
    }

    @Test
    fun pdfRendererPreVProbeWorksWithSExtension13() = runBlocking {
        assumeTrue("PdfRendererPreV needs API 31+", Build.VERSION.SDK_INT >= 31)
        assumeTrue("S extension ${PdfTextProbeFactory.sExtensionVersion()} < 13", PdfTextProbeFactory.sExtensionVersion() >= PdfTextApi.S_EXTENSION_MIN)
        val f = requirePdf()
        PdfRendererPreVTextProbe.open(open(f), closeFd = true).use { checkPlatformProbe(it, desktopRaw(), "PDFRENDERER_PREV") }
    }

    private suspend fun checkPlatformProbe(probe: PdfTextProbe, desktopRaw: List<String>, tag: String) {
        assertEquals(3, probe.pageCount)
        for (i in 0 until probe.pageCount) {
            val s = probe.sample(i)
            val want = desktopRaw[i].replace(fffe, softHyphen)
            val cer = DeviceTestAssets.lenientCer(want, s.text)
            DeviceTestAssets.log(
                "$tag page=$i chars=${s.text.length} w=${s.widthPt} h=${s.heightPt} bagF1_vs_desktop=${"%.4f".format(bagF1(want, s.text))} " +
                    "cer_vs_desktop=${"%.5f".format(cer)} fffe=${count(s.text, fffe)} softhyphen=${count(s.text, softHyphen)} hyphen_lineend=${Regex("-\\s*\\n").findAll(s.text).count()}",
            )
            assertTrue("page $i: empty text", s.text.length > 500)
            assertTrue(bagF1(want, s.text) > 0.95)
            assertFalse("page $i: U+FFFE reaches the caller (PdfiumText.clean not applied)", s.text.contains(fffe))
            assertEquals(TextLayerVerdict.GOOD, TextLayerAssessor.assessPage(s).verdict)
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
        if (Build.VERSION.SDK_INT >= 35) PdfRendererTextProbe.open(open(f), closeFd = true).use { samples["pdfrenderer"] = it.sample(0) }
        for ((name, s) in samples) {
            DeviceTestAssets.log("IMAGE_ONLY probe=$name chars=${s.text.length}")
            assertEquals("$name", TextLayerVerdict.NONE, TextLayerAssessor.assessPage(s).verdict)
        }
    }

    @Test
    fun corruptFileFailsWithIoExceptionNotACrash() {
        val bad = File(DeviceTestAssets.targetContext.cacheDir, "bad.pdf").apply { writeText("%PDF-1.4 this is not a pdf") }
        val failures = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 35) {
            try { PdfRendererTextProbe.open(open(bad), closeFd = true).close(); failures += "pdfrenderer opened garbage" } catch (_: java.io.IOException) {}
        }
        assertTrue(failures.toString(), failures.isEmpty())
    }
}
