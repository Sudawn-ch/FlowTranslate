package org.flowtranslate

import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class TextPartsTest {
    @Test fun contextualParagraphRemainsOneEngineInput() {
        val input = "If configFile is missing, inspect src/main.kt. The SDK falls back only when the file is missing."
        val matches = TextParts.protect(input)
        val units = TextParts.split(input, "en")
        assertEquals(1, units.count { it.translate })
        assertTrue(matches.encoded.contains("falls back only when"))
        assertTrue(matches.encoded.contains("is missing, inspect"))
        assertEquals(input, matches.restore(matches.encoded))
        assertNull(matches.restore(matches.encoded.replaceFirst("⟦", "(")))
        assertFalse(matches.preservesLiterals(input.replace("src/main.kt", "src/app.kt")))
    }

    @Test fun preservedCodeAndSymbolsSurviveLongParagraphsWithAllLanguages() {
        val part = "If the API fails, keep the first value. 然后核对结果。日本語の例です。Проверьте результат. N'effacez rien. 👩🏽‍💻"
        val raw = (1..140).joinToString("\n") { "$it. $part" } + "\n\nLAST CONDITION"
        val units = TextParts.split(raw, Locale.FRENCH.language)
        assertEquals(raw, units.joinToString("") { it.text })
        assertTrue(units.count { it.translate } > 10)
        assertTrue(units.all { !it.text.first().isLowSurrogate() && !it.text.last().isHighSurrogate() })
        assertTrue(units.last().text.endsWith("LAST CONDITION"))
    }

    @Test fun literalOnlyBlocksAndLongFencesAreNeverTranslated() {
        val tick = 96.toChar().toString()
        val fence = tick.repeat(3)
        val code = fence + "\n" + "val configFile = \"src/main.kt\"\n".repeat(250) + "\n" + fence
        val raw = "Open the file.\n\n" + code + "\n\nKeep the first result."
        val parts = TextParts.split(raw)
        assertEquals(raw, parts.joinToString("") { it.text })
        assertEquals(2, parts.count { it.translate })
        assertFalse(TextParts.translatable("git checkout -b demo"))
        assertTrue(TextParts.translatable("The checkout step must finish first."))
        assertTrue(Glossary.notes("A race condition can occur before the API returns.", "zh").any { "竞态条件" in it })
        assertTrue(Glossary.notes("The runners won the race.", "zh").isEmpty())
    }

    @Test fun markerRestoreRejectsMissingDuplicateAndUnexpectedIds() {
        val prepared = TextParts.protect("Use GitHub with configFile.")
        val id = prepared.literals.keys.first()
        assertTrue(prepared.restore(prepared.encoded.replace("⟦$id⟧", "【 $id 】"))?.contains("GitHub") == true)
        assertEquals("Use GitHub with configFile.", prepared.restore(prepared.encoded.replace("⟦$id⟧", id)))
        assertNull(prepared.restore(prepared.encoded + " ⟦$id⟧"))
        assertNull(prepared.restore(prepared.encoded + " ⟦999999999⟧"))
    }
}
