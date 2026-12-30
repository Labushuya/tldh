package dev.bitsbots.tldhbench.compare

import android.content.Context
import dev.bitsbots.tldhbench.updates.Checksum
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/** Model files for the quick comparison. Downloaded only when the user starts it, then kept. */
class CompareModelStore(context: Context) {
    private val root = File(context.filesDir, "compare-models")

    fun file(model: ModelFile): File = File(root, model.fileName)

    fun isInstalled(model: ModelFile): Boolean = file(model).let { it.isFile && it.length() == model.storedBytes }

    fun missing(language: CompareLanguage): List<ModelFile> =
        CompareModelCatalog.filesFor(language).filterNot(::isInstalled)

    fun storedBytes(): Long = root.listFiles().orEmpty().sumOf { it.length() }

    fun deleteAll() {
        root.deleteRecursively()
    }

    /** Downloads what is missing. [onProgress] gets 0..1 over all files together. */
    suspend fun download(language: CompareLanguage, onProgress: (Float) -> Unit) = withContext(Dispatchers.IO) {
        val files = missing(language)
        val total = files.sumOf { it.downloadBytes }.coerceAtLeast(1L)
        root.mkdirs()
        var before = 0L
        for (model in files) {
            val partial = File(root, "${model.fileName}.part")
            val unpacked = File(root, "${model.fileName}.unpacked")
            try {
                fetch(model, partial) { onProgress(((before + it).toFloat() / total).coerceIn(0f, 1f)) }
                if (!Checksum.sha256(partial).equals(model.sha256, ignoreCase = true)) {
                    throw IllegalStateException("${model.fileName}: Prüfsumme stimmt nicht, Download verworfen.")
                }
                val ready = if (model.gzip) {
                    GZIPInputStream(partial.inputStream().buffered()).use { input -> unpacked.outputStream().use { input.copyTo(it) } }
                    unpacked
                } else {
                    partial
                }
                check(ready.length() == model.storedBytes) { "${model.fileName}: unerwartete Größe nach dem Entpacken." }
                val target = file(model)
                target.delete()
                check(ready.renameTo(target)) { "${model.fileName} konnte nicht gespeichert werden." }
            } finally {
                partial.delete()
                unpacked.delete()
            }
            before += model.downloadBytes
        }
        onProgress(1f)
    }

    private suspend fun fetch(model: ModelFile, target: File, onBytes: (Long) -> Unit) = withContext(Dispatchers.IO) {
        val connection = (URL(model.url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 30_000
            readTimeout = 120_000
            setRequestProperty("User-Agent", "tldh-stt-bench")
        }
        try {
            check(connection.responseCode in 200..299) { "Download fehlgeschlagen (HTTP ${connection.responseCode}): ${model.fileName}" }
            connection.inputStream.use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(256 * 1024)
                    var loaded = 0L
                    while (true) {
                        ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        loaded += read
                        onBytes(loaded)
                    }
                }
            }
        } finally {
            connection.disconnect()
        }
    }
}
