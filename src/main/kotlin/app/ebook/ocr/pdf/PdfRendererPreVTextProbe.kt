// :ocr/src/main/kotlin/app/ebook/ocr/pdf/PdfRendererPreVTextProbe.kt
// API 31-34 with S Extensions >= 13 only. Do not construct except behind the factory version check.

package app.ebook.ocr.pdf

import android.graphics.pdf.PdfRendererPreV
import android.os.ParcelFileDescriptor
import java.io.IOException

class PdfRendererPreVTextProbe internal constructor(
    private val renderer: PdfRendererPreV,
    private val fd: ParcelFileDescriptor?,
    private val closeFd: Boolean,
) : PdfTextProbe {
    override val pageCount: Int = renderer.pageCount

    override suspend fun sample(pageIndex: Int): PdfPageTextSample {
        renderer.openPage(pageIndex).use { page ->
            val fragments = page.textContents.map { it.text }
            return PdfPageTextMapper.sample(pageIndex, page.width.toFloat(), page.height.toFloat(), fragments)
        }
    }

    override fun close() = closeQuietly(renderer, fd, closeFd)

    companion object {
        fun open(fd: ParcelFileDescriptor, closeFd: Boolean): PdfRendererPreVTextProbe =
            try {
                PdfRendererPreVTextProbe(PdfRendererPreV(fd), fd, closeFd)
            } catch (e: Exception) {
                if (closeFd) runCatching { fd.close() }
                throw if (e is IOException) e else IOException("PdfRendererPreV failed to open the PDF", e)
            }
    }
}
