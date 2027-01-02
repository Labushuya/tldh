package dev.bitsbots.tldh.updates

data class ReleaseAsset(
    val name: String,
    val downloadUrl: String,
    val sha256: String?,
    val sizeBytes: Long?
)

data class GitHubRelease(
    val tagName: String,
    val draft: Boolean,
    val prerelease: Boolean,
    val yanked: Boolean = false,
    val assets: List<ReleaseAsset>,
    /** Lowest Android version (API level) the APK installs on; null if the release does not say. */
    val minSdk: Int? = null,
    /** Its checksums could not be loaded right now, so it cannot be offered. */
    val incomplete: Boolean = false
)

/** What an update check found. */
data class UpdateChoice(
    /** The newest version that installs on this phone. */
    val update: StableUpdate?,
    /** Newer still, but not for this phone's Android version. */
    val needsNewerAndroid: SemVer?,
    /** Nothing was found, but there is a newer release that could not be looked at completely. */
    val unclear: Boolean = false
)

data class StableUpdate(
    val version: SemVer,
    val apk: ReleaseAsset,
    val sourceTag: String
)
