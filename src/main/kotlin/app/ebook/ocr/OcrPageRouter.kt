// :ocr/src/main/kotlin/app/ebook/ocr/OcrPageRouter.kt
//
// Shipped engine routing (product decision 2026-11-27, relayed from the user via Jojo):
//
//   * Default policy order is EVIDENCE_ORDER: Tesseract4Android first, then ML Kit, then PP-OCR.
//   * Multi-column pages (ColumnPreSplitter produced a left+right crop, or, after a fast-path ML Kit pass,
//     ReadingOrderResolver reports columnCount >= 2) ALWAYS go to Tesseract. ML Kit is never the engine of
//     record for a page that has been marked multi-column.
//   * Single-column pages (the splitter returned a single WHOLE_PAGE crop) may use ML Kit as a FAST PATH.
//     If ML Kit cannot serve, fails, or the result is low-confidence / needsReview, the page falls back to
//     Tesseract. A null mean confidence is NOT treated as low (ML Kit may omit scores); needsReview still
//     fires on an empty page.
//
// The p06-class miss of ColumnPreSplitter (a dense two-column page returned as WHOLE_PAGE) is why the
// post-OCR columnCount check exists: if ML Kit's lines are separable, the resolver catches it and we re-run
// Tesseract. If the boxes span the gutter, columnCount stays 1 and the page may remain on ML Kit — a documented
// residual risk, same family as DESIGN.md 2.4.
//
// This class is pure routing (FakeEngine-tested on the JVM). It does not decode bitmaps; the caller runs
// ColumnPreSplitter / PreSplitRecognizer.plan and passes [PageColumnClass].

package app.ebook.ocr

import app.ebook.ocr.layout.CropKind
import app.ebook.ocr.layout.PageAssembler
import app.ebook.ocr.layout.PageCrop
import kotlinx.coroutines.CancellationException

/** Public device specifications of the reference phone. Not OCR measurements. See [ReferenceDevice]. */
object ReferenceDevice {
    /** Official reference unit for timing, memory-budget and threshold calibration. */
    const val NAME = "Samsung Galaxy S22"

    /** Typical SKU RAM (public spec). The app process does not get this much; measure on the unit. */
    const val RAM_GB = 8

    /**
     * Regional SKUs are Qualcomm Snapdragon 8 Gen 1 or Samsung Exynos 2200 (both octa-core). Do not assume
     * which one a given test unit has; the instrumented harness must log Build.MODEL and Build.HARDWARE / BOARD / SOC.
     */
    const val CPU_NOTE = "Snapdragon 8 Gen 1 or Exynos 2200 (regional SKU)"

    /**
     * Starting values for [OcrRequest], **not** measurements (no S22 OCR run exists yet).
     *  * [OcrRequest.maxThreads] = null: engine default. Prefer the single-thread Tesseract4Android artifact
     *    over the OpenMP variant until a thermal / throughput test on an S22 decides otherwise.
     *  * Long-side cap stays the engine heuristic (ML Kit: 3300 px, ~300 DPI Letter); it is a memory guard,
     *    not an S22 budget.
     * Do not quote the Xeon single-thread seconds from /workspace/ocr-bench as phone estimates.
     */
    fun defaultRequest(): OcrRequest = OcrRequest(maxThreads = null, maxLongSidePx = null)
}

enum class PageColumnClass { SINGLE, MULTI }

enum class RouteReason {
    /** Column detector marked the page multi-column; Tesseract is mandatory. */
    MULTI_COLUMN_ALWAYS_TESSERACT,

    /** Single-column fast path: ML Kit result accepted. */
    SINGLE_COLUMN_MLKIT_FAST_PATH,

    /** ML Kit cannot serve this request (script, model, Play services); Tesseract used directly. */
    MLKIT_UNAVAILABLE,

    /** Fast-path confidence / needsReview gate failed; Tesseract used. */
    MLKIT_LOW_CONFIDENCE,

    /** Fast-path ML Kit lines resolved as two or more columns; Tesseract used. */
    MLKIT_RESOLVED_AS_MULTI_COLUMN,

    /** Fast path threw a recoverable [OcrException]; Tesseract used. */
    MLKIT_FAILED,

    /** Tesseract could not serve / failed; next engine in the policy (last resort, including ML Kit). */
    FALLBACK_AFTER_TESSERACT,

    /** No special rule applied; first engine in the policy order that can serve. */
    POLICY_ORDER,

    /**
     * No fast-path engine is installed (the `free` flavor has no ML Kit): Tesseract is the full path for this
     * single-column page. Distinct from [MLKIT_UNAVAILABLE] (installed but cannot serve, or fast path switched off).
     */
    TESSERACT_FULL_PATH,
}

