// :ocr/src/main/kotlin/app/ebook/ocr/OcrLanguagePolicy.kt
//
// v1 is English-only (product decision): the cloned-voice track is English, so OCR defaults to English and other
// language hints are dropped. Flip [englishOnly] when a later version adds voices / tessdata for more languages.
// Pure Kotlin.

package app.ebook.ocr

data class RestrictedRequest(
    val request: OcrRequest,
    /** Hints the policy dropped (non-English when [OcrLanguagePolicy.englishOnly] is true). */
    val dropped: List<OcrLanguage>,
)

object OcrLanguagePolicy {
    /** v1 default. Tests and a later release can pass a copy with this set false; the shipped constant stays true. */
    const val V1_ENGLISH_ONLY: Boolean = true

    val ENGLISH: OcrLanguage = OcrLanguage("en", "Latn")

    val DEFAULT_HINTS: List<OcrLanguage> = listOf(ENGLISH)

    fun isEnglish(language: OcrLanguage): Boolean = language.primary == "en"

    fun apply(request: OcrRequest, englishOnly: Boolean = V1_ENGLISH_ONLY): RestrictedRequest {
        if (!englishOnly) {
            val hints = request.languageHints.ifEmpty { DEFAULT_HINTS }
            return RestrictedRequest(request.copy(languageHints = hints), emptyList())
        }
        val kept = request.languageHints.filter(::isEnglish)
        val dropped = request.languageHints.filterNot(::isEnglish)
        return RestrictedRequest(request.copy(languageHints = if (kept.isEmpty()) DEFAULT_HINTS else kept), dropped)
    }
}
