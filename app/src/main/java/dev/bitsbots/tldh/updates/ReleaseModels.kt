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
    val minSdk: Int? = null
)

/** What an update check found. */
data class UpdateChoice(
    /** The newest version that installs on this phone. */
    val update: StableUpdate?,
    /** Newer still, but not for this phone's Android version. */
    val needsNewerAndroid: SemVer?
)

data class StableUpdate(
    val version: SemVer,
    val apk: ReleaseAsset,
    val sourceTag: String
)
