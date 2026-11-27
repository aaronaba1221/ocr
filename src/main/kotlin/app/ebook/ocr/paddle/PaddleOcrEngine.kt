// :ocr/src/main/kotlin/app/ebook/ocr/paddle/PaddleOcrEngine.kt
//
// STUB. Fallback engine #2: PaddleOCR PP-OCRv5 models run with ONNX Runtime for Android
// (com.microsoft.onnxruntime:onnxruntime-android, MIT per its POM; Maven Central release 1.32.0 on 2026-11-13).
// PaddleOCR code is Apache-2.0 (GitHub licence API, 2026-11-27); the PP-OCRv5 mobile det/rec models on Hugging Face
// declare apache-2.0 in their model cards (read from the benchmark task's saved cards, last modified 2025-07/2025-10).
// ONNX conversions used by the benchmark come from RapidOCR 3.10.0 (rapid_MODEL_LICENSES.md fetch FAILED there, so the
// licence of the converted files is UNVERIFIED: re-check before shipping them).
//
// Why it is a fallback and not the default (from /workspace/ocr-bench/results/RESULTS.md, 12 pages, desktop, single thread):
//   * quality on single-column pages is on par or better (p01 CER 0.4% vs Tesseract 2.0-2.2%; Latin/Italian pages better),
//   * but it has NO layout: lines only. Raw line order interleaves two-column pages (CER 74-77% on p04-p06 with bag-of-words
//     F1 still 94%): ReadingOrderResolver is mandatory with this engine,
//   * 3-4x slower than tessdata_fast on desktop (mean 7.5 s vs 2.1 s per page); no Android timings exist yet.
//
// Mapping: det -> line polygons (OcrQuad + AABB), rec -> text + score. words = emptyList() (PageAssembler synthesizes
// proportional words), wordConfidence = false, blockStructure = false (one RawBlock per line group from the detector).
// Cancellation: OrtSession.RunOptions.setTerminate(true) from invokeOnCancellation.
// Models are downloaded by a WorkManager job (resumable, checksum-verified), never bundled in the APK by default.

package app.ebook.ocr.paddle

import app.ebook.ocr.OcrCapabilities
import app.ebook.ocr.OcrEngine
import app.ebook.ocr.OcrException
import app.ebook.ocr.OcrImage
import app.ebook.ocr.OcrLanguage
import app.ebook.ocr.OcrPageResult
import app.ebook.ocr.OcrProgress
import app.ebook.ocr.OcrRequest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import java.io.File

class PaddleOcrEngine(
    /** Folder with det.onnx, rec_<script>.onnx and the character dictionary for each installed recognizer. */
    private val modelDir: File,
) : OcrEngine {
    override val id: String = "ppocrv5-onnx"
    override val displayName: String = "PaddleOCR PP-OCRv5 (ONNX)"

    override val capabilities: OcrCapabilities = OcrCapabilities(
        wordLevel = false,
        wordConfidence = false,
        lineConfidence = true,
        blockStructure = false,
        readingOrder = false,
        rotatedQuads = true,
        orientationDetection = false,
        fullyOffline = true,
        needsGooglePlayServices = false,
        supportedLanguages = emptySet(), // computed from installed recognizer models once implemented
        licenseSpdx = "Apache-2.0",
    )

    override suspend fun canServe(request: OcrRequest): Boolean = File(modelDir, "det.onnx").isFile && request.languageHints.isEmpty()

    override fun prepare(languages: List<OcrLanguage>): Flow<OcrProgress> = emptyFlow() // model download job: TODO

    override suspend fun recognize(image: OcrImage, request: OcrRequest): OcrPageResult =
        throw OcrException.EngineFailure("PaddleOcrEngine is a stub in this slice; see the file header for the mapping")

    override fun close() = Unit
}