data class RoutingDecision(
    val engineId: String,
    val reason: RouteReason,
    val columnClass: PageColumnClass,
)

data class RoutedPageResult(
    val result: OcrPageResult,
    val page: OcrPage,
    val decision: RoutingDecision,
    /** The rejected ML Kit result, when a fallback ran. */
    val rejectedFastPath: OcrPageResult? = null,
)

object PageColumnClassifier {
    fun of(crops: List<PageCrop>): PageColumnClass {
        val body = crops.count { it.kind == CropKind.LEFT_COLUMN || it.kind == CropKind.RIGHT_COLUMN || it.kind == CropKind.WHOLE_PAGE }
        // A header band plus one WHOLE_PAGE is still one column. Left+right (with or without a header) is multi.
        val columns = crops.count { it.kind == CropKind.LEFT_COLUMN || it.kind == CropKind.RIGHT_COLUMN }
        return if (columns >= 2 || (columns == 1 && body >= 2)) PageColumnClass.MULTI else PageColumnClass.SINGLE
    }

    fun of(columnCount: Int): PageColumnClass =
        if (columnCount >= 2) PageColumnClass.MULTI else PageColumnClass.SINGLE
}

/**
 * Page-level engine router that implements the shipped policy. See the file header.
 *
 * [recognize] is the entry the WorkManager worker should call after classifying the page image.
 */
