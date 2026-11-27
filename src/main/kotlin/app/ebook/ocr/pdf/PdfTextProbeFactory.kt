// :ocr/src/main/kotlin/app/ebook/ocr/pdf/PdfTextProbeFactory.kt
//
// Opens a PdfTextProbe for a PDF file descriptor. Version check first; each implementation lives in its own
// file so a device on API 26 does not have to resolve PdfRendererPreV unless that branch runs.
//
// Flavor: play falls back to PdfiumTextProbe (PdfTextFlavorBackend.hasPdfium). free has no Pdfium; kind() is
// NONE on that range and open() returns NoEmbeddedTextProbe (empty text -> OCR). Public signatures are unchanged.
//
// open() uses lint-visible Build.VERSION.SDK_INT / SdkExtensions checks (not just kind()) so NewApi is satisfied.
// The API-35 / S-ext-13 probe types also carry @RequiresApi / @RequiresExtension.

package app.ebook.ocr.pdf

import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.ext.SdkExtensions
import java.io.IOException

object PdfTextProbeFactory {
    fun sExtensionVersion(sdkInt: Int = Build.VERSION.SDK_INT): Int {
        if (sdkInt < PdfTextApi.S_EXTENSION_MIN_SDK) return 0
        // Lint-visible check: SdkExtensions.getExtensionVersion is API 30+. S extensions start at API 31.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return 0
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
     *
     * The API-level / extension checks below are written so lint can see them (not hidden inside [kind]).
     * They match [kind] on a real device.
     */
    fun open(fd: ParcelFileDescriptor, closeFd: Boolean = true): PdfTextProbe {
        // PdfRenderer text APIs are API 35; PdfPageTextContent.getText is also annotated as
        // S Extensions 13 (the backport). Both checks must be lint-visible.
        if (Build.VERSION.SDK_INT >= 35 &&
            SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13
        ) {
            return PdfRendererTextProbe.open(fd, closeFd)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13
        ) {
            return PdfRendererPreVTextProbe.open(fd, closeFd)
        }
        return if (PdfTextFlavorBackend.hasPdfium) {
            PdfTextFlavorBackend.openPdfium(fd, closeFd)
        } else {
            NoEmbeddedTextProbe.open(fd, closeFd)
        }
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
