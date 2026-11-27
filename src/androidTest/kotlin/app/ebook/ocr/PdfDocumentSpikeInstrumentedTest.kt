// SPIKE, never run (needs a device). Question: can android.graphics.pdf.PdfDocument produce a searchable PDF (page image + an
// INVISIBLE text layer) without a third-party PDF writer? The test only gathers facts and prints them with the "SPIKE" prefix;
// it asserts nothing about invisibility because the answer is not known. Read the logcat lines, then decide per DESIGN.md 2.8:
//   * If drawing text with alpha 0 emits no text operators (Skia may skip fully transparent paints): try alpha 1/255 or a
//     colour equal to the background; if that is still visible/unusable, use the hand-rolled writer (render mode 3).
//   * Even when text operators exist, check by hand that (a) text is selectable/searchable in a viewer, (b) the extracted order is
//     the OcrTextMap order, (c) fonts are embedded subsets (file size), (d) non-Latin text survives (ToUnicode).
package app.ebook.ocr

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.Inflater

@RunWith(AndroidJUnit4::class)
class PdfDocumentSpikeInstrumentedTest {
    private fun build(alpha: Int, out: File): ByteArray {
        val doc = PdfDocument()
        val page = doc.startPage(PdfDocument.PageInfo.Builder(612, 792, 1).create())
        val bmp = Bitmap.createBitmap(612, 792, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(240, 240, 230)) }
        page.canvas.drawBitmap(bmp, 0f, 0f, null)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(alpha, 0, 0, 0); textSize = 12f }
        page.canvas.drawText("Invisible searchable text SPIKE-MARKER", 72f, 100f, paint)
        doc.finishPage(page)
        out.outputStream().use { doc.writeTo(it) }
        doc.close()
        bmp.recycle()
        return out.readBytes()
    }

    /** Concatenates raw and inflated stream bodies so operators can be searched as ASCII. */
    private fun streamsAsText(pdf: ByteArray): String {
        val s = String(pdf, Charsets.ISO_8859_1)
        val sb = StringBuilder()
        var i = 0
        while (true) {
            val a = s.indexOf("stream", i).takeIf { it >= 0 } ?: break
            val bodyStart = a + 6 + (if (s.startsWith("\r\n", a + 6)) 2 else 1)
            val b = s.indexOf("endstream", bodyStart).takeIf { it >= 0 } ?: break
            val raw = pdf.copyOfRange(bodyStart, b)
            val inf = Inflater()
            inf.setInput(raw)
            val bo = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            try {
                while (!inf.finished()) {
                    val n = inf.inflate(buf)
                    if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break
                    bo.write(buf, 0, n)
                }
                sb.append(String(bo.toByteArray(), Charsets.ISO_8859_1))
            } catch (_: Exception) {
                sb.append(String(raw, Charsets.ISO_8859_1))
            } finally {
                inf.end()
            }
            sb.append("\n--\n")
            i = b + 9
        }
        return sb.toString()
    }

    @Test
    fun reportWhatPdfDocumentEmitsForTransparentText() {
        val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        for (alpha in listOf(255, 1, 0)) {
            val f = File(dir, "spike-alpha-$alpha.pdf")
            val bytes = build(alpha, f)
            val text = streamsAsText(bytes)
            val ops = Regex("""\b(Tj|TJ|Tr|Tf)\b""").findAll(text).map { it.value }.groupingBy { it }.eachCount()
            println("SPIKE alpha=$alpha bytes=${bytes.size} textOperators=$ops hasToUnicode=${String(bytes, Charsets.ISO_8859_1).contains("/ToUnicode")} file=${f.absolutePath}")
        }
    }
}
