package com.nuvio.app.features.addons

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

const val ADDON_BUNDLE_PREFIX = "anivio-addons://v1:"

@Serializable
data class AddonBundleEntry(
    val url: String,
    val name: String? = null,
    val enabled: Boolean = true,
    val order: Int? = null,
)

@Serializable
data class AddonBundle(
    val version: Int = 1,
    val addons: List<AddonBundleEntry> = emptyList(),
)

enum class AddonImportMode {
    MERGE,
    REPLACE,
}

data class AddonBundleParseResult(
    val entries: List<AddonBundleEntry>,
    val skippedCount: Int = 0,
    val format: String = "bundle",
    val errorMessage: String? = null,
) {
    val isValid: Boolean
        get() = errorMessage == null && entries.isNotEmpty()
}

data class AddonBundleImportSummary(
    val addedCount: Int,
    val updatedCount: Int,
    val skippedExistingCount: Int,
    val totalAfterImport: Int,
    val errorMessage: String? = null,
)

private val bundleJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

@OptIn(ExperimentalEncodingApi::class)
private val urlSafeBase64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

internal fun buildAddonBundle(addons: List<ManagedAddon>): AddonBundle =
    AddonBundle(
        version = 1,
        addons = addons
            .distinctBy { it.manifestUrl }
            .mapIndexed { index, addon ->
                AddonBundleEntry(
                    url = addon.manifestUrl,
                    name = addon.userSetName?.takeIf { it.isNotBlank() }
                        ?: addon.manifest?.name?.takeIf { it.isNotBlank() },
                    enabled = addon.enabled,
                    order = index,
                )
            },
    )

@OptIn(ExperimentalEncodingApi::class)
internal fun encodeAddonBundle(addons: List<ManagedAddon>): String {
    val payload = bundleJson.encodeToString(buildAddonBundle(addons))
    return ADDON_BUNDLE_PREFIX + urlSafeBase64.encode(payload.encodeToByteArray())
}

@OptIn(ExperimentalEncodingApi::class)
internal fun encodeAddonBundleJson(addons: List<ManagedAddon>): String =
    bundleJson.encodeToString(buildAddonBundle(addons))

internal fun isLikelyAddonBundleInput(raw: String): Boolean {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return false
    return trimmed.startsWith(ADDON_BUNDLE_PREFIX, ignoreCase = true) ||
        trimmed.startsWith("{") ||
        trimmed.startsWith("[") ||
        trimmed.contains('\n') ||
        trimmed.contains('\r')
}

@OptIn(ExperimentalEncodingApi::class)
internal fun parseAddonBundleInput(raw: String): AddonBundleParseResult {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) {
        return AddonBundleParseResult(
            entries = emptyList(),
            errorMessage = "Paste an add-on bundle or manifest URLs first.",
        )
    }

    if (trimmed.startsWith(ADDON_BUNDLE_PREFIX, ignoreCase = true)) {
        val encoded = trimmed.substring(ADDON_BUNDLE_PREFIX.length).trim()
            .replace("\n", "")
            .replace("\r", "")
            .replace(" ", "")
        if (encoded.isEmpty()) {
            return AddonBundleParseResult(
                entries = emptyList(),
                format = "bundle",
                errorMessage = "This add-on bundle string is empty.",
            )
        }
        val decoded = runCatching {
            val normalized = encoded.trimEnd('=')
            urlSafeBase64.decode(normalized).decodeToString()
        }.getOrElse {
            return AddonBundleParseResult(
                entries = emptyList(),
                format = "bundle",
                errorMessage = "Could not decode add-on bundle. Make sure the whole text was copied.",
            )
        }
        return parseJsonBundle(decoded, format = "bundle")
    }

    if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
        return parseJsonBundle(trimmed, format = "json")
    }

    return parseUrlList(trimmed)
}

