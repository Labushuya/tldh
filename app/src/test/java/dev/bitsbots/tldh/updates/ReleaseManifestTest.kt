package dev.bitsbots.tldh.updates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Releases that need a newer Android than the phone has. */
class ReleaseManifestTest {
    private fun release(version: String, minSdk: Int?) = GitHubRelease(
        "v$version",
        draft = false,
        prerelease = false,
        assets = listOf(ReleaseAsset("tldh-$version.apk", "https://example.invalid/$version", sha256 = "abc", sizeBytes = 1)),
        minSdk = minSdk
    )

    private fun choose(sdk: Int, vararg releases: GitHubRelease) = StableReleaseSelector(sdk).choose("0.8.0", releases.toList())

    @Test
    fun offersTheNewestVersionThatInstallsHere() {
        val releases = arrayOf(release("0.9.0", 29), release("1.1.0", 33), release("1.0.0", 31))
        assertEquals(SemVer(1, 1, 0), choose(33, *releases).update?.version)
        assertNull(choose(33, *releases).needsNewerAndroid)
        assertEquals(SemVer(1, 0, 0), choose(32, *releases).update?.version)
        assertEquals(SemVer(1, 1, 0), choose(32, *releases).needsNewerAndroid)
        assertEquals(SemVer(0, 9, 0), choose(29, *releases).update?.version)
    }

    @Test
    fun saysSoIfEveryNewerVersionNeedsANewerAndroid() {
        val choice = choose(29, release("0.8.0", 29), release("0.9.0", 31))
        assertNull(choice.update)
        assertEquals(SemVer(0, 9, 0), choice.needsNewerAndroid)
        assertEquals(UpdateChoice(null, null), choose(29, release("0.8.0", 31)))
    }

    @Test
    fun aReleaseThatDoesNotSayIsOfferedAsBefore() {
        assertEquals(SemVer(0, 9, 0), choose(29, release("0.9.0", null)).update?.version)
    }

    @Test
    fun readsTheFieldFromTheManifest() {
        assertEquals(29, ReleaseManifest.minSdk("""{"version":"0.9.0","minSdk":29,"targetSdk":36}"""))
        listOf("""{"version":"0.9.0"}""", """{"minSdk":"new"}""", """{"minSdk":0}""", "not json", "").forEach { assertNull(it, ReleaseManifest.minSdk(it)) }
    }
}
