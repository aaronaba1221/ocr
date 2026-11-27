package app.ebook.ocr

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class OcrLanguagePolicyTest {
    @Test
    fun v1IsEnglishOnlyAndDefaultHintsAreEnglish() {
        assertTrue(OcrLanguagePolicy.V1_ENGLISH_ONLY)
        assertEquals(listOf(OcrLanguagePolicy.ENGLISH), OcrLanguagePolicy.DEFAULT_HINTS)
    }

    @Test
    fun emptyHintsBecomeEnglish() {
        val r = OcrLanguagePolicy.apply(OcrRequest())
        assertEquals(listOf(OcrLanguagePolicy.ENGLISH), r.request.languageHints)
        assertTrue(r.dropped.isEmpty())
    }

    @Test
    fun nonEnglishHintsAreDropped() {
        val r = OcrLanguagePolicy.apply(OcrRequest(languageHints = listOf(OcrLanguage("fr"), OcrLanguage("de-DE"))))
        assertEquals(listOf(OcrLanguagePolicy.ENGLISH), r.request.languageHints)
        assertEquals(listOf("fr", "de"), r.dropped.map { it.primary })
    }

    @Test
    fun englishHintIsKeptAndOthersDropped() {
        val r = OcrLanguagePolicy.apply(OcrRequest(languageHints = listOf(OcrLanguage("en-GB"), OcrLanguage("it"))))
        assertEquals(listOf("en"), r.request.languageHints.map { it.primary })
        assertEquals(listOf("it"), r.dropped.map { it.primary })
    }

    @Test
    fun policyCanBeDisabledForLaterVersions() {
        val r = OcrLanguagePolicy.apply(OcrRequest(languageHints = listOf(OcrLanguage("fr"))), englishOnly = false)
        assertEquals(listOf("fr"), r.request.languageHints.map { it.primary })
        assertTrue(r.dropped.isEmpty())
    }
}