private fun parseJsonBundle(jsonText: String, format: String): AddonBundleParseResult {
    val element = runCatching { bundleJson.parseToJsonElement(jsonText) }.getOrElse {
        return AddonBundleParseResult(
            entries = emptyList(),
            format = format,
            errorMessage = "Invalid JSON add-on bundle.",
        )
    }

    val rawItems: List<Any?> = when (element) {
        is JsonObject -> {
            val list = element["addons"]?.takeIf { it is JsonArray }?.jsonArray
                ?: return AddonBundleParseResult(
                    entries = emptyList(),
                    format = format,
                    errorMessage = "Bundle JSON is missing an 'addons' list.",
                )
            list.toList()
        }
        is JsonArray -> element.toList()
        else -> return AddonBundleParseResult(
            entries = emptyList(),
            format = format,
            errorMessage = "Unsupported bundle JSON format.",
        )
    }

    val seen = linkedMapOf<String, AddonBundleEntry>()
    var skipped = 0
    rawItems.forEachIndexed { idx, item ->
        val parsed = when (item) {
            is JsonPrimitive -> item.contentOrNull?.let { rawUrl ->
                normalizeBundleManifestUrl(rawUrl)?.let { normalizedUrl ->
                    AddonBundleEntry(url = normalizedUrl, enabled = true, order = idx)
                }
            }
            is JsonObject -> {
                val rawUrl = (item["url"] ?: item["manifestUrl"] ?: item["transportUrl"])
                    ?.jsonPrimitive?.contentOrNull
                val normalizedUrl = rawUrl?.let(::normalizeBundleManifestUrl)
                if (normalizedUrl == null) {
                    null
                } else {
                    val name = item["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    val enabled = item["enabled"]?.jsonPrimitive?.booleanOrNull ?: true
                    val order = item["order"]?.jsonPrimitive?.intOrNull ?: idx
                    AddonBundleEntry(
                        url = normalizedUrl,
                        name = name,
                        enabled = enabled,
                        order = order,
                    )
                }
            }
            else -> null
        }

        if (parsed == null) {
            skipped++
        } else if (!seen.containsKey(parsed.url)) {
            seen[parsed.url] = parsed
        }
    }

    val entries = seen.values
        .sortedBy { it.order ?: Int.MAX_VALUE }
        .mapIndexed { index, entry -> entry.copy(order = index) }

    return if (entries.isEmpty()) {
        AddonBundleParseResult(
            entries = emptyList(),
            skippedCount = skipped,
            format = format,
            errorMessage = "No valid add-on URLs were found in this bundle.",
        )
    } else {
        AddonBundleParseResult(
            entries = entries,
            skippedCount = skipped,
            format = format,
        )
    }
}

private fun parseUrlList(raw: String): AddonBundleParseResult {
    val tokens = raw.lines()
        .flatMap { line -> line.split(',') }
        .map(String::trim)
        .filter { it.isNotEmpty() && !it.startsWith("#") }

    val seen = linkedMapOf<String, AddonBundleEntry>()
    var skipped = 0
    tokens.forEachIndexed { idx, token ->
        val normalized = normalizeBundleManifestUrl(token)
        if (normalized == null) {
            skipped++
        } else if (!seen.containsKey(normalized)) {
            seen[normalized] = AddonBundleEntry(url = normalized, enabled = true, order = idx)
        }
    }
    val entries = seen.values.mapIndexed { index, entry -> entry.copy(order = index) }
    return if (entries.isEmpty()) {
        AddonBundleParseResult(
            entries = emptyList(),
            skippedCount = skipped,
            format = "urls",
            errorMessage = "No valid add-on URLs were found.",
        )
    } else {
        AddonBundleParseResult(
            entries = entries,
            skippedCount = skipped,
            format = "urls",
        )
    }
}

internal fun normalizeBundleManifestUrl(rawUrl: String): String? {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty() || trimmed.any(Char::isWhitespace)) return null

    val withScheme = when {
        trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true) -> trimmed
        trimmed.startsWith("stremio://", ignoreCase = true) -> "https://${trimmed.substring(10)}"
        else -> {
            // Bare domain must look like a host (contains a dot or localhost / IP)
            val hostPart = trimmed.substringBefore('/').substringBefore('?').substringBefore(':')
            if (!hostPart.contains('.') && !hostPart.equals("localhost", ignoreCase = true)) {
                return null
            }
            "https://$trimmed"
        }
    }

    val withoutFragment = withScheme.substringBefore('#')
    val schemeSep = withoutFragment.indexOf("://")
    if (schemeSep <= 0) return null
    val afterScheme = withoutFragment.substring(schemeSep + 3)
    val hostPort = afterScheme.substringBefore('/').substringBefore('?')
    if (hostPort.isBlank() || hostPort.contains('@')) return null

    val query = withoutFragment.substringAfter('?', "")
    val path = withoutFragment.substringBefore('?').trimEnd('/')
    val manifestPath = if (path.endsWith("/manifest.json", ignoreCase = true)) {
        path
    } else {
        "$path/manifest.json"
    }
    return if (query.isEmpty()) manifestPath else "$manifestPath?$query"
}
