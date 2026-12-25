package com.nuvio.app.features.pccompanion

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.random.Random
import kotlin.time.Clock

object PcCompanionRepository {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _uiState = MutableStateFlow(PcCompanionUiState())
    val uiState: StateFlow<PcCompanionUiState> = _uiState.asStateFlow()
    private val _pcOnline = MutableStateFlow(false)
    val pcOnline: StateFlow<Boolean> = _pcOnline.asStateFlow()

    private var hasLoaded = false
    private var lastProgressPushMs = 0L

    fun ensureLoaded() {
        if (hasLoaded) return
        hasLoaded = true
        val raw = PcCompanionStorage.loadPayload() ?: return
        runCatching {
            val loaded = json.decodeFromString<PcCompanionUiState>(raw)
            _uiState.value = loaded.copy(isTestingConnection = false)
        }
    }

    fun snapshot(): PcCompanionUiState {
        ensureLoaded()
        return _uiState.value
    }

    fun effectiveBitrateKbps(state: PcCompanionUiState = snapshot()): Int = when (state.bitrate) {
        PcCompanionBitrateOption.AUTO -> {
            val recommended = state.lastTestResult?.recommendedBitrate
            when (recommended) {
                PcCompanionBitrateOption.HIGH_24 -> 24_000
                PcCompanionBitrateOption.HOTSPOT_8 -> 8_000
                else -> 14_000
            }
        }
        else -> state.bitrate.kbps
    }

    suspend fun pairFromRawInput(
        rawInput: String,
        pinOrToken: String = "",
        deviceName: String = "iPhone",
    ): Result<String> {
        ensureLoaded()
        val parsed = parsePcCompanionPairingInput(rawInput)
            ?: return Result.failure(IllegalArgumentException("Invalid QR code or PC address."))
        val current = _uiState.value
        val deviceId = current.deviceId.takeIf { it.isNotBlank() } ?: generateDeviceId()
        val effectiveToken = parsed.token.ifBlank { pinOrToken.trim() }

        if (effectiveToken.isBlank()) {
            if (current.deviceToken.isBlank()) {
                return Result.failure(
                    IllegalArgumentException("Enter the 6-digit Pairing PIN shown on your PC, or paste the full anivio-pc:// link."),
                )
            }
            val targetUrl = parsed.endpoints.first()
            val merged = (parsed.endpoints + current.endpoints).distinct()
            updateAndPersist { it.copy(endpoints = merged) }
            val health = PcCompanionClient.probeHealth(targetUrl, current.deviceToken)
                ?: return Result.failure(
                    IllegalStateException("Saved $targetUrl, but could not connect. Allow TCP port 8765 on Hotspot in Windows Firewall."),
                )
            updateAndPersist { prev ->
                prev.copy(
                    serverName = health.serverName.ifBlank { prev.serverName },
                    endpoints = (health.endpoints + prev.endpoints).distinct(),
                    lastReachableUrl = targetUrl,
                )
            }
            return Result.success("Connected to ${health.serverName.ifBlank { "Home PC" }} at $targetUrl.")
        }

        val requestPairing = parsed.copy(token = effectiveToken)
        val paired = PcCompanionClient.pair(requestPairing, deviceId = deviceId, deviceName = deviceName)
            ?: return Result.failure(
                IllegalStateException("Could not reach your PC. Make sure you're on the same Wi-Fi or Windows Hotspot and TCP port 8765 is allowed."),
            )
        val (resolvedPairing, reachableUrl) = paired
        updateAndPersist { prev ->
            prev.copy(
                serverId = resolvedPairing.serverId,
                serverName = resolvedPairing.serverName,
                deviceId = deviceId,
                deviceToken = resolvedPairing.token,
                endpoints = resolvedPairing.endpoints,
                lastReachableUrl = reachableUrl,
                lastTestResult = null,
            )
        }
        return Result.success("Paired with ${resolvedPairing.serverName}.")
    }

    fun updateDiscoveredEndpoints(
        reachableUrl: String,
        serverName: String,
        endpoints: List<String>,
    ) {
        updateAndPersist { prev ->
            prev.copy(
                serverName = serverName.ifBlank { prev.serverName },
                lastReachableUrl = reachableUrl,
                endpoints = (listOf(reachableUrl) + endpoints).distinct(),
            )
        }
    }

    fun addManualEndpoint(rawHostOrUrl: String): Boolean {
        val url = normalizeCompanionEndpoint(rawHostOrUrl)
        if (!url.startsWith("http://") && !url.startsWith("https://")) return false
        updateAndPersist { prev ->
            prev.copy(endpoints = (listOf(url) + prev.endpoints).distinct())
        }
        return true
    }

    fun testConnection() {
        ensureLoaded()
        val state = _uiState.value
        if (state.isTestingConnection) return
        _uiState.update { it.copy(isTestingConnection = true) }
        scope.launch {
            val result = PcCompanionClient.testConnectionAndSpeed(
                endpoints = state.endpoints,
                token = state.deviceToken,
                preferredUrl = state.lastReachableUrl,
            )
            _uiState.update { current ->
                current.copy(
                    isTestingConnection = false,
                    lastReachableUrl = result.reachableUrl ?: current.lastReachableUrl,
                    lastTestResult = result,
                )
            }
            persist()
        }
    }

