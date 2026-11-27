package app.ebook.ocr

import app.ebook.ocr.text.SpeakableTextNormalizer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SpeakableTextNormalizerTest {
    @Test
    fun versionIsPinned() {
        assertEquals(1, SpeakableTextNormalizer.VERSION)
    }

    @Test
    fun cleanTokenAppliesNfcStripsSoftHyphenAndTrims() {
        val decomposed = "cafe\u0301" // e + combining acute
        assertEquals("caf\u00e9", SpeakableTextNormalizer.cleanToken("  " + decomposed + "\u00AD  "))
    }

    @Test
    fun joinDropsLineEndHyphenAndKeepsCompounds() {
        assertEquals(
            "The recognition of text",
            SpeakableTextNormalizer.joinTokens(listOf("The", "recog-", "nition", "of", "text"), sameLine = { false }),
        )
        assertEquals(
            "Anglo-Saxon settlement",
            SpeakableTextNormalizer.joinTokens(listOf("Anglo-", "Saxon", "settlement"), sameLine = { false }),
        )
        // A hyphen in the middle of a line is not a line-end break.
        assertEquals(
            "recog- nition",
            SpeakableTextNormalizer.joinTokens(listOf("recog-", "nition"), sameLine = { true }),
        )
    }

    @Test
    fun cjkTokensJoinWithoutSpaces() {
        assertEquals("今日はいい天気です。", SpeakableTextNormalizer.joinTokens(listOf("今日は", "いい天気です。")))
        assertTrue(SpeakableTextNormalizer.needsSpace('a', 'b'))
        assertFalse(SpeakableTextNormalizer.needsSpace('今', '日'))
    }
}
