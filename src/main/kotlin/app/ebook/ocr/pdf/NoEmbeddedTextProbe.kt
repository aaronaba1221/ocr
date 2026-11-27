// :ocr/src/main/kotlin/app/ebook/ocr/pdf/NoEmbeddedTextProbe.kt
//
// Used when this artifact has no embedded-text backend (the `free` flavor on API 26-30, and on API 31-34
// without S Extensions 13). Opens the file with platform PdfRenderer (API 21+, no text API) so pageCount and
// page size are known; every sample is empty text. TextLayerAssessor then returns NONE and PdfTextLayerGate
// OCRs the page. Play never selects this: it uses PdfiumTextProbe on the same API range.

package app.ebook.ocr.pdf

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import java.io.IOException

class NoEmbeddedTextProbe internal constructor(
    private val renderer: PdfRenderer,
    private val fd: ParcelFileDescriptor?,
    private val closeFd: Boolean,
) : PdfTextProbe {
    override val pageCount: Int = renderer.pageCount

    override suspend fun sample(pageIndex: Int): PdfPageTextSample {
        renderer.openPage(pageIndex).use { page ->
            return PdfPageTextMapper.sample(
                pageIndex,
                page.width.toFloat(),
                page.height.toFloat(),
                emptyList(),
            )
        }
    }

    override fun close() = closeQuietly(renderer, fd, closeFd)

    companion object {
        fun open(fd: ParcelFileDescriptor, closeFd: Boolean): NoEmbeddedTextProbe =
            try {
                NoEmbeddedTextProbe(PdfRenderer(fd), fd, closeFd)
            } catch (e: Exception) {
                if (closeFd) runCatching { fd.close() }
                throw if (e is IOException) e else IOException("PdfRenderer failed to open the PDF (no embedded-text backend)", e)
            }
    }
}
