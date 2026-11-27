// :ocr/src/main/kotlin/app/ebook/ocr/pdf/PdfRendererPreVTextProbe.kt
// API 31-34 with S Extensions >= 13 only. Do not construct except behind the factory's lint-visible version check.

package app.ebook.ocr.pdf

import android.graphics.pdf.PdfRendererPreV
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.annotation.RequiresExtension
import java.io.IOException

@RequiresExtension(extension = Build.VERSION_CODES.S, version = 13)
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

    override fun close() {
        // Close PdfRendererPreV directly: an implicit cast to AutoCloseable is API 35 (lint NewApi).
        try {
            renderer.close()
        } finally {
            closeQuietly(null, fd, closeFd)
        }
    }

    companion object {
        @RequiresExtension(extension = Build.VERSION_CODES.S, version = 13)
        fun open(fd: ParcelFileDescriptor, closeFd: Boolean): PdfRendererPreVTextProbe =
            try {
                PdfRendererPreVTextProbe(PdfRendererPreV(fd), fd, closeFd)
            } catch (e: Exception) {
                if (closeFd) runCatching { fd.close() }
                throw if (e is IOException) e else IOException("PdfRendererPreV failed to open the PDF", e)
            }
    }
}
