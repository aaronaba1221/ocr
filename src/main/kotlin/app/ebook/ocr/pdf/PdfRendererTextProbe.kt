// :ocr/src/main/kotlin/app/ebook/ocr/pdf/PdfRendererTextProbe.kt
// API 35+ only. Do not construct except behind PdfTextProbeFactory's lint-visible version check.

package app.ebook.ocr.pdf

import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.annotation.RequiresApi
import androidx.annotation.RequiresExtension
import java.io.IOException

@RequiresApi(35)
@RequiresExtension(extension = Build.VERSION_CODES.S, version = 13)
class PdfRendererTextProbe internal constructor(
    private val renderer: PdfRenderer,
    private val fd: ParcelFileDescriptor?,
    private val closeFd: Boolean,
) : PdfTextProbe {
    override val pageCount: Int = renderer.pageCount

    override suspend fun sample(pageIndex: Int): PdfPageTextSample {
        renderer.openPage(pageIndex).use { page ->
            val fragments = page.textContents.map { it.text }
            // getImageContents() has no bounds in the current SDK (alt text only): imageCoverage stays null.
            return PdfPageTextMapper.sample(pageIndex, page.width.toFloat(), page.height.toFloat(), fragments)
        }
    }

    override fun close() = closeQuietly(renderer, fd, closeFd)

    companion object {
        @RequiresApi(35)
        @RequiresExtension(extension = Build.VERSION_CODES.S, version = 13)
        fun open(fd: ParcelFileDescriptor, closeFd: Boolean): PdfRendererTextProbe =
            try {
                PdfRendererTextProbe(PdfRenderer(fd), fd, closeFd)
            } catch (e: Exception) {
                if (closeFd) runCatching { fd.close() }
                throw if (e is IOException) e else IOException("PdfRenderer failed to open the PDF", e)
            }
    }
}
