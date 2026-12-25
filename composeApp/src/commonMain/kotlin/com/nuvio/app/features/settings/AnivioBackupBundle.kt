package com.nuvio.app.features.settings

import com.nuvio.app.core.ui.AppTheme
import com.nuvio.app.features.addons.AddonBundleEntry
import com.nuvio.app.features.addons.AddonImportMode
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.parseAddonBundleInput
import com.nuvio.app.features.anilist.AniListAuth
import com.nuvio.app.features.pccompanion.PcCompanionBitrateOption
import com.nuvio.app.features.pccompanion.PcCompanionPreset
import com.nuvio.app.features.pccompanion.PcCompanionRepository
import com.nuvio.app.features.pccompanion.PcCompanionResolution
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.player.skip.AutoSkipSegmentType
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

const val ANIVIO_BACKUP_PREFIX = "anivio-backup://v1:"

@Serializable
data class AnivioBackupAppearance(
    val theme: String = "white",
    val amoled: Boolean = false,
    val animeMode: Boolean = true,
    val navBarStyle: String = "adaptive",
    val navBarGlow: Boolean = true,
)

@Serializable
data class AnivioBackupAniList(
    val clientId: String = "",
    val token: String = "",
    val username: String = "",
)

@Serializable
data class AnivioBackupPcSettings(
    val preset: String = "BALANCED",
    val resolution: String = "P2160",
    val bitrate: String = "AUTO",
    val autoEnhanceAnime: Boolean = false,
)

@Serializable
data class AnivioBackupSkipSettings(
    val skipIntroEnabled: Boolean = true,
    val autoSkipTypes: List<String> = emptyList(),
    val animeSkipEnabled: Boolean = false,
    val animeSkipClientId: String = "",
    val introDbApiKey: String = "",
)

@Serializable
data class AnivioBackupBundle(
    val version: Int = 1,
    val addons: List<AddonBundleEntry> = emptyList(),
    val appearance: AnivioBackupAppearance = AnivioBackupAppearance(),
    val anilist: AnivioBackupAniList = AnivioBackupAniList(),
    val pcCompanion: AnivioBackupPcSettings = AnivioBackupPcSettings(),
    val skip: AnivioBackupSkipSettings = AnivioBackupSkipSettings(),
)

data class AnivioBackupApplySummary(
    val addonsImported: Int,
    val themeApplied: Boolean,
    val anilistApplied: Boolean,
    val pcSettingsApplied: Boolean,
)

private val backupJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

@OptIn(ExperimentalEncodingApi::class)
private val backupBase64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

internal fun buildCurrentAnivioBackup(includeSecrets: Boolean = true): AnivioBackupBundle {
    ThemeSettingsRepository.ensureLoaded()
    AniListAuth.ensureLoaded()
    PlayerSettingsRepository.ensureLoaded()
    val pcState = PcCompanionRepository.snapshot()
    val alAccount = AniListAuth.account()
    val alUi = AniListAuth.state.value
    val playerState = PlayerSettingsRepository.uiState.value

    return AnivioBackupBundle(
        version = 1,
        addons = AddonRepository.exportAddonBundleEntries(),
        appearance = AnivioBackupAppearance(
            theme = ThemeSettingsRepository.selectedTheme.value.name.lowercase(),
            amoled = ThemeSettingsRepository.amoledEnabled.value,
            animeMode = ThemeSettingsRepository.animeMode.value,
            navBarStyle = ThemeSettingsRepository.navBarStyle.value.key,
            navBarGlow = ThemeSettingsRepository.navBarGlowEnabled.value,
        ),
        anilist = AnivioBackupAniList(
            clientId = alUi.clientId,
            token = if (includeSecrets) alAccount?.session?.token.orEmpty() else "",
            username = alUi.username.orEmpty(),
        ),
        pcCompanion = AnivioBackupPcSettings(
            preset = pcState.preset.wireKey,
            resolution = pcState.resolution.wireKey,
            bitrate = pcState.bitrate.name,
            autoEnhanceAnime = pcState.autoEnhanceAnime,
        ),
        skip = AnivioBackupSkipSettings(
            skipIntroEnabled = playerState.skipIntroEnabled,
            autoSkipTypes = playerState.autoSkipSegmentTypes.map { it.storedValue },
            animeSkipEnabled = playerState.animeSkipEnabled,
            animeSkipClientId = if (includeSecrets) playerState.animeSkipClientId else "",
            introDbApiKey = if (includeSecrets) playerState.introDbApiKey else "",
        ),
    )
}

@OptIn(ExperimentalEncodingApi::class)
internal fun encodeAnivioBackup(bundle: AnivioBackupBundle): String =
    ANIVIO_BACKUP_PREFIX + backupBase64.encode(backupJson.encodeToString(bundle).encodeToByteArray())

