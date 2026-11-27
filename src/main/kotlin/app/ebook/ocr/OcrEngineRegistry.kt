// :ocr/src/main/kotlin/app/ebook/ocr/OcrEngineRegistry.kt
//
// Engine registry and selection. Replaces the draft's OcrEngineRouter. Wiring (Hilt multibinding) lives in :app.

package app.ebook.ocr

import kotlinx.coroutines.CancellationException

/**
 * Holds engines in priority order (default first) and picks / falls back per request.
 *
 * Fallback policy:
 *  1. Order = [preferredId] first (user setting), then registration order.
 *  2. An engine is skipped when canServe() is false (language/model/Play services).
 *  3. [OcrException.EngineFailure], [OcrException.ModelMissing] and [OcrException.UnsupportedLanguage] move on to the next
 *     engine. [OcrException.OutOfMemory] and coroutine cancellation propagate immediately (retrying elsewhere would not help).
 *  4. If [acceptable] rejects a result, the next engine is tried; if none is acceptable, the best rejected result is
 *     returned (best = highest meanConfidence * text length). Confidence values are NOT calibrated across engines, so
 *     this tie-break is a heuristic. The gate itself should use corpus-calibrated thresholds (CORPUS.md).
 */
class OcrEngineRegistry(engines: List<OcrEngine>) {
    private val ordered: List<OcrEngine> = engines.toList()

    init {
        require(ordered.isNotEmpty()) { "no OCR engines registered" }
        require(ordered.map { it.id }.toSet().size == ordered.size) { "duplicate OCR engine ids: ${ordered.map { it.id }}" }
    }

    val engines: List<OcrEngine> get() = ordered

    fun byId(id: String): OcrEngine? = ordered.firstOrNull { it.id == id }

    private fun candidates(preferredId: String?): List<OcrEngine> {
        val preferred = preferredId?.let(::byId) ?: return ordered
        return listOf(preferred) + ordered.filter { it !== preferred }
    }

    /** First engine (in policy order) that can serve [request], or null. */
    suspend fun pick(request: OcrRequest, preferredId: String? = null): OcrEngine? =
        candidates(preferredId).firstOrNull { it.canServe(request) }

