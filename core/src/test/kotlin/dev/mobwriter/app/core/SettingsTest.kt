package dev.mobwriter.app.core

import dev.mobwriter.app.core.model.BlogSettings
import dev.mobwriter.app.core.model.ImageCompressTier
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SettingsTest {
    @Test
    fun newInstallRequiresTheUsersOwnRepositoryAndToken() {
        val settings = BlogSettings()
        assertEquals("", settings.owner)
        assertEquals("", settings.repo)
        assertEquals("", settings.token)
    }

    @Test
    fun imageCompressDefaultsToTheShippedWebpPreset() {
        val settings = BlogSettings()
        assertEquals(ImageCompressTier.Standard, settings.imageCompress)
        assertEquals(1920, ImageCompressTier.Standard.maxEdge)
        assertEquals(80, ImageCompressTier.Standard.webpQuality)
        assertEquals(2560, ImageCompressTier.Clear.maxEdge)
        assertEquals(90, ImageCompressTier.Clear.webpQuality)
        assertEquals(1280, ImageCompressTier.Compact.maxEdge)
        assertEquals(60, ImageCompressTier.Compact.webpQuality)
    }

    @Test
    fun imageCompressTierRoundTripsAndLegacySettingsStayStandard() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val encoded = json.encodeToString(BlogSettings(owner = "a", imageCompress = ImageCompressTier.Compact))
        assertTrue(encoded.contains("\"imageCompress\":\"Compact\""))
        val compact = json.decodeFromString<BlogSettings>(encoded)
        assertEquals(ImageCompressTier.Compact, compact.imageCompress)
        assertEquals("a", compact.owner)
        val legacy = json.decodeFromString<BlogSettings>("""{"owner":"a","repo":"b","token":"t"}""")
        assertEquals(ImageCompressTier.Standard, legacy.imageCompress)
        assertEquals("b", legacy.repo)
        assertEquals("t", legacy.token)
    }
}
