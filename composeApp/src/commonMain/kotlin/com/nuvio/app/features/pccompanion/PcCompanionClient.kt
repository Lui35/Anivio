package com.nuvio.app.features.pccompanion

import com.nuvio.app.core.network.createApiHttpClient
import com.nuvio.app.core.network.readBoundedResponseBody
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpMethod
import io.ktor.http.contentLength
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.time.TimeSource

@Serializable
private data class PairResponsePayload(
    val serverId: String = "",
    val hostname: String = "Home PC",
    val deviceToken: String = "",
    val ips: List<CompanionIpPayload> = emptyList(),
    val port: Int = 8765,
)

@Serializable
private data class CompanionIpPayload(
    val alias: String = "",
    val ip: String = "",
    val kind: String = "lan",
)

@Serializable
private data class HealthResponsePayload(
    val ok: Boolean = false,
    val serverId: String = "",
    val hostname: String = "Home PC",
    val gpu: String? = null,
    val shadersReady: Boolean = false,
    val shaderError: String? = null,
    val ips: List<CompanionIpPayload> = emptyList(),
    val port: Int = 8765,
)

@Serializable
private data class SessionResponsePayload(
    val sessionId: String,
    val playlistPath: String,
    val durationSeconds: Double = 1440.0,
)

@Serializable
data class PcSyncProgressPayload(
    val mediaKey: String,
    val parentMetaId: String = "",
    val anilistId: Int? = null,
    val title: String = "",
    val poster: String = "",
    val season: Int? = null,
    val episode: Int? = null,
    val episodeTitle: String = "",
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val streamUrl: String = "",
    val headers: Map<String, String> = emptyMap(),
    val source: String = "mobile",
    val completed: Boolean = false,
    val updatedAtMs: Long = 0L,
)

@Serializable
data class PcHandoffPayload(
    val mediaKey: String,
    val parentMetaId: String = "",
    val anilistId: Int? = null,
    val title: String = "",
    val poster: String = "",
    val season: Int? = null,
    val episode: Int? = null,
    val episodeTitle: String = "",
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val streamUrl: String,
    val headers: Map<String, String> = emptyMap(),
    val target: String = "",
    val updatedAtMs: Long = 0L,
)

@Serializable
private data class AddonsPushResponsePayload(
    val added: Int = 0,
    val skipped: Int = 0,
)

@Serializable
private data class ProgressListResponsePayload(
    val items: List<PcSyncProgressPayload> = emptyList(),
)

@Serializable
private data class HandoffResponsePayload(
    val ok: Boolean = false,
    val target: String = "web",
    val launchedMpv: Boolean = false,
)

internal object PcCompanionClient {
    private val client by lazy(::createApiHttpClient)
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun pair(
        parsed: PcCompanionParsedPairing,
        deviceId: String,
        deviceName: String,
    ): Pair<PcCompanionParsedPairing, String>? = withContext(Dispatchers.Default) {
        val reachable = findFirstReachableRaw(
            endpoints = parsed.endpoints,
            timeoutMs = 5_000L,
        ) { baseUrl ->
            postPair(baseUrl, parsed.token, deviceId, deviceName)
        } ?: return@withContext null

        val (baseUrl, response) = reachable
        val discoveredEndpoints = response.ips
            .mapNotNull { entry -> entry.ip.trim().takeIf { it.isNotBlank() } }
            .map { ip -> normalizeCompanionEndpoint(ip, response.port) }
        val mergedEndpoints = (listOf(baseUrl) + discoveredEndpoints + parsed.endpoints).distinct()
        PcCompanionParsedPairing(
            serverId = response.serverId.ifBlank { parsed.serverId },
            serverName = response.hostname.ifBlank { parsed.serverName },
            token = response.deviceToken.ifBlank { parsed.token },
            endpoints = mergedEndpoints,
        ) to baseUrl
    }

    suspend fun resolveReachableEndpoint(
        endpoints: List<String>,
        token: String,
        preferredUrl: String? = null,
    ): String? = withContext(Dispatchers.Default) {
        if (endpoints.isEmpty() || token.isBlank()) return@withContext null
        val ordered = buildList {
            preferredUrl?.takeIf { it.isNotBlank() }?.let(::add)
            endpoints.forEach { if (it != preferredUrl) add(it) }
        }
        findFirstReachableRaw(ordered, timeoutMs = 3_500L) { baseUrl ->
            getHealth(baseUrl, token).takeIf { it.ok }
        }?.first
    }

