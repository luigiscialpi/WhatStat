package it.luigiscialpi.chatstat.receiver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import java.util.ResourceBundle

class ReceiverMessagesTest {
    @Test
    fun supportedLocaleBundlesKeepCompleteReceiverCopy() {
        val english = ResourceBundle.getBundle("messages", Locale.ROOT)
        val locales = listOf("de", "es", "fr", "hi", "id", "in", "kk", "pt-BR", "ro", "ru", "tr", "it")

        locales.forEach { languageTag ->
            val localized = ResourceBundle.getBundle("messages", Locale.forLanguageTag(languageTag))
            assertEquals(languageTag, english.keySet(), localized.keySet())
            assertNotEquals(languageTag, english.getString("heading"), localized.getString("heading"))
            assertTrue(languageTag, localized.getString("instructions").contains(".chatstat"))
        }
    }
}
