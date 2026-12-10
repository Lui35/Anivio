package com.nuvio.app.features.pccompanion

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class PcCompanionTest {
    @Test
    fun parsesQrPairingUriWithMultipleIps() {
        val raw = "anivio-pc://pair?id=pc-123&name=My%20Desktop&port=8765&token=sec_abc&ips=192.168.100.104,192.168.137.1"
        val parsed = parsePcCompanionPairingInput(raw)
        assertNotNull(parsed)
        assertEquals("pc-123", parsed.serverId)
        assertEquals("My Desktop", parsed.serverName)
        assertEquals("sec_abc", parsed.token)
        assertEquals(
            listOf("http://192.168.100.104:8765", "http://192.168.137.1:8765"),
            parsed.endpoints,
        )
    }

    @Test
    fun parsesDirectHostOrIpWithDefaultPort() {
        val parsed = parsePcCompanionPairingInput("192.168.137.1")
        assertNotNull(parsed)
        assertEquals("", parsed.token)
        assertEquals(listOf("http://192.168.137.1:8765"), parsed.endpoints)
        assertEquals("http://192.168.100.104:9000", normalizeCompanionEndpoint("http://192.168.100.104:9000/"))
    }

    @Test
    fun rejectsEmptyInputAndRecommendsProfilesBySpeed() {
        assertNull(parsePcCompanionPairingInput("   "))

        val fast = recommendSettingsForThroughput(throughputMbps = 180.0, latencyMs = 6L)
        assertEquals(PcCompanionPreset.ULTRA, fast.first)
        assertEquals(PcCompanionResolution.P2160, fast.second)
        assertEquals(PcCompanionBitrateOption.HIGH_24, fast.third)

        val medium = recommendSettingsForThroughput(throughputMbps = 45.0, latencyMs = 15L)
        assertEquals(PcCompanionPreset.HIGH, medium.first)
        assertEquals(PcCompanionResolution.P1440, medium.second)
        assertEquals(PcCompanionBitrateOption.BALANCED_14, medium.third)

        val slow = recommendSettingsForThroughput(throughputMbps = 12.0, latencyMs = 30L)
        assertEquals(PcCompanionPreset.BALANCED, slow.first)
        assertEquals(PcCompanionResolution.ORIGINAL, slow.second)
        assertEquals(PcCompanionBitrateOption.HOTSPOT_8, slow.third)
    }
}
