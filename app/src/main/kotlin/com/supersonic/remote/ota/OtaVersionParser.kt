package com.supersonic.remote.ota

import kotlinx.serialization.Serializable

enum class OtaKind { APP, ROM }

data class SemVer(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val raw: String,
) : Comparable<SemVer> {
    override fun compareTo(other: SemVer): Int {
        if (major != other.major) return major.compareTo(other.major)
        if (minor != other.minor) return minor.compareTo(other.minor)
        return patch.compareTo(other.patch)
    }

    override fun toString(): String = "$major.$minor.$patch"
}

data class RomVersion(
    val date: Int,
    val revision: Int = 0,
    val raw: String,
) : Comparable<RomVersion> {
    override fun compareTo(other: RomVersion): Int {
        if (date != other.date) return date.compareTo(other.date)
        return revision.compareTo(other.revision)
    }

    override fun toString(): String = if (revision > 0) "$date-$revision" else date.toString()
}

@Serializable
data class GithubReleaseDto(
    val tag_name: String = "",
    val name: String? = null,
    val body: String? = null,
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    val published_at: String? = null,
    val assets: List<GithubAssetDto> = emptyList(),
)

@Serializable
data class GithubAssetDto(
    val name: String = "",
    val size: Long = 0L,
    val browser_download_url: String = "",
    val digest: String? = null,
)

data class OtaReleaseCandidate(
    val kind: OtaKind,
    val tagName: String,
    val versionLabel: String,
    val title: String,
    val notes: String,
    val publishedAt: String?,
    val assetName: String,
    val assetUrl: String,
    val assetSizeBytes: Long,
    val sha256AssetUrl: String?,
    val inlineSha256: String?,
    val isNewer: Boolean,
)

object OtaVersionParser {
    private val SEMVER_REGEX = Regex("""^[vV]?(\d+)\.(\d+)\.(\d+)(?:[-+].*)?$""")
    private val ROM_VERSION_REGEX = Regex("""^(\d{8})(?:[.-](\d+))?$""")
    private val HEX_64_REGEX = Regex("""^[0-9a-fA-F]{64}$""")
    private val SAFE_FILENAME_REGEX = Regex("""^[A-Za-z0-9._-]+$""")