    suspend fun recognize(
        image: OcrImage,
        request: OcrRequest,
        preferredId: String? = null,
        acceptable: (OcrPageResult) -> Boolean = { true },
    ): OcrPageResult {
        var best: OcrPageResult? = null
        var bestScore = Double.NEGATIVE_INFINITY
        var lastError: OcrException? = null
        for (engine in candidates(preferredId)) {
            if (!engine.canServe(request)) continue
            try {
                val result = engine.recognize(image, request)
                if (acceptable(result)) return result
                val score = (result.meanConfidence() ?: 0f).toDouble() * result.text.length
                if (score > bestScore) {
                    best = result
                    bestScore = score
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: OcrException.OutOfMemory) {
                throw e
            } catch (e: OcrException) {
                lastError = e
            }
        }
        return best
            ?: throw (lastError ?: OcrException.ModelMissing("no engine can serve ${request.languageHints.map { it.bcp47 }}"))
    }

    /** Releases every engine's native resources (call when the OCR queue goes idle). */
    fun closeAll() {
        ordered.forEach { it.close() }
    }
}

/**
 * User/app configurable engine policy.
 *
 * The **shipped default** (product decision 2026-11-27) is [EVIDENCE_ORDER] (Tesseract first) plus the page-level
 * rules in [OcrPageRouter]: ML Kit is a single-column fast path only, with a Tesseract fallback when confidence is
 * low or the resolver later finds columns; multi-column pages always go to Tesseract.
 *
 * [order] is the fallback chain (highest priority first). Ids not installed are skipped; installed engines not listed
 * are appended in their registration order. [preSplit] maps engine id to the image-level column pre-split mode; engines
 * without an entry use [defaultPreSplit].
 */
data class OcrEnginePolicy(
    val order: List<String> = EVIDENCE_ORDER,
    val preSplit: Map<String, app.ebook.ocr.layout.PreSplitMode> = DEFAULT_PRE_SPLIT,
    val defaultPreSplit: app.ebook.ocr.layout.PreSplitMode = app.ebook.ocr.layout.PreSplitMode.WHEN_ENGINE_LACKS_ORDER,
    /** When true (shipped default), single-column pages try ML Kit first. */
    val mlKitFastPathOnSingleColumn: Boolean = true,
    /**
     * ML Kit mean-confidence gate for the fast path. Starting value, equal to [app.ebook.ocr.layout.AssemblerParams.reviewMeanConfidence];
     * UNVERIFIED, to be calibrated on a Samsung Galaxy S22 with the corpus. A null mean is not treated as low
     * (see [OcrPageRouter.shouldFallbackFromMlKit]).
     */
    val mlKitMinMeanConfidence: Float = 0.80f,
    val tesseractId: String = "tesseract4android",
    val mlKitId: String = "mlkit-v2",
) {
    companion object {
        /** Historical product-spec order (ML Kit first). Selectable, not the shipped default. */
        val SPEC_ORDER = listOf("mlkit-v2", "tesseract4android", "ppocrv5-onnx")

        /** Alias kept so older mentions of DEFAULT_ORDER still compile. Equals [SPEC_ORDER], not the shipped default. */
        val DEFAULT_ORDER = SPEC_ORDER

        /** Benchmark evidence order (REPORT.md section 7) and the shipped fallback chain: Tesseract first. */
        val EVIDENCE_ORDER = listOf("tesseract4android", "mlkit-v2", "ppocrv5-onnx")

        /**
         * PP-OCR: ALWAYS (benchmark: 74-77 % CER without, 1.3-1.6 % with the pre-split). Tesseract: NEVER (kept column order
         * on all three two-column pages). ML Kit is not used on pages the column detector marked multi-column, so its
         * pre-split mode only matters if a caller bypasses [OcrPageRouter].
         */
        val DEFAULT_PRE_SPLIT = mapOf(
            "ppocrv5-onnx" to app.ebook.ocr.layout.PreSplitMode.ALWAYS,
            "tesseract4android" to app.ebook.ocr.layout.PreSplitMode.NEVER,
        )

        /** Shipped policy: evidence order, ML Kit fast path on single-column pages, Tesseract mandatory on multi-column. */
        val SHIPPED = OcrEnginePolicy()

        /** `play` flavor policy (ML Kit present under the GPLv3 section 7 additional permission). Same as [SHIPPED]. */
        val PLAY = SHIPPED

        /**
         * `free` flavor policy (F-Droid; no Google SDKs). Tesseract is the full path for every page; PP-OCR stays an
         * optional fallback if it is ever installed. No ML Kit id in the order and the fast path is off, so
         * single-column pages go straight to Tesseract.
         */
        val FREE = OcrEnginePolicy(order = listOf("tesseract4android", "ppocrv5-onnx"), mlKitFastPathOnSingleColumn = false)

        fun forFlavor(flavor: DistributionFlavor): OcrEnginePolicy = when (flavor) {
            DistributionFlavor.PLAY -> PLAY
            DistributionFlavor.FREE -> FREE
        }
    }

    fun preSplitFor(engineId: String): app.ebook.ocr.layout.PreSplitMode = preSplit[engineId] ?: defaultPreSplit

    /** Registry with engines sorted by this policy. */
    fun registryOf(installed: List<OcrEngine>): OcrEngineRegistry {
        val rank = order.withIndex().associate { (i, id) -> id to i }
        return OcrEngineRegistry(installed.sortedBy { rank[it.id] ?: Int.MAX_VALUE }) // sortedBy is stable
    }
}

/**
 * Distribution flavor (Gradle product flavors `play` and `free`, dimension "distribution"). Decided by the user
 * 2026-11-27: the app ships on Google Play AND F-Droid. The flavor source sets (src/play, src/free) each provide
 * `app.ebook.ocr.flavor.FlavorOcr`, which names its flavor and builds the installed engine list.
 */
enum class DistributionFlavor { PLAY, FREE }

/**
 * Runtime guard against a mis-wired `free` build: refuses engines that need Google Play services or that are not under
 * a free licence. The Gradle-level check is scripts/check-free-classpath.sh; this is the belt to that braces.
 */
object FlavorEngineGuard {
    /** SPDX ids (or LicenseRef- prefixes) that may not appear in the `free` flavor. */
    private val NON_FREE_LICENSE_PREFIXES = listOf("LicenseRef-Google", "LicenseRef-Proprietary")

    fun violations(flavor: DistributionFlavor, engines: List<OcrEngine>): List<String> {
        if (flavor != DistributionFlavor.FREE) return emptyList()
        return engines.mapNotNull { e ->
            val c = e.capabilities
            when {
                c.needsGooglePlayServices -> "${e.id}: needs Google Play services"
                NON_FREE_LICENSE_PREFIXES.any { c.licenseSpdx.startsWith(it) } -> "${e.id}: non-free licence ${c.licenseSpdx}"
                e.id == OcrEnginePolicy.FREE.mlKitId -> "${e.id}: ML Kit is play-only"
                else -> null
            }
        }
    }

    /** Builds the flavor's registry, failing fast on a violation. */
    fun registryFor(flavor: DistributionFlavor, installed: List<OcrEngine>): OcrEngineRegistry {
        val bad = violations(flavor, installed)
        check(bad.isEmpty()) { "engines not allowed in the $flavor flavor: $bad" }
        return OcrEnginePolicy.forFlavor(flavor).registryOf(installed)
    }
}
