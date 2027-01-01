package eu.w0x7ce.nodedeck.android.i18n

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class I18nRegistryTest {
    @Test
    fun `registry ships english and chinese packs and resolves system locales accurately`() {
        val tags = NodeDeckLocaleRegistry.supportedLanguages().map { it.tag }
        assertTrue(tags.contains("en"))
        assertTrue(tags.contains("zh"))

        assertEquals("zh", NodeDeckLocaleRegistry.resolve("system", Locale.SIMPLIFIED_CHINESE).tag)
        assertEquals("zh", NodeDeckLocaleRegistry.resolve("system", Locale.forLanguageTag("zh-Hans-CN")).tag)
        assertEquals("en", NodeDeckLocaleRegistry.resolve("system", Locale.US).tag)
        assertEquals("en", NodeDeckLocaleRegistry.resolve("system", Locale.GERMANY).tag) // fallback
        assertEquals("zh", NodeDeckLocaleRegistry.resolve("zh", Locale.US).tag)
        assertEquals("en", NodeDeckLocaleRegistry.resolve("en", Locale.SIMPLIFIED_CHINESE).tag)
    }

    @Test
    fun `registry supports dynamic registration of future language packs`() {
        val jaStrings = EnglishStrings.copy(tabOverview = "概要", estopButton = "緊急停止")
        NodeDeckLocaleRegistry.register(LanguagePack("ja", "日本語", "Japanese", jaStrings))
        val resolved = NodeDeckLocaleRegistry.resolve("ja", Locale.US)
        assertEquals("ja", resolved.tag)
        assertEquals("概要", resolved.strings.tabOverview)
        assertEquals("日本語", resolved.nativeName)
    }

    @Test
    fun `all core strings in english and chinese packs are non-blank`() {
        for (pack in listOf(EnglishStrings, ChineseStrings)) {
            assertTrue(pack.tabOverview.isNotBlank())
            assertTrue(pack.tabAiVision.isNotBlank())
            assertTrue(pack.tabProtocols.isNotBlank())
            assertTrue(pack.tabTeleop.isNotBlank())
            assertTrue(pack.tabSettings.isNotBlank())
            assertTrue(pack.estopButton.isNotBlank())
            assertTrue(pack.oledExitButton.isNotBlank())
            assertTrue(pack.languageCardTitle.isNotBlank())
        }
    }
}
