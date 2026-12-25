package com.nuvio.app.features.addons

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AddonBundleTest {

    @Test
    fun `round trip encodes and decodes ordered addons with enabled state and names`() {
        val addons = listOf(
            ManagedAddon(
                manifestUrl = "https://anime.example/manifest.json",
                manifest = AddonManifest(
                    id = "anime",
                    name = "Anime Kitsu",
                    description = "",
                    version = "1.0.0",
                    resources = emptyList(),
                    types = listOf("anime"),
                    transportUrl = "https://anime.example/manifest.json",
                ),
                enabled = true,
            ),
            ManagedAddon(
                manifestUrl = "https://subs.example/cfg/manifest.json?lang=en",
                userSetName = "My Subs",
                enabled = false,
            ),
        )

        val encoded = encodeAddonBundle(addons)
        assertTrue(encoded.startsWith(ADDON_BUNDLE_PREFIX))

        val parsed = parseAddonBundleInput(encoded)
        assertTrue(parsed.isValid)
        assertEquals(0, parsed.skippedCount)
        assertEquals(2, parsed.entries.size)
        assertEquals("https://anime.example/manifest.json", parsed.entries[0].url)
        assertEquals("Anime Kitsu", parsed.entries[0].name)
        assertTrue(parsed.entries[0].enabled)
        assertEquals("https://subs.example/cfg/manifest.json?lang=en", parsed.entries[1].url)
        assertEquals("My Subs", parsed.entries[1].name)
        assertFalse(parsed.entries[1].enabled)
    }

    @Test
    fun `parses plain JSON bundle and deduplicates URLs`() {
        val json = """
            {
              "version": 1,
              "addons": [
                { "url": "stremio://torrentio.strem.fun/lite", "name": "Torrentio", "enabled": true, "order": 1 },
                { "url": "https://torrentio.strem.fun/lite/manifest.json", "enabled": false, "order": 2 },
                { "url": "https://opensubtitles-v3.strem.io", "enabled": true, "order": 0 },
                { "url": "not a url" }
              ]
            }
        """.trimIndent()

        val parsed = parseAddonBundleInput(json)
        assertTrue(parsed.isValid)
        assertEquals(1, parsed.skippedCount)
        assertEquals(2, parsed.entries.size)
        assertEquals("https://opensubtitles-v3.strem.io/manifest.json", parsed.entries[0].url)
        assertEquals("https://torrentio.strem.fun/lite/manifest.json", parsed.entries[1].url)
        assertEquals("Torrentio", parsed.entries[1].name)
    }

    @Test
    fun `parses newline separated URLs and skips invalid lines`() {
        val input = """
            # comment line
            https://example.com/a
            stremio://example.org/b/manifest.json
            justwords
        """.trimIndent()

        val parsed = parseAddonBundleInput(input)
        assertTrue(parsed.isValid)
        assertEquals(2, parsed.entries.size)
        assertEquals(1, parsed.skippedCount)
        assertEquals("https://example.com/a/manifest.json", parsed.entries[0].url)
        assertEquals("https://example.org/b/manifest.json", parsed.entries[1].url)
    }

    @Test
    fun `rejects corrupted bundle string`() {
        val parsed = parseAddonBundleInput("${ADDON_BUNDLE_PREFIX}%%%INVALID%%%")
        assertFalse(parsed.isValid)
        assertTrue(!parsed.errorMessage.isNullOrBlank())
    }
}
