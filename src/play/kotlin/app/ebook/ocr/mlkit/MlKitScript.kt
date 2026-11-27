// :ocr/src/play/kotlin/app/ebook/ocr/mlkit/MlKitScript.kt  (play flavor only: ML Kit is proprietary, see LICENSES.md)
//
// ML Kit Text Recognition v2 ships one recognizer per SCRIPT, not per language. This file maps requested languages to a
// script. Pure Kotlin (testable on the JVM).
//
// Artifacts (versions in gradle/libs.versions.toml, each "checked against" a Google Maven metadata URL):
//   LATIN       com.google.mlkit:text-recognition                  (bundled)  / com.google.android.gms:play-services-mlkit-text-recognition (unbundled)
//   CHINESE     com.google.mlkit:text-recognition-chinese          / ...gms:play-services-mlkit-text-recognition-chinese
//   DEVANAGARI  com.google.mlkit:text-recognition-devanagari       / ...gms:play-services-mlkit-text-recognition-devanagari
//   JAPANESE    com.google.mlkit:text-recognition-japanese         / ...gms:play-services-mlkit-text-recognition-japanese
//   KOREAN      com.google.mlkit:text-recognition-korean           / ...gms:play-services-mlkit-text-recognition-korean
//
// The Latin language list below is a conservative heuristic of languages written in the Latin script, NOT the vendor's
// exact list (UNVERIFIED against https://developers.google.com/ml-kit/vision/text-recognition/v2/languages: the page was
// not machine-readable here). An explicit ISO 15924 script in OcrLanguage.script always wins over the list.
// Cyrillic, Greek, Arabic, Hebrew, Thai etc. have no ML Kit recognizer: canServe() is false and the registry falls back
// to Tesseract4Android or PaddleOCR.

package app.ebook.ocr.mlkit

import app.ebook.ocr.OcrLanguage

enum class MlKitScript(val variant: String) {
    LATIN("latin"),
    CHINESE("chinese"),
    DEVANAGARI("devanagari"),
    JAPANESE("japanese"),
    KOREAN("korean"),
    ;

    companion object {
        private val LATIN_LANGUAGES = setOf(
            "en", "fr", "de", "es", "it", "pt", "nl", "sv", "da", "no", "nb", "nn", "fi", "pl", "cs", "sk", "sl", "hr",
            "ro", "hu", "tr", "ca", "gl", "eu", "la", "af", "id", "ms", "vi", "et", "lv", "lt", "is", "ga", "cy", "sq",
            "sw", "tl", "fil", "eo", "lb", "mt",
        )
        private val DEVANAGARI_LANGUAGES = setOf("hi", "mr", "ne", "sa")

        private val SCRIPT_TAGS = mapOf(
            "latn" to LATIN,
            "hans" to CHINESE, "hant" to CHINESE, "hani" to CHINESE,
            "deva" to DEVANAGARI,
            "jpan" to JAPANESE, "hira" to JAPANESE, "kana" to JAPANESE,
            "kore" to KOREAN, "hang" to KOREAN,
        )

        /**
         * Parses the comma separated variant list that build.gradle.kts bakes into BuildConfig.MLKIT_SCRIPTS
         * (for example "latin,devanagari"). LATIN is always included; unknown names are ignored so a typo in
         * gradle.properties cannot crash the app (the Gradle build itself rejects unknown names).
         */
        fun parseVariants(csv: String): Set<MlKitScript> {
            val wanted = csv.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
            return entries.filter { it == LATIN || it.variant in wanted }.toSet()
        }

        fun forLanguage(language: OcrLanguage): MlKitScript? {
            language.script?.lowercase()?.let { tag -> SCRIPT_TAGS[tag]?.let { return it } }
            return when (language.primary) {
                in LATIN_LANGUAGES -> LATIN
                in DEVANAGARI_LANGUAGES -> DEVANAGARI
                "zh" -> CHINESE
                "ja" -> JAPANESE
                "ko" -> KOREAN
                else -> null
            }
        }

        /** BCP-47 primary subtags and script tags advertised for [scripts] (feeds OcrCapabilities.supportedLanguages). */
        fun advertised(scripts: Set<MlKitScript>): Set<String> = buildSet {
            if (LATIN in scripts) { addAll(LATIN_LANGUAGES); add("Latn") }
            if (DEVANAGARI in scripts) { addAll(DEVANAGARI_LANGUAGES); add("Deva") }
            if (CHINESE in scripts) { add("zh"); add("Hans"); add("Hant") }
            if (JAPANESE in scripts) { add("ja"); add("Jpan") }
            if (KOREAN in scripts) { add("ko"); add("Kore") }
        }
    }
}