internal fun exportAnivioBackup(includeAniListToken: Boolean = true): String =
    encodeAnivioBackup(buildCurrentAnivioBackup(includeAniListToken))

@OptIn(ExperimentalEncodingApi::class)
internal fun parseAnivioBackup(raw: String): Result<AnivioBackupBundle> = runCatching {
    val trimmed = raw.trim()
    require(trimmed.isNotEmpty()) { "Backup text is empty." }

    if (trimmed.startsWith(ANIVIO_BACKUP_PREFIX, ignoreCase = true)) {
        val encoded = trimmed.substring(ANIVIO_BACKUP_PREFIX.length)
            .replace("\n", "")
            .replace("\r", "")
            .replace(" ", "")
            .trimEnd('=')
        val decoded = backupBase64.decode(encoded).decodeToString()
        backupJson.decodeFromString<AnivioBackupBundle>(decoded)
    } else if (trimmed.startsWith("{") && trimmed.contains("\"appearance\"")) {
        backupJson.decodeFromString<AnivioBackupBundle>(trimmed)
    } else {
        // Fallback: allow pasting an add-ons-only bundle cleanly
        val parsedAddons = parseAddonBundleInput(trimmed)
        require(parsedAddons.isValid) { parsedAddons.errorMessage ?: "Invalid Anivio backup." }
        AnivioBackupBundle(addons = parsedAddons.entries)
    }
}

internal suspend fun applyAnivioBackup(
    bundle: AnivioBackupBundle,
    addonMode: AddonImportMode = AddonImportMode.MERGE,
): AnivioBackupApplySummary {
    var addonsImported = 0
    if (bundle.addons.isNotEmpty()) {
        val res = AddonRepository.importAddonBundle(bundle.addons, addonMode)
        addonsImported = if (addonMode == AddonImportMode.REPLACE) res.totalAfterImport else res.addedCount
    }

    var themeApplied = false
    AppTheme.entries.firstOrNull { it.name.equals(bundle.appearance.theme, ignoreCase = true) }?.let { theme ->
        ThemeSettingsRepository.setTheme(theme)
        themeApplied = true
    }
    ThemeSettingsRepository.setAmoled(bundle.appearance.amoled)
    ThemeSettingsRepository.setAnimeMode(bundle.appearance.animeMode)
    ThemeSettingsRepository.setNavBarGlowEnabled(bundle.appearance.navBarGlow)

    var anilistApplied = false
    if (bundle.anilist.clientId.isNotBlank()) {
        AniListAuth.saveClientId(bundle.anilist.clientId)
        anilistApplied = true
    }
    if (bundle.anilist.token.isNotBlank()) {
        if (AniListAuth.submitManualToken(bundle.anilist.token, bundle.anilist.clientId)) {
            anilistApplied = true
        }
    }

    PcCompanionPreset.entries.firstOrNull { it.wireKey.equals(bundle.pcCompanion.preset, ignoreCase = true) }
        ?.let(PcCompanionRepository::setPreset)
    PcCompanionResolution.entries.firstOrNull { it.wireKey.equals(bundle.pcCompanion.resolution, ignoreCase = true) }
        ?.let(PcCompanionRepository::setResolution)
    PcCompanionBitrateOption.entries.firstOrNull { it.name.equals(bundle.pcCompanion.bitrate, ignoreCase = true) }
        ?.let(PcCompanionRepository::setBitrate)
    PcCompanionRepository.setAutoEnhanceAnime(bundle.pcCompanion.autoEnhanceAnime)

    // Restore Skip / IntroDB / Anime-Skip settings & API keys
    PlayerSettingsRepository.ensureLoaded()
    PlayerSettingsRepository.setSkipIntroEnabled(bundle.skip.skipIntroEnabled)
    PlayerSettingsRepository.setAnimeSkipEnabled(bundle.skip.animeSkipEnabled)
    if (bundle.skip.animeSkipClientId.isNotBlank()) {
        PlayerSettingsRepository.setAnimeSkipClientId(bundle.skip.animeSkipClientId)
    }
    if (bundle.skip.introDbApiKey.isNotBlank()) {
        PlayerSettingsRepository.setIntroDbApiKey(bundle.skip.introDbApiKey)
    }
    if (bundle.skip.autoSkipTypes.isNotEmpty()) {
        val enabledTypes = bundle.skip.autoSkipTypes.mapNotNull(AutoSkipSegmentType::fromStoredValue).toSet()
        AutoSkipSegmentType.entries.forEach { segType ->
            PlayerSettingsRepository.setAutoSkipSegmentTypeEnabled(segType, segType in enabledTypes)
        }
    }

    return AnivioBackupApplySummary(
        addonsImported = addonsImported,
        themeApplied = themeApplied,
        anilistApplied = anilistApplied,
        pcSettingsApplied = true,
    )
}
