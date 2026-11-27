// :ocr/src/free — no Pdfium; the factory uses NoEmbeddedTextProbe when the platform text API is absent.
package app.ebook.ocr.pdf

import android.os.ParcelFileDescriptor

internal object PdfTextFlavorBackend {
    const val hasPdfium: Boolean = false

    fun openPdfium(fd: ParcelFileDescriptor, closeFd: Boolean): PdfTextProbe =
        throw UnsupportedOperationException("Pdfium is not shipped in the free flavor")
}