    fun parseSemVer(raw: String): SemVer? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("rom-", ignoreCase = true)) return null
        val match = SEMVER_REGEX.matchEntire(trimmed) ?: return null
        val major = match.groupValues[1].toIntOrNull() ?: return null
        val minor = match.groupValues[2].toIntOrNull() ?: return null
        val patch = match.groupValues[3].toIntOrNull() ?: return null
        return SemVer(major, minor, patch, trimmed)
    }

    fun parseRomVersion(raw: String): RomVersion? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val stripped = if (trimmed.startsWith("rom-", ignoreCase = true)) {
            trimmed.substring(4)
        } else {
            trimmed
        }
        val match = ROM_VERSION_REGEX.matchEntire(stripped) ?: return null
        val date = match.groupValues[1].toIntOrNull() ?: return null
        val revision = match.groupValues[2].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 0
        return RomVersion(date, revision, trimmed)
    }

    fun parseSha256(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("sha256:", ignoreCase = true)) {
            val candidate = trimmed.substring(7).trim()
            return if (HEX_64_REGEX.matches(candidate)) candidate.lowercase() else null
        }
        val firstToken = trimmed.lineSequence()
            .firstOrNull { it.isNotBlank() }
            ?.trim()
            ?.split(Regex("""\s+"""))
            ?.firstOrNull()
            .orEmpty()
        return if (HEX_64_REGEX.matches(firstToken)) firstToken.lowercase() else null
    }

    fun selectLatestAppRelease(
        releases: List<GithubReleaseDto>,
        installedApp: SemVer?,
    ): OtaReleaseCandidate? {
        var bestVer: SemVer? = null
        var bestCandidate: OtaReleaseCandidate? = null

        for (release in releases) {
            if (release.draft || release.prerelease) continue
            val ver = parseSemVer(release.tag_name) ?: continue
            val apkAsset = release.assets
                .filter { it.name.endsWith(".apk", ignoreCase = true) && it.browser_download_url.isNotBlank() }
                .sortedByDescending { it.name.equals("SupersonicRemote.apk", ignoreCase = true) }
                .firstOrNull() ?: continue

            if (bestVer == null || ver > bestVer) {
                bestVer = ver
                val shaAsset = findSha256Asset(release.assets, apkAsset.name)
                bestCandidate = OtaReleaseCandidate(
                    kind = OtaKind.APP,
                    tagName = release.tag_name,
                    versionLabel = ver.toString(),
                    title = release.name?.takeIf { it.isNotBlank() } ?: release.tag_name,
                    notes = release.body?.trim().orEmpty(),
                    publishedAt = release.published_at,
                    assetName = apkAsset.name,
                    assetUrl = apkAsset.browser_download_url,
                    assetSizeBytes = apkAsset.size,
                    sha256AssetUrl = shaAsset?.browser_download_url,
                    inlineSha256 = parseSha256(apkAsset.digest),
                    isNewer = installedApp == null || ver > installedApp,
                )
            }
        }
        return bestCandidate
    }

    fun selectLatestRomRelease(
        releases: List<GithubReleaseDto>,
        installedRom: RomVersion?,
    ): OtaReleaseCandidate? {
        var bestVer: RomVersion? = null
        var bestCandidate: OtaReleaseCandidate? = null

        for (release in releases) {
            if (release.draft || release.prerelease) continue
            if (!release.tag_name.startsWith("rom-", ignoreCase = true)) continue
            val ver = parseRomVersion(release.tag_name) ?: continue
            val zipAsset = release.assets.firstOrNull {
                it.name.endsWith(".zip", ignoreCase = true) && it.browser_download_url.isNotBlank()
            } ?: continue

            if (bestVer == null || ver > bestVer) {
                bestVer = ver
                val shaAsset = findSha256Asset(release.assets, zipAsset.name)
                bestCandidate = OtaReleaseCandidate(
                    kind = OtaKind.ROM,
                    tagName = release.tag_name,
                    versionLabel = ver.toString(),
                    title = release.name?.takeIf { it.isNotBlank() } ?: release.tag_name,
                    notes = release.body?.trim().orEmpty(),
                    publishedAt = release.published_at,
                    assetName = zipAsset.name,
                    assetUrl = zipAsset.browser_download_url,
                    assetSizeBytes = zipAsset.size,
                    sha256AssetUrl = shaAsset?.browser_download_url,
                    inlineSha256 = parseSha256(zipAsset.digest),
                    isNewer = installedRom == null || ver > installedRom,
                )
            }
        }
        return bestCandidate
    }

    fun sanitizeZipFileName(name: String): String {
        val base = name.substringAfterLast('/').substringAfterLast('\\').trim()
        require(base.isNotEmpty() && SAFE_FILENAME_REGEX.matches(base) && base.endsWith(".zip", ignoreCase = true)) {
            "Unsafe or invalid ROM zip filename: $name"
        }
        return base
    }

    fun buildOpenRecoveryScript(zipFileName: String): String {
        val safeName = sanitizeZipFileName(zipFileName)
        return "install /sdcard/Download/$safeName\nwipe dalvik\n"
    }

    private fun findSha256Asset(assets: List<GithubAssetDto>, targetName: String): GithubAssetDto? {
        val lowerTarget = targetName.lowercase()
        return assets.firstOrNull { asset ->
            val lower = asset.name.lowercase()
            asset.browser_download_url.isNotBlank() &&
                (lower == "$lowerTarget.sha256" || lower == "$lowerTarget.sha256sum")
        }
    }
}
