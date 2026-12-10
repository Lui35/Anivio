package com.nuvio.app.features.pccompanion

import kotlinx.serialization.Serializable

@Serializable
enum class PcCompanionPreset(
    val wireKey: String,
    val label: String,
    val description: String,
) {
    FAST("FAST", "Fast (Mode A)", "Clamp + Restore CNN M + Upscale M. Lowest latency."),
    BALANCED("BALANCED", "Balanced (Mode A+A)", "Crisp line restoration and x2 CNN upscale."),
    HIGH("HIGH", "High Quality (Mode B+B)", "Deeper de-halo + CNN-L upscaling."),
    ULTRA("ULTRA", "Ultra HQ (VL + Thin)", "Best 4K fidelity using CNN Very-Large shaders."),
}

@Serializable
enum class PcCompanionResolution(
    val wireKey: String,
    val label: String,
) {
    ORIGINAL("ORIGINAL", "Original (Sharpened)"),
    P1440("P1440", "1440p (2K)"),
    P2160("P2160", "2160p (4K)"),
}

@Serializable
enum class PcCompanionBitrateOption(
    val kbps: Int,
    val label: String,
) {
    AUTO(0, "Auto (Match Connection)"),
    HIGH_24(24_000, "High · 24 Mbps HEVC"),
    BALANCED_14(14_000, "Balanced · 14 Mbps HEVC"),
    HOTSPOT_8(8_000, "Hotspot Saver · 8 Mbps HEVC"),
}

@Serializable
data class PcCompanionUiState(
    val serverId: String = "",
    val serverName: String = "",
    val deviceId: String = "",
    val deviceToken: String = "",
    val endpoints: List<String> = emptyList(),
    val lastReachableUrl: String? = null,
    val preset: PcCompanionPreset = PcCompanionPreset.BALANCED,
    val resolution: PcCompanionResolution = PcCompanionResolution.P2160,
    val bitrate: PcCompanionBitrateOption = PcCompanionBitrateOption.AUTO,
    val autoEnhanceAnime: Boolean = false,
    val isTestingConnection: Boolean = false,
    val lastTestResult: PcCompanionConnectionTestResult? = null,
) {
    val isPaired: Boolean
        get() = deviceToken.isNotBlank() && endpoints.isNotEmpty()
}

@Serializable
data class PcCompanionConnectionTestResult(
    val reachableUrl: String? = null,
    val latencyMs: Long? = null,
    val throughputMbps: Double? = null,
    val gpuName: String? = null,
    val shadersReady: Boolean = false,
    val recommendedPreset: PcCompanionPreset = PcCompanionPreset.BALANCED,
    val recommendedResolution: PcCompanionResolution = PcCompanionResolution.P1440,
    val recommendedBitrate: PcCompanionBitrateOption = PcCompanionBitrateOption.BALANCED_14,
    val errorMessage: String? = null,
) {
    val isHealthy: Boolean
        get() = reachableUrl != null && errorMessage == null
}

data class PcCompanionParsedPairing(
    val serverId: String,
    val serverName: String,
    val token: String,
    val endpoints: List<String>,
)

data class PcCompanionSession(
    val sessionId: String,
    val baseUrl: String,
    val playlistUrl: String,
    val durationSeconds: Double,
)

internal fun parsePcCompanionPairingInput(rawInput: String): PcCompanionParsedPairing? {
    val trimmed = rawInput.trim()
    if (trimmed.isBlank()) return null

    if (trimmed.startsWith("anivio-pc://", ignoreCase = true)) {
        val query = trimmed.substringAfter('?', "")
        if (query.isBlank()) return null
        val params = parseQueryParams(query)
        val token = params["token"]?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val port = params["port"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: 8765
        val ips = params["ips"]
            .orEmpty()
            .split(',')
            .map { it.trim() }
            .filter { it.isNotBlank() }
        val endpoints = ips.map { normalizeCompanionEndpoint(it, port) }.distinct()
        if (endpoints.isEmpty()) return null
        return PcCompanionParsedPairing(
            serverId = params["id"].orEmpty(),
            serverName = params["name"]?.takeIf { it.isNotBlank() } ?: "Home PC",
            token = token,
            endpoints = endpoints,
        )
    }

    // Also allow pasting a direct URL like http://192.168.100.104:8765 or 192.168.137.1:8765
    val candidateUrl = normalizeCompanionEndpoint(trimmed, defaultPort = 8765)
    return if (candidateUrl.startsWith("http://") || candidateUrl.startsWith("https://")) {
        PcCompanionParsedPairing(
            serverId = "",
            serverName = "Home PC",
            token = "",
            endpoints = listOf(candidateUrl),
        )
    } else {
        null
    }
}

internal fun normalizeCompanionEndpoint(rawHostOrUrl: String, defaultPort: Int = 8765): String {
    val cleaned = rawHostOrUrl.trim().trimEnd('/')
    if (cleaned.startsWith("http://", ignoreCase = true) || cleaned.startsWith("https://", ignoreCase = true)) {
        return cleaned
    }
    val hasPort = cleaned.contains(':') && !cleaned.startsWith('[')
    return if (hasPort) "http://$cleaned" else "http://$cleaned:$defaultPort"
}

private fun parseQueryParams(query: String): Map<String, String> =
    buildMap {
        query.split('&').forEach { pair ->
            if (pair.isBlank()) return@forEach
            val idx = pair.indexOf('=')
            val key = if (idx >= 0) decodeUrlComponent(pair.substring(0, idx)) else decodeUrlComponent(pair)
            val value = if (idx >= 0) decodeUrlComponent(pair.substring(idx + 1)) else ""
            if (key.isNotBlank()) put(key, value)
        }
    }

private fun decodeUrlComponent(input: String): String {
    val sb = StringBuilder(input.length)
    var i = 0
    while (i < input.length) {
        when (val ch = input[i]) {
            '+' -> {
                sb.append(' ')
                i++
            }
            '%' -> {
                if (i + 2 < input.length) {
                    val code = input.substring(i + 1, i + 3).toIntOrNull(16)
                    if (code != null) {
                        sb.append(code.toChar())
                        i += 3
                        continue
                    }
                }
                sb.append(ch)
                i++
            }
            else -> {
                sb.append(ch)
                i++
            }
        }
    }
    return sb.toString()
}

internal fun recommendSettingsForThroughput(
    throughputMbps: Double?,
    latencyMs: Long?,
): Triple<PcCompanionPreset, PcCompanionResolution, PcCompanionBitrateOption> {
    val mbps = throughputMbps ?: 0.0
    val rtt = latencyMs ?: 999L
    return when {
        mbps >= 80.0 && rtt <= 40L -> Triple(
            PcCompanionPreset.ULTRA,
            PcCompanionResolution.P2160,
            PcCompanionBitrateOption.HIGH_24,
        )
        mbps >= 30.0 -> Triple(
            PcCompanionPreset.HIGH,
            PcCompanionResolution.P1440,
            PcCompanionBitrateOption.BALANCED_14,
        )
        else -> Triple(
            PcCompanionPreset.BALANCED,
            PcCompanionResolution.ORIGINAL,
            PcCompanionBitrateOption.HOTSPOT_8,
        )
    }
}