    fun applyRecommendedFromTest() {
        val result = _uiState.value.lastTestResult ?: return
        updateAndPersist { prev ->
            prev.copy(
                preset = result.recommendedPreset,
                resolution = result.recommendedResolution,
                bitrate = result.recommendedBitrate,
            )
        }
    }

    fun setPreset(preset: PcCompanionPreset) {
        updateAndPersist { it.copy(preset = preset) }
    }

    fun setResolution(resolution: PcCompanionResolution) {
        updateAndPersist { it.copy(resolution = resolution) }
    }

    fun setBitrate(bitrate: PcCompanionBitrateOption) {
        updateAndPersist { it.copy(bitrate = bitrate) }
    }

    fun setAutoEnhanceAnime(enabled: Boolean) {
        updateAndPersist { it.copy(autoEnhanceAnime = enabled) }
    }

    fun unpair() {
        val prev = _uiState.value
        _uiState.value = PcCompanionUiState()
        PcCompanionStorage.savePayload(null)
        if (prev.deviceId.isNotBlank() && prev.deviceToken.isNotBlank() && prev.endpoints.isNotEmpty()) {
            scope.launch {
                PcCompanionClient.unpairDevice(
                    endpoints = prev.endpoints,
                    preferredUrl = prev.lastReachableUrl,
                    token = prev.deviceToken,
                    deviceId = prev.deviceId,
                )
            }
        }
    }

    fun refreshPcOnlineAsync() {
        ensureLoaded()
        val state = _uiState.value
        if (!state.isPaired) {
            _pcOnline.value = false
            return
        }
        scope.launch {
            val baseUrl = PcCompanionClient.checkOnlineQuick(
                endpoints = state.endpoints,
                token = state.deviceToken,
                preferredUrl = state.lastReachableUrl,
            )
            _pcOnline.value = baseUrl != null
            if (baseUrl != null && baseUrl != state.lastReachableUrl) {
                updateAndPersist { it.copy(lastReachableUrl = baseUrl) }
            }
        }
    }

    suspend fun sendAddonsToPc(bundle: String, mode: String = "merge"): Result<String> {
        ensureLoaded()
        val state = _uiState.value
        if (!state.isPaired) {
            return Result.failure(IllegalStateException("Pair with your PC first in Settings."))
        }
        val baseUrl = PcCompanionClient.checkOnlineQuick(
            endpoints = state.endpoints,
            token = state.deviceToken,
            preferredUrl = state.lastReachableUrl,
        ) ?: run {
            _pcOnline.value = false
            return Result.failure(IllegalStateException("PC is offline or unreachable on this network."))
        }
        _pcOnline.value = true
        return PcCompanionClient.pushAddons(baseUrl, state.deviceToken, bundle, mode).map { (added, skipped) ->
            "Sent to PC: $added new add-ons ($skipped already present)"
        }
    }

    suspend fun handoffToPc(payload: PcHandoffPayload): Result<String> {
        ensureLoaded()
        val state = _uiState.value
        if (!state.isPaired) {
            return Result.failure(IllegalStateException("Pair with your PC first in Settings."))
        }
        val baseUrl = PcCompanionClient.checkOnlineQuick(
            endpoints = state.endpoints,
            token = state.deviceToken,
            preferredUrl = state.lastReachableUrl,
        ) ?: run {
            _pcOnline.value = false
            return Result.failure(IllegalStateException("PC is offline or unreachable on this network."))
        }
        _pcOnline.value = true
        return PcCompanionClient.sendHandoff(baseUrl, state.deviceToken, payload)
    }

    fun syncProgressToPcAsync(payload: PcSyncProgressPayload, force: Boolean = false) {
        ensureLoaded()
        val state = _uiState.value
        if (!state.isPaired) return
        val now = Clock.System.now().toEpochMilliseconds()
        if (!force && now - lastProgressPushMs < 12_000L) return
        lastProgressPushMs = now
        val target = state.lastReachableUrl ?: state.endpoints.firstOrNull() ?: return
        scope.launch {
            val ok = PcCompanionClient.pushProgress(
                baseUrl = target,
                token = state.deviceToken,
                payload = payload.copy(updatedAtMs = if (payload.updatedAtMs > 0L) payload.updatedAtMs else now),
            )
            _pcOnline.value = ok
        }
    }

    fun closeSessionAsync(baseUrl: String, sessionId: String, keepCache: Boolean = true) {
        val token = _uiState.value.deviceToken
        if (baseUrl.isBlank() || sessionId.isBlank() || token.isBlank()) return
        scope.launch {
            PcCompanionClient.closeSession(
                baseUrl = baseUrl,
                token = token,
                sessionId = sessionId,
                keepCache = keepCache,
            )
        }
    }

    private fun updateAndPersist(transform: (PcCompanionUiState) -> PcCompanionUiState) {
        ensureLoaded()
        _uiState.update(transform)
        persist()
    }

    private fun persist() {
        val toSave = _uiState.value.copy(isTestingConnection = false)
        PcCompanionStorage.savePayload(json.encodeToString(toSave))
    }

    private fun generateDeviceId(): String {
        val chars = "abcdefghijklmnopqrstuvwxyz0123456789"
        return buildString(16) {
            repeat(16) { append(chars[Random.nextInt(chars.length)]) }
        }
    }
}
