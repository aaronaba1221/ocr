// :ocr/src/play — Pdfium is the fallback text probe in the play artifact only.
package app.ebook.ocr.pdf

import android.os.ParcelFileDescriptor

internal object PdfTextFlavorBackend {
    const val hasPdfium: Boolean = true

    fun openPdfium(fd: ParcelFileDescriptor, closeFd: Boolean): PdfTextProbe =
        PdfiumTextProbe.open(fd, closeFd)
}
