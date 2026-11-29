// :ocr/src/main/kotlin/app/ebook/ocr/pdf/PdfEmbeddedText.kt
//
// Shared cleaner for embedded PDF text in both flavors (platform PdfRenderer / PdfRendererPreV, and Pdfium in play).
// Applied by PdfPageTextMapper so every probe is consistent.

package app.ebook.ocr.pdf

/**
 * Cleans raw text extracted from a PDF content stream.
 *
 * * PDFium marks a generated line-end hyphen with U+FFFE (a Unicode non-character). Mapped to a soft hyphen
 *   (U+00AD) so [app.ebook.ocr.layout.DeHyphenator] / [app.ebook.ocr.text.SpeakableTextNormalizer] treat it like
 *   any other soft hyphen. Measured on the box with pypdfium2; whether PdfiumAndroid returns the same marker
 *   on a device is still UNVERIFIED (`docs/DEVICE_TEST_RESULTS.md` §4: the play flavor has not run).
 * * Platform [android.graphics.pdf.PdfRenderer] / PdfRendererPreV return a plain ASCII `-` plus a newline at
 *   line ends, with no U+FFFE (emulator, API 35, GPO Constitution excerpt). Conservative de-hyphenation:
 *   `-` + optional CR + LF is replaced with U+00AD only when the next character is a lowercase letter
 *   ("Presi-\\ndent" -> "Presi\\u00ADdent"; "Anglo-\\nSaxon" is left alone).
 */
object PdfEmbeddedText {
    const val PDFIUM_HYPHEN_MARKER: Char = '\uFFFE'
    const val SOFT_HYPHEN: Char = '\u00AD'

    fun clean(s: String): String {
        if (s.isEmpty()) return s
        val withMarkers = if (s.indexOf(PDFIUM_HYPHEN_MARKER) >= 0) {
            s.replace(PDFIUM_HYPHEN_MARKER, SOFT_HYPHEN)
        } else {
            s
        }
        return dehyphenateLineEnds(withMarkers)
    }

    private fun dehyphenateLineEnds(s: String): String {
        val out = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            if (s[i] == '-') {
                var j = i + 1
                if (j < s.length && s[j] == '\r') j++
                if (j < s.length && s[j] == '\n') {
                    val k = j + 1
                    if (k < s.length && s[k].isLowerCase()) {
                        out.append(SOFT_HYPHEN)
                        i = k
                        continue
                    }
                }
            }
            out.append(s[i])
            i++
        }
        return out.toString()
    }
}
