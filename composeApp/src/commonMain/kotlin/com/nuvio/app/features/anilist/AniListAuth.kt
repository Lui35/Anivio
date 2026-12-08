package com.nuvio.app.features.anilist

import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.simkl.SimklPkceCrypto
import com.nuvio.app.features.simkl.base64UrlWithoutPadding
import com.nuvio.app.features.simkl.constantTimeEquals
import com.nuvio.app.features.tracking.TrackingAuthProvider
import com.nuvio.app.features.tracking.TrackingCapability
import com.nuvio.app.features.tracking.TrackingProviderDescriptor
import com.nuvio.app.features.tracking.TrackingProviderId
import io.ktor.http.encodeURLParameter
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
private const val AUTHORIZATION_TIMEOUT_MS = 10 * 60 * 1_000L

internal class AniListCallback(val token: String, val expiresIn: Long?)

internal fun parseAniListCallback(url: String, expectedState: String): AniListCallback? {
    if (url.substringBefore('#') != ANILIST_REDIRECT_URI) return null
    val parameters = runCatching { parseQueryString(url.substringAfter('#', "")) }.getOrNull() ?: return null
    val state = parameters.getAll("state")?.singleOrNull() ?: return null
    if (expectedState.isBlank() || !constantTimeEquals(expectedState, state)) return null
    val token = parameters.getAll("access_token")?.singleOrNull() ?: return null
    if (token.length !in 16..8192 || !token.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it in "._-" }) return null
    return AniListCallback(token, parameters["expires_in"]?.toLongOrNull()?.takeIf { it in 1..63_072_000 })
}

@Serializable
internal class AniListSession(val token: String, val user: AniListUser, val expiresAt: Long? = null) {
    fun isValid(now: Long): Boolean = expiresAt == null || expiresAt > now
}

@Serializable
private data class AniListPending(val state: String, val startedAt: Long)

@Serializable
private data class AniListStoredAuth(
    val clientId: String = DEFAULT_ANILIST_CLIENT_ID,
    val pending: AniListPending? = null,
    val session: AniListSession? = null,
)

internal data class AniListAuthUiState(
    val clientId: String = DEFAULT_ANILIST_CLIENT_ID,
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

    fun connect(clientId: String): String? = synchronized(lock) {
        ensureLoaded()
        val id = clientId.trim().takeIf { it.toIntOrNull()?.let { value -> value > 0 } == true }
            ?: return@synchronized null
        val pending = AniListPending(SimklPkceCrypto.secureRandomBytes(32).base64UrlWithoutPadding(), now())
        replace(stored.copy(clientId = id, pending = pending), invalidate = true)
        publish()
        "https://anilist.co/api/v2/oauth/authorize?client_id=$id&response_type=token" +
            "&redirect_uri=${ANILIST_REDIRECT_URI.encodeURLParameter()}&state=${pending.state.encodeURLParameter()}"
    }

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
                cancel()
                publish(failed = true)
                return true
            }
            val callback = parseAniListCallback(url, pending.state) ?: return true
            replace(stored.copy(pending = null), invalidate = true)
            publish(connecting = true)
            Triple(requireNotNull(profileId), generation, callback)
        }
        scope.launch {
            val (profile, attempt, callback) = authorization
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
        return true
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
        ui.value = AniListAuthUiState(stored.clientId, stored.session?.user?.name, stored.pending != null, connecting, failed)
    }

    private fun now(): Long = Clock.System.now().toEpochMilliseconds()
}