class OcrPageRouter(
    private val registry: OcrEngineRegistry,
    private val policy: OcrEnginePolicy = OcrEnginePolicy(),
    private val assembler: PageAssembler = PageAssembler(),
) {
    val tesseractId: String get() = policy.tesseractId
    val mlKitId: String get() = policy.mlKitId

    /**
     * Pure first-choice (no I/O): which engine to try first, and why. Used by the tests and by a settings preview.
     * [mlKitCanServe] / [tesseractCanServe] are the current [OcrEngine.canServe] answers.
     */
    fun firstChoice(
        columnClass: PageColumnClass,
        mlKitCanServe: Boolean,
        tesseractCanServe: Boolean,
    ): RoutingDecision {
        if (columnClass == PageColumnClass.MULTI) {
            return if (tesseractCanServe) {
                RoutingDecision(tesseractId, RouteReason.MULTI_COLUMN_ALWAYS_TESSERACT, columnClass)
            } else {
                // Prefer a non-ML-Kit engine (PP-OCR with its pre-split) before using ML Kit as last resort.
                val id = policy.order.firstOrNull { it != tesseractId && it != mlKitId }
                    ?: policy.order.firstOrNull { it != tesseractId }
                    ?: tesseractId
                RoutingDecision(id, RouteReason.FALLBACK_AFTER_TESSERACT, columnClass)
            }
        }
        val mlKitInstalled = registry.byId(mlKitId) != null
        if (policy.mlKitFastPathOnSingleColumn && mlKitInstalled && mlKitCanServe) {
            return RoutingDecision(mlKitId, RouteReason.SINGLE_COLUMN_MLKIT_FAST_PATH, columnClass)
        }
        return if (tesseractCanServe) {
            RoutingDecision(tesseractId, if (mlKitInstalled) RouteReason.MLKIT_UNAVAILABLE else RouteReason.TESSERACT_FULL_PATH, columnClass)
        } else {
            val id = policy.order.firstOrNull { it != tesseractId && it != mlKitId } ?: tesseractId
            RoutingDecision(id, RouteReason.POLICY_ORDER, columnClass)
        }
    }

    /**
     * True when an ML Kit fast-path result must be discarded in favour of Tesseract.
     * Multi-column (resolver) wins over confidence: a confident but two-column ML Kit page still falls back.
     * A missing mean confidence is not "low"; [OcrPage.quality.needsReview] still catches empty pages
     * and a high low-confidence fraction when some scores are present.
     */
    fun shouldFallbackFromMlKit(page: OcrPage): Boolean {
        if (page.quality.columnCount >= 2) return true
        if (page.quality.needsReview) return true
        val min = policy.mlKitMinMeanConfidence
        val mean = page.quality.meanConfidence
        return mean != null && mean < min
    }

    suspend fun recognize(
        image: OcrImage,
        request: OcrRequest = OcrRequest(),
        columnClass: PageColumnClass,
        pageIndex: Int = 0,
    ): RoutedPageResult {
        return recognizeApplied(image, OcrLanguagePolicy.apply(request).request, columnClass, pageIndex)
    }

    private suspend fun recognizeApplied(
        image: OcrImage,
        request: OcrRequest,
        columnClass: PageColumnClass,
        pageIndex: Int,
    ): RoutedPageResult {
        if (columnClass == PageColumnClass.MULTI) {
            val (result, id, reason) = runEngines(
                preferred = listOfNotNull(registry.byId(tesseractId)) +
                    registry.engines.filter { it.id != tesseractId && it.id != mlKitId } +
                    listOfNotNull(registry.byId(mlKitId)),
                image = image,
                request = request,
                defaultReason = RouteReason.MULTI_COLUMN_ALWAYS_TESSERACT,
            )
            return routed(result, pageIndex, RoutingDecision(id, reason, columnClass))
        }

        if (policy.mlKitFastPathOnSingleColumn) {
            val mlkit = registry.byId(mlKitId)
            if (mlkit != null && mlkit.canServe(request)) {
                try {
                    val fast = mlkit.recognize(image, request)
                    val page = assembler.assemble(pageIndex, fast, engineVariant = fast.engineId)
                    val reason = when {
                        page.quality.columnCount >= 2 -> RouteReason.MLKIT_RESOLVED_AS_MULTI_COLUMN
                        shouldFallbackFromMlKit(page) -> RouteReason.MLKIT_LOW_CONFIDENCE
                        else -> null
                    }
                    if (reason == null) {
                        return RoutedPageResult(fast, page, RoutingDecision(mlKitId, RouteReason.SINGLE_COLUMN_MLKIT_FAST_PATH, columnClass))
                    }
                    val (result, id, used) = runEngines(
                        preferred = listOfNotNull(registry.byId(tesseractId)) +
                            registry.engines.filter { it.id != tesseractId && it.id != mlKitId },
                        image = image,
                        request = request,
                        defaultReason = reason,
                    )
                    return routed(result, pageIndex, RoutingDecision(id, used, columnClass), rejected = fast)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: OcrException.OutOfMemory) {
                    throw e
                } catch (_: OcrException) {
                    val (result, id, used) = runEngines(
                        preferred = listOfNotNull(registry.byId(tesseractId)) +
                            registry.engines.filter { it.id != tesseractId && it.id != mlKitId },
                        image = image,
                        request = request,
                        defaultReason = RouteReason.MLKIT_FAILED,
                    )
                    return routed(result, pageIndex, RoutingDecision(id, used, columnClass))
                }
            }
        }

        val (result, id, reason) = runEngines(
            preferred = listOfNotNull(registry.byId(tesseractId)) +
                registry.engines.filter { it.id != tesseractId },
            image = image,
            request = request,
            defaultReason = if (registry.byId(mlKitId) == null) RouteReason.TESSERACT_FULL_PATH else RouteReason.MLKIT_UNAVAILABLE,
        )
        return routed(result, pageIndex, RoutingDecision(id, reason, columnClass))
    }

    private fun routed(result: OcrPageResult, pageIndex: Int, decision: RoutingDecision, rejected: OcrPageResult? = null) =
        RoutedPageResult(result, assembler.assemble(pageIndex, result, engineVariant = result.engineId), decision, rejected)

    /**
     * Tries [preferred] in order (skipping those that cannot serve). The first successful recognition wins.
     * [OcrException.OutOfMemory] and cancellation propagate; other [OcrException]s move on.
     */
    private suspend fun runEngines(
        preferred: List<OcrEngine>,
        image: OcrImage,
        request: OcrRequest,
        defaultReason: RouteReason,
    ): Triple<OcrPageResult, String, RouteReason> {
        var lastError: OcrException? = null
        for (engine in preferred.distinctBy { it.id }) {
            if (!engine.canServe(request)) continue
            try {
                val result = engine.recognize(image, request)
                val reason = when {
                    // Checked first: a non-Tesseract engine on a multi-column page is always a fallback, even when
                    // Tesseract was skipped by canServe() (e.g. `free` flavor with tessdata missing, PP-OCR installed).
                    defaultReason == RouteReason.MULTI_COLUMN_ALWAYS_TESSERACT && engine.id != tesseractId ->
                        RouteReason.FALLBACK_AFTER_TESSERACT
                    else -> defaultReason
                }
                return Triple(result, engine.id, reason)
            } catch (e: CancellationException) {
                throw e
            } catch (e: OcrException.OutOfMemory) {
                throw e
            } catch (e: OcrException) {
                lastError = e
            }
        }
        throw lastError ?: OcrException.ModelMissing("no engine can serve ${request.languageHints.map { it.bcp47 }}")
    }
}
