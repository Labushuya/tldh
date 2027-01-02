package dev.bitsbots.tldh.updates

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.max

/** release-manifest.json of a release, written by scripts/create-release-manifest.sh. */
internal object ReleaseManifest {
    /** Null if the manifest does not say, or is not readable: then the release is offered as before. */
    fun minSdk(text: String): Int? = runCatching { JSONObject(text).getInt("minSdk") }.getOrNull()?.takeIf { it > 0 }
}

class GitHubReleaseClient(
    private val repositorySlug: String,
    private val open: (String) -> HttpURLConnection = { URL(it).openConnection() as HttpURLConnection }
) {
    /**
     * Checksums and manifest are loaded for newer releases only. If one of these files cannot be loaded, that concerns
     * its release and not the whole search.
     *
     * @param newerThan the installed version.
     */
    suspend fun fetchStableReleases(newerThan: String): List<GitHubRelease> = withContext(Dispatchers.IO) {
        require(repositorySlug.contains('/')) { "GitHub Repository ist nicht konfiguriert." }
        val response = getText("https://api.github.com/repos/$repositorySlug/releases?per_page=30")
        val releases = JSONArray(response)
        buildList {
            for (index in 0 until releases.length()) {
                val releaseJson = releases.getJSONObject(index)
                val assetsJson = releaseJson.getJSONArray("assets")
                fun urlOf(name: String): String? = (0 until assetsJson.length())
                    .asSequence()
                    .map { assetsJson.getJSONObject(it) }
                    .firstOrNull { it.optString("name") == name }
                    ?.optString("browser_download_url")
                    ?.takeIf { it.isNotBlank() }
                val newer = isNewer(releaseJson.optString("tag_name"), newerThan)
                val checksumFile = urlOf("SHA256SUMS.txt").takeIf { newer }
                val checksumText = checksumFile?.let { getTextOrNull(it) }
                val checksums = checksumText?.let { parseChecksumFile(it) }.orEmpty()
                val minSdk = urlOf("release-manifest.json").takeIf { newer }?.let { getTextOrNull(it) }?.let { ReleaseManifest.minSdk(it) }
                val assets = buildList {
                    for (assetIndex in 0 until assetsJson.length()) {
                        val assetJson = assetsJson.getJSONObject(assetIndex)
                        val name = assetJson.optString("name")
                        if (name.endsWith(".apk", ignoreCase = true)) {
                            add(
                                ReleaseAsset(
                                    name = name,
                                    downloadUrl = assetJson.optString("browser_download_url"),
                                    sha256 = checksums[name],
                                    sizeBytes = assetJson.optLong("size", -1).takeIf { it >= 0 }
                                )
                            )
                        }
                    }
                }
                val body = releaseJson.optString("body", "")
                add(
                    GitHubRelease(
                        tagName = releaseJson.optString("tag_name"),
                        draft = releaseJson.optBoolean("draft", true),
                        prerelease = releaseJson.optBoolean("prerelease", true),
                        yanked = body.contains("yanked: true", ignoreCase = true) || body.contains("[yanked]", ignoreCase = true),
                        assets = assets,
                        minSdk = minSdk,
                        incomplete = checksumFile != null && checksumText == null
                    )
                )
            }
        }
    }

    private fun isNewer(tag: String, installed: String): Boolean {
        val version = SemVer.parse(tag) ?: return false
        return SemVer.parse(installed.substringBefore('-'))?.let { version > it } ?: true
    }

    suspend fun downloadAsset(asset: ReleaseAsset, destinationDir: File, progress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        require(asset.downloadUrl.startsWith("https://")) { "Ungültige Download-URL." }
        destinationDir.mkdirs()
        val target = File(destinationDir, asset.name)
        val tmp = File(destinationDir, "${asset.name}.part")
        if (tmp.exists()) tmp.delete()
        if (target.exists()) target.delete()
        var connection: HttpURLConnection? = null
        try {
            connection = openConnection(asset.downloadUrl)
            val expectedBytes = asset.sizeBytes?.takeIf { it > 0 }
            connection.inputStream.use { input ->
                tmp.outputStream().use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var written = 0L
                    while (true) {
                        ensureActive()
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        written += read
                        if (expectedBytes != null) {
                            progress((written.toFloat() / max(expectedBytes, 1L)).coerceIn(0f, 1f))
                        }
                    }
                }
            }
            val actual = Checksum.sha256(tmp)
            val expected = asset.sha256 ?: error("Release enthält keine SHA256-Prüfsumme.")
            if (!actual.equals(expected, ignoreCase = true)) {
                tmp.delete()
                error("SHA256-Prüfung fehlgeschlagen. Download wurde verworfen.")
            }
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            progress(1f)
            target
        } catch (io: IOException) {
            tmp.delete()
            throw IllegalStateException(
                "Download wurde unterbrochen, vermutlich durch die Netzwerkverbindung. Bitte erneut starten.",
                io
            )
        } finally {
            connection?.disconnect()
        }
    }

    private fun getTextOrNull(url: String): String? = try {
        getText(url)
    } catch (error: Exception) {
        Log.w(TAG, "File of a release not loaded: ${error.javaClass.simpleName}")
        null
    }

    private fun getText(url: String): String {
        val connection = openConnection(url)
        return connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    private fun openConnection(url: String): HttpURLConnection {
        val connection = open(url)
        connection.connectTimeout = 12_000
        connection.readTimeout = 120_000
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        connection.setRequestProperty("User-Agent", "tldh-android-updater")
        val code = connection.responseCode
        if (code !in 200..299) {
            val errorText = connection.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val hint = when (code) {
                404 -> " Repository nicht gefunden oder nicht öffentlich erreichbar. Für den App-Updater muss das Release-Repo öffentlich sein oder ein späterer authentifizierter Update-Kanal implementiert werden."
                403 -> " Zugriff wurde begrenzt oder verweigert. Später erneut versuchen oder GitHub-Rate-Limit prüfen."
                else -> ""
            }
            error("GitHub antwortete mit HTTP $code.$hint $errorText")
        }
        return connection
    }

    private fun parseChecksumFile(text: String): Map<String, String> = text.lineSequence()
        .map { it.trim() }
        .filter { it.isNotBlank() }
        .mapNotNull { line ->
            val parts = line.split(Regex("\\s+"), limit = 2)
            val sha = parts.getOrNull(0)?.takeIf { it.matches(Regex("[a-fA-F0-9]{64}")) } ?: return@mapNotNull null
            val name = parts.getOrNull(1)?.trim()?.trimStart('*') ?: return@mapNotNull null
            name to sha.lowercase()
        }
        .toMap()

    private companion object {
        const val TAG = "GitHubReleaseClient"
    }
}
