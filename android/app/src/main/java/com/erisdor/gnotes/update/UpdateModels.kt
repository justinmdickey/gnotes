package com.erisdor.gnotes.update

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

/** One Forgejo release that carries an installable APK and its checksum file. */
data class ReleaseInfo(
    val tag: String,
    val version: String,
    val apkName: String,
    val apkUrl: String,
    val apkSize: Long,
    /** URL of the `.sha256` asset; null when the release has none (the app then refuses to install). */
    val sha256Url: String?,
    val notes: String,
)

/**
 * Parses Forgejo's `GET /repos/{owner}/{repo}/releases` by hand (no reflection, so R8 cannot break it). This repo also
 * publishes server releases (`v1.2.3`), so only `android-v*` tags count. Returns null when no release qualifies.
 */
object ReleaseParser {
    const val TAG_PREFIX = "android-v"

    fun parseList(json: String): ReleaseInfo? {
        val list = runCatching { Json.parseToJsonElement(json) as? JsonArray }.getOrNull() ?: return null
        return list.mapNotNull { (it as? JsonObject)?.let(::parseRelease) }
            .filter { Versions.parse(it.version) != null }
            .maxWithOrNull { a, b -> if (Versions.isNewer(a.version, b.version)) 1 else if (Versions.isNewer(b.version, a.version)) -1 else 0 }
    }

    /** One release object; null when it is a draft or prerelease, not an Android tag, or has no `gnotes-*.apk` asset. */
    fun parse(json: String): ReleaseInfo? =
        (runCatching { Json.parseToJsonElement(json) as? JsonObject }.getOrNull())?.let(::parseRelease)

    private fun parseRelease(root: JsonObject): ReleaseInfo? {
        if (root.bool("draft") || root.bool("prerelease")) return null
        val tag = root.str("tag_name")?.takeIf { it.startsWith(TAG_PREFIX) } ?: return null
        val assets = (root["assets"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        val apk = assets.firstOrNull { val n = it.str("name").orEmpty(); n.startsWith("gnotes-") && n.endsWith(".apk") } ?: return null
        val apkName = apk.str("name") ?: return null
        val url = apk.str("browser_download_url") ?: return null
        val sha = assets.firstOrNull { it.str("name") == "$apkName.sha256" }?.str("browser_download_url")
        return ReleaseInfo(
            tag = tag, version = tag.removePrefix(TAG_PREFIX), apkName = apkName, apkUrl = url,
            apkSize = (apk["size"] as? JsonPrimitive)?.longOrNull ?: -1, sha256Url = sha, notes = root.str("body").orEmpty(),
        )
    }

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    private fun JsonObject.bool(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull == "true"
}

/** `major.minor.patch` comparison; anything after `-` or `+` is ignored, a missing part is 0. */
object Versions {
    fun parse(v: String): List<Int>? {
        val core = v.trim().removePrefix("v").substringBefore('-').substringBefore('+')
        val parts = core.split('.')
        if (parts.isEmpty() || parts.size > 4) return null
        return parts.map { it.toIntOrNull() ?: return null }
    }

    fun isNewer(candidate: String, current: String): Boolean {
        val a = parse(candidate) ?: return false
        val b = parse(current) ?: return false
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }
}

/** The `.sha256` asset: `<64 hex>  <file name>` (sha256sum output) or the bare hex. */
object Checksum {
    private val HEX = Regex("^[0-9a-fA-F]{64}$")

    fun parse(text: String, fileName: String): String? {
        for (line in text.lineSequence()) {
            val t = line.trim()
            if (t.isEmpty()) continue
            val hash = t.substringBefore(' ').substringBefore('\t')
            if (!HEX.matches(hash)) continue
            val name = t.removePrefix(hash).trim().removePrefix("*")
            if (name.isEmpty() || name == fileName) return hash.lowercase()
        }
        return null
    }
}

/** Why an update step failed, in words the Settings screen can show. */
class UpdateException(val kind: Kind, message: String) : Exception(message) {
    companion object { const val UNREACHABLE = "Can't reach the update server" }

    enum class Kind { Network, NoChecksum, ChecksumMismatch, SizeMismatch, UntrustedHost, Auth, Install }
}

/** What the updater is doing; the Update section of Settings renders this. */
sealed interface UpdateState {
    /** Debug builds have another application id: a release APK would install beside them, not over them. */
    data object Disabled : UpdateState
    data object Idle : UpdateState
    /** The release server wants sign-in to read (even a public repository). [rejected]: a token is saved but was refused. */
    data class NeedsToken(val rejected: Boolean) : UpdateState
    data object Checking : UpdateState
    data class UpToDate(val checkedAtMillis: Long) : UpdateState
    data class Available(val info: ReleaseInfo) : UpdateState
    data class Downloading(val info: ReleaseInfo, val done: Long, val total: Long) : UpdateState
    data class NeedsInstallPermission(val info: ReleaseInfo) : UpdateState
    data class Installing(val info: ReleaseInfo) : UpdateState
    /** Android is waiting for the user's confirmation tap; the confirm screen is held until the app is in front (or a notification is tapped). */
    data class AwaitingConfirmation(val info: ReleaseInfo) : UpdateState
    data class Failed(val message: String, val info: ReleaseInfo? = null) : UpdateState
}

/** The release on offer from the moment it is found until it is installed: the dot on the Settings entry shows while there is one. */
val UpdateState.offered: ReleaseInfo?
    get() = when (this) {
        is UpdateState.Available -> info
        is UpdateState.Downloading -> info
        is UpdateState.NeedsInstallPermission -> info
        is UpdateState.Installing -> info
        is UpdateState.AwaitingConfirmation -> info
        is UpdateState.Failed -> info
        else -> null
    }
