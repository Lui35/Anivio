package com.nuvio.app.features.anilist

import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.simkl.constantTimeEquals
import com.nuvio.app.features.tracking.TrackingAuthProvider
import com.nuvio.app.features.tracking.TrackingCapability
import com.nuvio.app.features.tracking.TrackingProviderDescriptor
import com.nuvio.app.features.tracking.TrackingProviderId
import io.ktor.http.parseQueryString
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.time.Clock

internal const val ANILIST_REDIRECT_URI = "nuvio://auth/anilist"
internal const val ANILIST_PIN_REDIRECT_URI = "https://anilist.co/api/v2/oauth/pin"
private const val AUTHORIZATION_TIMEOUT_MS = 10 * 60 * 1_000L

internal fun buildAniListAuthorizeUrl(clientId: String): String =
    "https://anilist.co/api/v2/oauth/authorize?client_id=$clientId&response_type=token"

internal class AniListCallback(val token: String, val expiresIn: Long?)

internal fun isValidAniListToken(token: String): Boolean =
    token.length in 16..8192 &&
        token.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it in "._-" }

private fun parseCallbackParameters(rawQuery: String, expectedState: String?): AniListCallback? {
    val parameters = runCatching { parseQueryString(rawQuery) }.getOrNull() ?: return null
    val stateValues = parameters.getAll("state").orEmpty()
    if (stateValues.size > 1) return null
    if (expectedState != null) {
        val state = stateValues.singleOrNull() ?: return null
        if (expectedState.isBlank() || !constantTimeEquals(expectedState, state)) return null
    }
    val token = parameters.getAll("access_token")?.singleOrNull() ?: return null
    if (!isValidAniListToken(token)) return null
    return AniListCallback(token, parameters["expires_in"]?.toLongOrNull()?.takeIf { it in 1..63_072_000 })
}

internal fun parseAniListCallback(url: String, expectedState: String? = null): AniListCallback? {
    if (url.substringBefore('#') != ANILIST_REDIRECT_URI) return null
    return parseCallbackParameters(url.substringAfter('#', ""), expectedState)
}

internal fun parseAniListManualInput(rawInput: String): AniListCallback? {
    val input = rawInput.trim()
    if (input.isBlank()) return null
    val fragment = input.substringAfter('#', "")
    if (fragment.isNotEmpty()) {
        return parseCallbackParameters(fragment, expectedState = null)
    }
    val query = input.substringAfter('?', "")
    if (query.isNotEmpty()) {
        return parseCallbackParameters(query, expectedState = null)
    }
    if (input.contains("access_token=")) {
        return parseCallbackParameters(input, expectedState = null)
    }
    return input.takeIf(::isValidAniListToken)?.let { AniListCallback(it, expiresIn = null) }
}

@Serializable
internal class AniListSession(val token: String, val user: AniListUser, val expiresAt: Long? = null) {
    fun isValid(now: Long): Boolean = expiresAt == null || expiresAt > now
}

@Serializable
private data class AniListPending(val startedAt: Long, val state: String? = null)

@Serializable
internal enum class AniListSetupMode {
    STANDARD,
    LIVECONTAINER,
}

@Serializable
private data class AniListStoredAuth(
    val clientId: String = DEFAULT_ANILIST_CLIENT_ID,
    val setupMode: AniListSetupMode = AniListSetupMode.STANDARD,
    val pending: AniListPending? = null,
    val session: AniListSession? = null,
)

internal data class AniListAuthUiState(
    val clientId: String = DEFAULT_ANILIST_CLIENT_ID,
    val setupMode: AniListSetupMode = AniListSetupMode.STANDARD,
    val username: String? = null,
    val awaitingApproval: Boolean = false,
    val connecting: Boolean = false,
    val failed: Boolean = false,
)

internal class AniListAccount(val profileId: Int, val generation: Long, val session: AniListSession)

internal object AniListAuth : TrackingAuthProvider {
    override val descriptor = TrackingProviderDescriptor(
        TrackingProviderId.ANILIST,
        "AniList",
        setOf(
            TrackingCapability.AUTHENTICATION,
            TrackingCapability.LIBRARY_READ,
            TrackingCapability.LIBRARY_WRITE,
            TrackingCapability.WATCHED_READ,
            TrackingCapability.WATCHED_WRITE,
            TrackingCapability.PROGRESS_READ,
            TrackingCapability.PROGRESS_WRITE,
            TrackingCapability.SCROBBLE,
        ),
    )

    private val lock = SynchronizedObject()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val json = Json { ignoreUnknownKeys = true }
    private var profileId: Int? = null
    private var generation = 0L
    private var stored = AniListStoredAuth()
    private val authenticated = MutableStateFlow(false)
    override val isAuthenticated = authenticated.asStateFlow()
    private val ui = MutableStateFlow(AniListAuthUiState())
    val state = ui.asStateFlow()
    private val accountChanges = MutableStateFlow(0L)
    val changes = accountChanges.asStateFlow()

    override val accountGeneration: Long get() = synchronized(lock) { generation }

    override fun ensureLoaded() = synchronized(lock) {
        loadActive()
        if (stored.session?.isValid(now()) == false) {
            replace(stored.copy(session = null), invalidate = true)
            publish(failed = true)
        }
    }

    override fun onProfileChanged() = ensureLoaded()

    override fun clearLocalState() = synchronized(lock) {
        profileId = null
        stored = AniListStoredAuth()
        invalidate()
        publish()
    }

    override fun removeStoredProfile(profileId: Int) = synchronized(lock) {
        AniListAuthPersistence.write(profileId, null)
        if (this.profileId == profileId) clearLocalState()
    }

