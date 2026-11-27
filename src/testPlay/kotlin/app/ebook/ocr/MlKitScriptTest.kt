// :ocr/src/testPlay/kotlin/app/ebook/ocr/MlKitScriptTest.kt -- play flavor only (MlKitScript lives in src/play).
// Moved verbatim from OcrMetricsTest when ML Kit became play-only (2026-11-27).
package app.ebook.ocr

import app.ebook.ocr.mlkit.MlKitScript
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class MlKitScriptTest {
    @Test
    fun mlKitScriptSelection() {
        assertEquals(MlKitScript.LATIN, MlKitScript.forLanguage(OcrLanguage("fr-CA")))
        assertEquals(MlKitScript.DEVANAGARI, MlKitScript.forLanguage(OcrLanguage("hi")))
        assertEquals(MlKitScript.CHINESE, MlKitScript.forLanguage(OcrLanguage("zh-Hant", "Hant")))
        assertEquals(MlKitScript.LATIN, MlKitScript.forLanguage(OcrLanguage("sr", "Latn")))
        assertNull(MlKitScript.forLanguage(OcrLanguage("ru")), "Cyrillic has no ML Kit recognizer")
        assertNull(MlKitScript.forLanguage(OcrLanguage("el")))
    }

    @Test
    fun parseVariantsAlwaysKeepsLatinAndIgnoresUnknown() {
        assertEquals(setOf(MlKitScript.LATIN), MlKitScript.parseVariants(""))
        assertEquals(setOf(MlKitScript.LATIN, MlKitScript.KOREAN), MlKitScript.parseVariants(" Korean, klingon "))
    }
}