    suspend fun probeHealth(baseUrl: String, token: String): PcCompanionParsedPairing? =
        withContext(Dispatchers.Default) {
            val clean = baseUrl.trim().trimEnd('/')
            if (clean.isBlank() || token.isBlank()) return@withContext null
            val health = withTimeoutOrNull(5_000L) {
                runCatching { getHealth(clean, token).takeIf { it.ok } }.getOrNull()
            } ?: return@withContext null
            val discovered = health.ips
                .mapNotNull { it.ip.trim().takeIf(String::isNotBlank) }
                .map { ip -> normalizeCompanionEndpoint(ip, health.port) }
            PcCompanionParsedPairing(
                serverId = health.serverId,
                serverName = health.hostname,
                token = token,
                endpoints = (listOf(clean) + discovered).distinct(),
            )
        }

    suspend fun testConnectionAndSpeed(
        endpoints: List<String>,
        token: String,
        preferredUrl: String?,
    ): PcCompanionConnectionTestResult = withContext(Dispatchers.Default) {
        if (endpoints.isEmpty() || token.isBlank()) {
            return@withContext PcCompanionConnectionTestResult(errorMessage = "Pair with your PC first.")
        }
        val ordered = buildList {
            preferredUrl?.takeIf { it.isNotBlank() }?.let(::add)
            endpoints.forEach { if (it != preferredUrl) add(it) }
        }
        val healthStart = TimeSource.Monotonic.markNow()
        val found = findFirstReachableRaw(ordered, timeoutMs = 5_000L) { baseUrl ->
            getHealth(baseUrl, token).takeIf { it.ok }
        } ?: return@withContext PcCompanionConnectionTestResult(
            errorMessage = "Could not reach PC on Home LAN or Hotspot. Check that Anivio PC Companion is running.",
        )

        val latencyMs = healthStart.elapsedNow().inWholeMilliseconds.coerceAtLeast(1L)
        val (baseUrl, health) = found

        val mbps = runCatching {
            val dlStart = TimeSource.Monotonic.markNow()
            var totalBytes = 0L
            client.prepareRequest("$baseUrl/api/speedtest") {
                method = HttpMethod.Get
                header("Authorization", "Bearer $token")
            }.execute { response ->
                check(response.status.value in 200..299) { "Speedtest failed (${response.status.value})" }
                val channel = response.bodyAsChannel()
                val buf = ByteArray(32_768)
                while (true) {
                    val count = channel.readAvailable(buf, 0, buf.size)
                    if (count == -1) break
                    totalBytes += count
                }
            }
            val elapsedMs = dlStart.elapsedNow().inWholeMilliseconds.coerceAtLeast(1L)
            (totalBytes * 8.0) / (elapsedMs * 1_000.0)
        }.getOrNull()

        val (recPreset, recRes, recBitrate) = recommendSettingsForThroughput(mbps, latencyMs)
        val updatedEndpoints = (
            listOf(baseUrl) +
                health.ips.mapNotNull { it.ip.takeIf(String::isNotBlank) }.map { normalizeCompanionEndpoint(it, health.port) } +
                endpoints
            ).distinct()
        PcCompanionRepository.updateDiscoveredEndpoints(
            reachableUrl = baseUrl,
            serverName = health.hostname,
            endpoints = updatedEndpoints,
        )

        PcCompanionConnectionTestResult(
            reachableUrl = baseUrl,
            latencyMs = latencyMs,
            throughputMbps = mbps,
            gpuName = health.gpu,
            shadersReady = health.shadersReady,
            recommendedPreset = recPreset,
            recommendedResolution = recRes,
            recommendedBitrate = recBitrate,
            errorMessage = health.shaderError,
        )
    }

