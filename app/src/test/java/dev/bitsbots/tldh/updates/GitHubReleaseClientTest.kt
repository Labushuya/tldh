package dev.bitsbots.tldh.updates

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URL

/** The search for updates against an HTTP server on this machine; what is not served is an error 404. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GitHubReleaseClientTest {
    private val served = mutableMapOf<String, String>()
    private val requests = mutableListOf<String>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            val path = exchange.requestURI.path
            synchronized(requests) { requests += path }
            val body = served[path]?.toByteArray()
            exchange.sendResponseHeaders(if (body == null) 404 else 200, body?.size?.toLong() ?: -1)
            body?.let { exchange.responseBody.write(it) }
            exchange.close()
        }
    }
    private val address get() = "http://127.0.0.1:${server.address.port}"
    private val client = GitHubReleaseClient("someone/tldh") { URL(it.replace("https://api.github.com", address)).openConnection() as HttpURLConnection }

    @Before
    fun start() = server.start()

    @After
    fun stop() = server.stop(0)

    private fun releases(vararg versions: String) {
        served["/repos/someone/tldh/releases"] = JSONArray(
            versions.map { version ->
                val assets = listOf("tldh-$version.apk", "SHA256SUMS.txt", "release-manifest.json")
                    .map { JSONObject().put("name", it).put("browser_download_url", "$address/$version/$it").put("size", 1) }
                JSONObject().put("tag_name", "v$version").put("draft", false).put("prerelease", false).put("assets", JSONArray(assets))
            }
        ).toString()
        versions.forEach { version ->
            served["/$version/SHA256SUMS.txt"] = "${"a".repeat(64)}  tldh-$version.apk\n"
            served["/$version/release-manifest.json"] = """{"minSdk":31}"""
        }
    }

    private fun search(sdk: Int = 34): UpdateChoice = runBlocking { StableReleaseSelector(sdk).choose("0.8.0", client.fetchStableReleases(newerThan = "0.8.0")) }

    @Test
    fun theNewestReleaseIsFoundWithItsChecksumAndAndroidVersion() {
        releases("1.0.0", "0.9.0", "0.8.0", "0.7.0")
        assertEquals("a".repeat(64), search().update?.apk?.sha256)
        assertEquals(SemVer(1, 0, 0), search().update?.version)
        assertEquals(SemVer(1, 0, 0), search(sdk = 30).needsNewerAndroid)
        assertFalse("Files of older releases do not matter", requests.any { it.startsWith("/0.8.0/") || it.startsWith("/0.7.0/") })
    }

    @Test
    fun aReleaseWithoutLoadableChecksumsIsPassedOverAndTheSearchGoesOn() {
        releases("1.0.0", "0.9.0")
        served -= "/1.0.0/SHA256SUMS.txt"
        val choice = search()
        assertEquals(SemVer(0, 9, 0), choice.update?.version)
        assertFalse(choice.unclear)
    }

    @Test
    fun aReleaseWhoseManifestCannotBeLoadedIsStillOffered() {
        releases("1.0.0")
        served -= "/1.0.0/release-manifest.json"
        assertEquals(SemVer(1, 0, 0), search(sdk = 29).update?.version)
    }

    /** "Du hast die neueste Version" would be wrong here. */
    @Test
    fun ifTheOnlyNewerReleaseCannotBeLookedAtTheSearchSaysSo() {
        releases("0.9.0", "0.8.0")
        served -= "/0.9.0/SHA256SUMS.txt"
        val choice = search()
        assertNull(choice.update)
        assertTrue(choice.unclear)
        releases("0.8.0", "0.7.0")
        served -= "/0.8.0/SHA256SUMS.txt"
        assertEquals(UpdateChoice(null, null), search())
    }
}
