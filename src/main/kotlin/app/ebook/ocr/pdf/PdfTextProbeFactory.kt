// :ocr/src/main/kotlin/app/ebook/ocr/pdf/PdfTextProbeFactory.kt
//
// Opens a PdfTextProbe for a PDF file descriptor. Version check first; each implementation lives in its own
// file so a device on API 26 does not have to resolve PdfRendererPreV unless that branch runs.
//
// Flavor: play falls back to PdfiumTextProbe (PdfTextFlavorBackend.hasPdfium). free has no Pdfium; kind() is
// NONE on that range and open() returns NoEmbeddedTextProbe (empty text -> OCR). Public signatures are unchanged.
//
// Not executed on this box (needs a real Android runtime and a PDF). Compile-checked against android-all (API 35
// surface, including PdfRendererPreV and PdfPageTextContent).

package app.ebook.ocr.pdf

import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.ext.SdkExtensions
import java.io.IOException

object PdfTextProbeFactory {
    fun sExtensionVersion(sdkInt: Int = Build.VERSION.SDK_INT): Int {
        if (sdkInt < PdfTextApi.S_EXTENSION_MIN_SDK) return 0
        return try {
            SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S)
        } catch (_: Throwable) {
            0
        }
    }

    /**
     * Backend this artifact will open on this device (or the given [sdkInt] / [sExtensionVersion]).
     * In `free`, this is [PdfTextApi.Kind.NONE] where [PdfTextApi.availability] would be [PdfTextApi.Kind.PDFIUM].
     */
    fun kind(sdkInt: Int = Build.VERSION.SDK_INT, sExtensionVersion: Int = sExtensionVersion(sdkInt)): PdfTextApi.Kind =
        PdfTextApi.resolved(sdkInt, sExtensionVersion, PdfTextFlavorBackend.hasPdfium)

    /**
     * Opens a probe. The probe owns [fd] and closes it when closed, unless [closeFd] is false.
     * Throws [IOException] if the chosen backend cannot open the file; the caller then OCRs every page
     * ([PdfTextLayerGate.ocrAll]).
     */
    fun open(fd: ParcelFileDescriptor, closeFd: Boolean = true): PdfTextProbe = when (kind()) {
        PdfTextApi.Kind.PDF_RENDERER -> PdfRendererTextProbe.open(fd, closeFd)
        PdfTextApi.Kind.PDF_RENDERER_PREV -> PdfRendererPreVTextProbe.open(fd, closeFd)
        PdfTextApi.Kind.PDFIUM -> PdfTextFlavorBackend.openPdfium(fd, closeFd)
        PdfTextApi.Kind.NONE -> NoEmbeddedTextProbe.open(fd, closeFd)
    }
}

/** Shared close helper: renderer first, then the fd if we own it. */
internal fun closeQuietly(first: AutoCloseable?, fd: ParcelFileDescriptor?, closeFd: Boolean) {
    try {
        first?.close()
    } finally {
        if (closeFd) {
            try {
                fd?.close()
            } catch (_: Exception) {
            }
        }
    }
}