    fun saveClientId(clientId: String) = synchronized(lock) {
        ensureLoaded()
        val sanitized = clientId.filter { it in '0'..'9' }.take(10)
        if (sanitized != stored.clientId) {
            replace(stored.copy(clientId = sanitized), invalidate = false)
            publish()
        }
    }

    fun setSetupMode(setupMode: AniListSetupMode) = synchronized(lock) {
        ensureLoaded()
        if (setupMode != stored.setupMode) {
            replace(stored.copy(setupMode = setupMode), invalidate = false)
            publish()
        }
    }

    fun connect(clientId: String): String? = synchronized(lock) {
        ensureLoaded()
        val id = normalizedClientId(clientId) ?: return@synchronized null
        val pending = AniListPending(startedAt = now())
        replace(stored.copy(clientId = id, pending = pending), invalidate = true)
        publish()
        authorizeUrl(id)
    }

    fun pendingAuthorizationUrl(): String? = synchronized(lock) {
        ensureLoaded()
        if (stored.pending == null) return@synchronized null
        val id = normalizedClientId(stored.clientId) ?: return@synchronized null
        authorizeUrl(id)
    }

    private fun normalizedClientId(clientId: String): String? =
        clientId.trim().takeIf { it.toIntOrNull()?.let { value -> value > 0 } == true }

    // AniList's implicit grant endpoint rejects redirect_uri and state with unsupported_grant_type.
    private fun authorizeUrl(clientId: String): String = buildAniListAuthorizeUrl(clientId)

    fun cancel() = synchronized(lock) {
        ensureLoaded()
        replace(stored.copy(pending = null), invalidate = true)
        publish()
    }

    fun disconnect() = synchronized(lock) {
        ensureLoaded()
        replace(stored.copy(session = null, pending = null), invalidate = true)
        publish()
    }

    override fun handleAuthCallback(url: String): Boolean {
        if (url.substringBefore('#').substringBefore('?') != ANILIST_REDIRECT_URI) return false
        val authorization = synchronized(lock) {
            ensureLoaded()
            val pending = stored.pending ?: return true
            if (now() - pending.startedAt !in 0..AUTHORIZATION_TIMEOUT_MS) {
                replace(stored.copy(pending = null), invalidate = true)
                publish(failed = true)
                return true
            }
            val callback = parseAniListCallback(url, pending.state)
            if (callback == null) {
                replace(stored.copy(pending = null), invalidate = true)
                publish(failed = true)
                return true
            }
            replace(stored.copy(pending = null), invalidate = true)
            publish(connecting = true)
            Triple(requireNotNull(profileId), generation, callback)
        }
        completeAuthorization(authorization.first, authorization.second, authorization.third)
        return true
    }

    fun submitManualToken(rawInput: String, clientId: String = ""): Boolean {
        val callback = parseAniListManualInput(rawInput) ?: return false
        val authorization = synchronized(lock) {
            ensureLoaded()
            val updatedClientId = normalizedClientId(clientId) ?: stored.clientId
            replace(stored.copy(clientId = updatedClientId, pending = null), invalidate = true)
            publish(connecting = true)
            Triple(requireNotNull(profileId), generation, callback)
        }
        completeAuthorization(authorization.first, authorization.second, authorization.third)
        return true
    }

    private fun completeAuthorization(profile: Int, attempt: Long, callback: AniListCallback) {
        scope.launch {
            try {
                val user = AniListApi.viewer(callback.token)
                val session = AniListSession(callback.token, user, callback.expiresIn?.let { now() + it * 1_000 })
                synchronized(lock) {
                    if (profileId == profile && ProfileRepository.activeProfileId == profile && generation == attempt) {
                        replace(stored.copy(session = session), invalidate = true)
                        publish()
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                synchronized(lock) {
                    if (profileId == profile && generation == attempt) publish(failed = true)
                }
            }
        }
    }

    fun account(): AniListAccount? = synchronized(lock) {
        ensureLoaded()
        stored.session?.let { AniListAccount(requireNotNull(profileId), generation, it) }
    }

    fun isCurrent(account: AniListAccount): Boolean = synchronized(lock) {
        profileId == account.profileId && ProfileRepository.activeProfileId == account.profileId &&
            generation == account.generation
    }

    fun invalidateSession(account: AniListAccount) = synchronized(lock) {
        if (isCurrent(account)) {
            disconnect()
            publish(failed = true)
        }
    }

    private fun loadActive() {
        val active = ProfileRepository.activeProfileId
        if (profileId == active) return
        profileId = active
        stored = runCatching {
            AniListAuthPersistence.read(active)?.let { json.decodeFromString<AniListStoredAuth>(it) }
        }.getOrNull() ?: AniListStoredAuth()
        invalidate()
        publish()
    }

    private fun replace(next: AniListStoredAuth, invalidate: Boolean) {
        AniListAuthPersistence.write(requireNotNull(profileId), json.encodeToString(next))
        stored = next
        if (invalidate) invalidate()
    }

    private fun invalidate() {
        generation++
        accountChanges.value = generation
    }

    private fun publish(connecting: Boolean = false, failed: Boolean = false) {
        authenticated.value = stored.session != null
        ui.value = AniListAuthUiState(
            clientId = stored.clientId,
            setupMode = stored.setupMode,
            username = stored.session?.user?.name,
            awaitingApproval = stored.pending != null,
            connecting = connecting,
            failed = failed,
        )
    }

    private fun now(): Long = Clock.System.now().toEpochMilliseconds()
}
