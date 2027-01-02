package dev.bitsbots.tldh.updates

/** @param sdk API level of this phone; releases that need a higher one are never offered. */
class StableReleaseSelector(private val sdk: Int = Int.MAX_VALUE) {
    fun select(currentVersion: String, releases: List<GitHubRelease>): StableUpdate? = choose(currentVersion, releases).update

    fun choose(currentVersion: String, releases: List<GitHubRelease>): UpdateChoice {
        val current = SemVer.parse(currentVersion.substringBefore('-')) ?: return UpdateChoice(null, null)
        val stable = releases.filterNot { it.draft || it.prerelease || it.yanked }
        val (fitting, others) = stable
            .mapNotNull { release -> updateFrom(release)?.let { release to it } }
            .filter { (_, update) -> update.version > current }
            // Releases from before this was written down install on every Android version the app runs on.
            .partition { (release, _) -> (release.minSdk ?: 0) <= sdk }
        val update = fitting.map { it.second }.maxByOrNull { it.version }
        val newer = others.maxOfOrNull { it.second.version }
        return UpdateChoice(
            update,
            newer?.takeIf { update == null || it > update.version },
            unclear = update == null && newer == null && stable.any { release -> release.incomplete && SemVer.parse(release.tagName)?.let { it > current } == true }
        )
    }

    private fun updateFrom(release: GitHubRelease): StableUpdate? {
        val version = SemVer.parse(release.tagName) ?: return null
        val preferredName = "tldh-${version}.apk"
        val apk = release.assets.firstOrNull { asset ->
            asset.name.equals(preferredName, ignoreCase = true) &&
                !asset.sha256.isNullOrBlank()
        } ?: release.assets.firstOrNull { asset ->
            asset.name.equals("tldh.apk", ignoreCase = true) &&
                !asset.sha256.isNullOrBlank()
        } ?: return null
        return StableUpdate(version = version, apk = apk, sourceTag = release.tagName)
    }
}
