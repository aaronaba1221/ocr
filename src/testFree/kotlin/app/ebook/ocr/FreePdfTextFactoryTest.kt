// :ocr/src/testFree — factory chain in the free artifact (no Pdfium).
package app.ebook.ocr

import app.ebook.ocr.pdf.PdfTextApi
import app.ebook.ocr.pdf.PdfTextProbeFactory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import java.io.File
import java.util.zip.ZipFile

class FreePdfTextFactoryTest {
    @Test
    fun factoryUsesPlatformTextApisThenNoneNotPdfium() {
        assertEquals(PdfTextApi.Kind.PDF_RENDERER, PdfTextProbeFactory.kind(35, 0))
        assertEquals(PdfTextApi.Kind.PDF_RENDERER, PdfTextProbeFactory.kind(36, 0))
        assertEquals(PdfTextApi.Kind.PDF_RENDERER_PREV, PdfTextProbeFactory.kind(34, 13))
        assertEquals(PdfTextApi.Kind.PDF_RENDERER_PREV, PdfTextProbeFactory.kind(31, 20))
        assertEquals(PdfTextApi.Kind.NONE, PdfTextProbeFactory.kind(34, 12), "S ext 12 is not enough; free has no Pdfium")
        assertEquals(PdfTextApi.Kind.NONE, PdfTextProbeFactory.kind(31, 0))
        assertEquals(PdfTextApi.Kind.NONE, PdfTextProbeFactory.kind(30, 13), "API 30 has no S extensions")
        assertEquals(PdfTextApi.Kind.NONE, PdfTextProbeFactory.kind(26, 0))
        // availability() is flavor-agnostic and still names PDFIUM as the platform fallback
        assertEquals(PdfTextApi.Kind.PDFIUM, PdfTextApi.availability(26, 0))
    }

    @Test
    fun freeClasspathHasNoPdfium() {
        for (cls in listOf(
            "io.legere.pdfiumandroid.PdfiumCore",
            "io.legere.pdfiumandroid.PdfDocument",
            "app.ebook.ocr.pdf.PdfiumTextProbe",
            "app.ebook.ocr.pdf.PdfiumText",
        )) {
            assertThrows(ClassNotFoundException::class.java, { Class.forName(cls) }, "$cls must not be loadable in free")
        }
        Class.forName("app.ebook.ocr.pdf.NoEmbeddedTextProbe")
        Class.forName("app.ebook.ocr.pdf.PdfTextProbeFactory")

        val forbiddenPrefixes = listOf("io/legere/")
        val forbiddenSo = Regex("""(^|/)(lib)?pdfium[^/]*\.so$""", RegexOption.IGNORE_CASE)
        val entries = (System.getProperty("java.class.path") ?: "").split(File.pathSeparator).map(::File)
        val offenders = mutableListOf<String>()
        for (f in entries) {
            if (f.isFile && (f.name.contains("pdfium", ignoreCase = true) || f.name.contains("legere", ignoreCase = true))) {
                offenders += f.path
                continue
            }
            if (f.isFile && (f.name.endsWith(".jar") || f.name.endsWith(".aar"))) {
                ZipFile(f).use { z ->
                    if (z.entries().asSequence().any { e ->
                            forbiddenPrefixes.any { e.name.startsWith(it) } || forbiddenSo.containsMatchIn(e.name)
                        }
                    ) offenders += f.path
                }
            }
            if (f.isDirectory) {
                if (File(f, "io/legere").exists() || File(f, "app/ebook/ocr/pdf/PdfiumTextProbe.class").exists()) {
                    offenders += f.path
                }
            }
        }
        assertFalse(offenders.isNotEmpty(), "Pdfium / io.legere on the free classpath: $offenders")
    }
}