    suspend fun startSession(
        baseUrl: String,
        token: String,
        streamUrl: String,
        headers: Map<String, String>,
        title: String,
        startSeconds: Double,
        durationSeconds: Double?,
        preset: PcCompanionPreset,
        resolution: PcCompanionResolution,
        bitrateKbps: Int,
        mediaKey: String = "",
        preferredAudio: List<String> = emptyList(),
    ): PcCompanionSession = withContext(Dispatchers.Default) {
        val bodyJson = buildJsonObject {
            put("url", streamUrl)
            put("title", title)
            put("startSeconds", startSeconds)
            if (durationSeconds != null && durationSeconds > 10.0) {
                put("durationSeconds", durationSeconds)
            }
            put("preset", preset.wireKey)
            put("resolution", resolution.wireKey)
            put("bitrateKbps", bitrateKbps)
            if (mediaKey.isNotBlank()) {
                put("mediaKey", mediaKey)
            }
            if (preferredAudio.isNotEmpty()) {
                putJsonArray("preferredAudio") {
                    preferredAudio.forEach { lang ->
                        if (lang.isNotBlank()) add(lang)
                    }
                }
            }
            putJsonObject("headers") {
                headers.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) put(k, v) }
            }
        }.toString()

        val resp = client.prepareRequest("$baseUrl/api/sessions") {
            method = HttpMethod.Post
            header("Authorization", "Bearer $token")
            header("Content-Type", "application/json")
            header("Accept", "application/json")
            setBody(bodyJson)
        }.execute { response ->
            val status = response.status.value
            val raw = readBoundedResponseBody(response.bodyAsChannel(), response.contentLength())
            if (status !in 200..299) {
                error("PC Companion rejected session ($status): ${raw.take(180)}")
            }
            json.decodeFromString<SessionResponsePayload>(raw)
        }
        val cleanBase = baseUrl.trimEnd('/')
        val cleanPath = if (resp.playlistPath.startsWith('/')) resp.playlistPath else "/${resp.playlistPath}"
        PcCompanionSession(
            sessionId = resp.sessionId,
            baseUrl = cleanBase,
            playlistUrl = "$cleanBase$cleanPath",
            durationSeconds = resp.durationSeconds,
        )
    }

    suspend fun closeSession(
        baseUrl: String,
        token: String,
        sessionId: String,
        keepCache: Boolean = true,
    ) {
        if (baseUrl.isBlank() || token.isBlank() || sessionId.isBlank()) return
        val suffix = if (keepCache) "?keepCache=1" else ""
        withContext(Dispatchers.Default) {
            runCatching {
                client.prepareRequest("${baseUrl.trimEnd('/')}/api/sessions/$sessionId$suffix") {
                    method = HttpMethod.Delete
                    header("Authorization", "Bearer $token")
                }.execute { /* drain */ }
            }
        }
    }

    suspend fun checkOnlineQuick(
        endpoints: List<String>,
        token: String,
        preferredUrl: String? = null,
    ): String? = withContext(Dispatchers.Default) {
        if (endpoints.isEmpty() || token.isBlank()) return@withContext null
        val ordered = buildList {
            preferredUrl?.takeIf { it.isNotBlank() }?.let(::add)
            endpoints.forEach { if (it != preferredUrl) add(it) }
        }
        findFirstReachableRaw(ordered, timeoutMs = 1_800L) { baseUrl ->
            getHealth(baseUrl, token).takeIf { it.ok }
        }?.first
    }

    suspend fun pushAddons(
        baseUrl: String,
        token: String,
        bundle: String,
        mode: String = "merge",
    ): Result<Pair<Int, Int>> = withContext(Dispatchers.Default) {
        runCatching {
            val bodyJson = buildJsonObject {
                put("bundle", bundle)
                put("mode", mode)
            }.toString()
            val resp = client.prepareRequest("${baseUrl.trimEnd('/')}/api/addons") {
                method = HttpMethod.Post
                header("Authorization", "Bearer $token")
                header("Content-Type", "application/json")
                header("Accept", "application/json")
                setBody(bodyJson)
            }.execute { response ->
                val status = response.status.value
                val raw = readBoundedResponseBody(response.bodyAsChannel(), response.contentLength())
                check(status in 200..299) { "PC rejected add-ons ($status): ${raw.take(120)}" }
                json.decodeFromString<AddonsPushResponsePayload>(raw)
            }
            resp.added to resp.skipped
        }
    }

    suspend fun pushProgress(
        baseUrl: String,
        token: String,
        payload: PcSyncProgressPayload,
    ): Boolean = withContext(Dispatchers.Default) {
        runCatching {
            val bodyJson = json.encodeToString(PcSyncProgressPayload.serializer(), payload)
            client.prepareRequest("${baseUrl.trimEnd('/')}/api/progress") {
                method = HttpMethod.Post
                header("Authorization", "Bearer $token")
                header("Content-Type", "application/json")
                header("Accept", "application/json")
                setBody(bodyJson)
            }.execute { response -> response.status.value in 200..299 }
        }.getOrDefault(false)
    }

    suspend fun fetchProgress(
        baseUrl: String,
        token: String,
    ): List<PcSyncProgressPayload> = withContext(Dispatchers.Default) {
        runCatching {
            client.prepareRequest("${baseUrl.trimEnd('/')}/api/progress") {
                method = HttpMethod.Get
                header("Authorization", "Bearer $token")
                header("Accept", "application/json")
            }.execute { response ->
                if (response.status.value !in 200..299) return@execute emptyList()
                val raw = readBoundedResponseBody(response.bodyAsChannel(), response.contentLength())
                json.decodeFromString<ProgressListResponsePayload>(raw).items
            }
        }.getOrDefault(emptyList())
    }

    suspend fun sendHandoff(
        baseUrl: String,
        token: String,
        payload: PcHandoffPayload,
    ): Result<String> = withContext(Dispatchers.Default) {
        runCatching {
            val bodyJson = json.encodeToString(PcHandoffPayload.serializer(), payload)
            val resp = client.prepareRequest("${baseUrl.trimEnd('/')}/api/handoff") {
                method = HttpMethod.Post
                header("Authorization", "Bearer $token")
                header("Content-Type", "application/json")
                header("Accept", "application/json")
                setBody(bodyJson)
            }.execute { response ->
                val status = response.status.value
                val raw = readBoundedResponseBody(response.bodyAsChannel(), response.contentLength())
                check(status in 200..299) { "PC rejected handoff ($status): ${raw.take(120)}" }
                json.decodeFromString<HandoffResponsePayload>(raw)
            }
            if (resp.launchedMpv) "Opened in MPV on PC" else "Sent to Anivio PC Web"
        }
    }

    suspend fun unpairDevice(
        endpoints: List<String>,
        preferredUrl: String?,
        token: String,
        deviceId: String,
    ) {
        if (endpoints.isEmpty() || token.isBlank() || deviceId.isBlank()) return
        val ordered = buildList {
            preferredUrl?.takeIf { it.isNotBlank() }?.let(::add)
            endpoints.forEach { if (it != preferredUrl) add(it) }
        }
        withContext(Dispatchers.Default) {
            findFirstReachableRaw(ordered, timeoutMs = 4_000L) { baseUrl ->
                runCatching {
                    client.prepareRequest("${baseUrl.trimEnd('/')}/api/paired/$deviceId") {
                        method = HttpMethod.Delete
                        header("Authorization", "Bearer $token")
                    }.execute { response -> response.status.value in 200..299 }
                }.getOrNull()?.takeIf { it }
            }
        }
    }

    private suspend fun postPair(
        baseUrl: String,
        secret: String,
        deviceId: String,
        deviceName: String,
    ): PairResponsePayload? = runCatching {
        client.prepareRequest("$baseUrl/api/pair") {
            method = HttpMethod.Post
            header("Content-Type", "application/json")
            header("Accept", "application/json")
            setBody(
                buildJsonObject {
                    put("token", secret)
                    put("deviceId", deviceId)
                    put("deviceName", deviceName)
                }.toString(),
            )
        }.execute { response ->
            if (response.status.value !in 200..299) return@execute null
            val raw = readBoundedResponseBody(response.bodyAsChannel(), response.contentLength())
            json.decodeFromString<PairResponsePayload>(raw)
        }
    }.getOrNull()

    private suspend fun getHealth(baseUrl: String, token: String): HealthResponsePayload =
        client.prepareRequest("$baseUrl/api/health") {
            method = HttpMethod.Get
            header("Authorization", "Bearer $token")
            header("Accept", "application/json")
        }.execute { response ->
            check(response.status.value in 200..299) { "Health failed (${response.status.value})" }
            val raw = readBoundedResponseBody(response.bodyAsChannel(), response.contentLength())
            json.decodeFromString<HealthResponsePayload>(raw)
        }

    private suspend fun <T> findFirstReachableRaw(
        endpoints: List<String>,
        timeoutMs: Long,
        probe: suspend (String) -> T?,
    ): Pair<String, T>? = coroutineScope {
        val normalized = endpoints.map { it.trim().trimEnd('/') }.filter { it.isNotBlank() }.distinct()
        if (normalized.isEmpty()) return@coroutineScope null
        val channel = Channel<Pair<String, T>?>(capacity = normalized.size)
        val jobs = normalized.map { endpoint ->
            launch {
                val res = withTimeoutOrNull(timeoutMs) {
                    try {
                        probe(endpoint)?.let { endpoint to it }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        null
                    }
                }
                channel.trySend(res)
            }
        }
        var winner: Pair<String, T>? = null
        repeat(normalized.size) {
            val item = channel.receive()
            if (item != null && winner == null) {
                winner = item
                jobs.forEach { it.cancel() }
                channel.close()
                return@coroutineScope winner
            }
        }
        channel.close()
        winner
    }
}
