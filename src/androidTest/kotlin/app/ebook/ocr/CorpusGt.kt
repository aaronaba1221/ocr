// UNCOMPILED against a real device build; compile-checked only with kotlinc against android-all + androidx.test monitor jars.
package app.ebook.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** gt.json schema, see CORPUS.md section 4. */
@Serializable
data class GtParagraph(val id: String, val role: String = "BODY", val text: String)

@Serializable
data class GtPage(
    val id: String,
    val category: String,
    val language: String = "en",
    val columns: Int = 1,
    /** false for seeded skeletons (corpus-tools/seed_from_bench.py): roles and paragraph breaks not yet human-checked. */
    val reviewed: Boolean = false,
    /** Reading order = list order. Roles use the BlockRole names; speakable roles are HEADING, BODY, CAPTION. */
    val paragraphs: List<GtParagraph>,
) {
    val speakable: List<GtParagraph> get() = paragraphs.filter { it.role in setOf("HEADING", "BODY", "CAPTION") }
}

@Serializable
data class CategoryThreshold(
    val maxCerLenient: Double,
    val maxWerLenient: Double,
    val minReadingOrder: Double,
    val minParagraphF1: Double,
)

@Serializable
data class Thresholds(val status: String, val perCategory: Map<String, CategoryThreshold>)

object CorpusAssets {
    private val json = Json { ignoreUnknownKeys = true }
    const val ROOT = "corpus-mini"

    /** Reads from the androidTest APK's assets (instrumentation.context), not the app under test. */
    fun ids(assetContext: Context): List<String> = assetContext.assets.list(ROOT).orEmpty().filter { it != "thresholds.json" }.sorted()
        .filter { runCatching { gt(assetContext, it).reviewed }.getOrDefault(false) }

    fun gt(assetContext: Context, id: String): GtPage =
        json.decodeFromString(GtPage.serializer(), assetContext.assets.open("$ROOT/$id/gt.json").bufferedReader().use { it.readText() })

    fun page(assetContext: Context, id: String): Bitmap =
        assetContext.assets.open("$ROOT/$id/page.jpg").use { requireNotNull(BitmapFactory.decodeStream(it)) { "cannot decode $id/page.jpg" } }

    fun thresholds(assetContext: Context): Thresholds =
        json.decodeFromString(Thresholds.serializer(), assetContext.assets.open("$ROOT/thresholds.json").bufferedReader().use { it.readText() })
}
