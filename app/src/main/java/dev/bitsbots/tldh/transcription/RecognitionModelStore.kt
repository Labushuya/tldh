package dev.bitsbots.tldh.transcription

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import androidx.annotation.VisibleForTesting
import dev.bitsbots.tldh.updates.Checksum
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.HttpURLConnection.HTTP_PARTIAL
import java.net.URL
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import kotlin.concurrent.thread

object DeviceProfiler {
    fun read(context: Context): DeviceProfile {
        val memoryInfo = ActivityManager.MemoryInfo()
        (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(memoryInfo)
        val cpuinfo = runCatching { File("/proc/cpuinfo").readText() }.getOrDefault("")
        return DeviceProfile(
            totalRamBytes = memoryInfo.totalMem,
            cpu = CpuFeatures.parse(cpuinfo),
            arm64 = "arm64-v8a" in Build.SUPPORTED_ABIS,
            coreMaxFreqKhz = readCoreMaxFrequencies()
        )
    }

    private fun readCoreMaxFrequencies(): List<Long> {
        val cores = File("/sys/devices/system/cpu").listFiles { file -> file.name.matches(Regex("cpu\\d+")) }.orEmpty()
        return cores.mapNotNull { core ->
            runCatching { File(core, "cpufreq/cpuinfo_max_freq").readText().trim().toLong() }.getOrNull()
        }
    }
}

/** The downloaded model is not usable or cannot be loaded right now; [message] is for the user. */
class ModelDownloadException(message: String, val damaged: Boolean = false) : IOException(message)

/** The files of [model] were not what was once loaded, and the recognition failed or understood nothing with them. */
class DamagedModelException(val model: RecognitionModel) : IOException("Modelldatei beschädigt")

/**
 * Models live below filesDir, outside the job folders, so ending a voice note never deletes them. They
 * are only downloaded when the user taps the button.
 *
 * A file gets its final name only when it is complete, checked and synced, so an interrupted download
 * never looks installed; the next one loads what is missing. A file that is not packed (the large ones) goes on
 * where it stopped. The addresses name a fixed revision, so what follows belongs to what is there; the checksum
 * covers the whole file in any case.
 */
class RecognitionModelStore(
    context: Context,
    private val freeBytes: (File) -> Long = { it.usableSpace },
    private val open: (String) -> HttpURLConnection = { URL(it).openConnection() as HttpURLConnection }
) {
    private val filesDir = context.filesDir
    private val prefs = context.getSharedPreferences("tldh_settings", Context.MODE_PRIVATE)

    /** In the order of [RecognitionModel.files]. */
    fun filesOf(model: RecognitionModel): List<File> = model.files.map { fileOf(model, it) }

    fun isInstalled(model: RecognitionModel): Boolean = model.files.all { isComplete(model, it) }

    fun installed(models: List<RecognitionModel>): List<RecognitionModel> = models.filter { isInstalled(it) }

    /** What loading [model] would still transfer. */
    fun missingBytes(model: RecognitionModel): Long = model.files.filterNot { isComplete(model, it) }.sumOf { it.downloadBytes - startedBytes(model, it) }

    /** Models that are not complete, with the bytes they take up: a download that ended too early. */
    fun unfinished(models: List<RecognitionModel>): Map<RecognitionModel, Long> = models
        .filterNot { isInstalled(it) }
        .associateWith { model -> onDisk(model).sumOf { it.length() } }
        .filterValues { it > 0 }

    /**
     * Compares the files with their checksums and deletes those that have changed since they were loaded, so
     * that the next download replaces them. True if there were any. A file that cannot be read at the moment stays:
     * nobody knows whether it has changed. Blocking, reads the whole model.
     */
    fun removeDamaged(model: RecognitionModel): Boolean {
        val damaged = model.files.zip(filesOf(model)).filter { (expected, file) ->
            try {
                !checksum(file).equals(expected.sha256, ignoreCase = true)
            } catch (_: IOException) {
                !file.exists()
            }
        }
        damaged.forEach { (_, file) -> file.delete() }
        return damaged.isNotEmpty()
    }

    /** The model the user picked, falling back to any installed one. */
    fun active(models: List<RecognitionModel>): RecognitionModel? {
        val installed = installed(models)
        val chosen = prefs.getString(KEY_ACTIVE_MODEL, null)
        return installed.firstOrNull { it.id == chosen } ?: installed.firstOrNull()
    }

    fun setActive(model: RecognitionModel) {
        prefs.edit().putString(KEY_ACTIVE_MODEL, model.id).apply()
    }

    /** Loads the files of [model] that are missing. [onProgress] gets 0..1 over the whole model. */
    suspend fun download(model: RecognitionModel, onProgress: (Float) -> Unit) = withContext(Dispatchers.IO) {
        val dir = dirOf(model)
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Modellordner konnte nicht angelegt werden.")
        try {
            removeTemporary(model)
            val missing = model.files.filterNot { isComplete(model, it) }
            val needed = missing.sumOf { it.sizeBytes + (it.packed?.sizeBytes ?: 0L) - startedBytes(model, it) }
            // 0 also means that Android does not say.
            if (freeBytes(dir) in 1 until needed) {
                throw ModelDownloadException("Zu wenig Speicherplatz. Zum Laden braucht tl;dh etwa ${megabytes(needed)} frei.")
            }
            // What is there of a file counts once it has been read again, see fetch.
            var loaded = model.downloadBytes - missing.sumOf { it.downloadBytes }
            var lastPercent = -1
            missing.forEach { file ->
                fetch(model, file) { bytes ->
                    loaded += bytes
                    val percent = (loaded * 100 / model.downloadBytes).toInt()
                    if (percent != lastPercent) {
                        lastPercent = percent
                        onProgress((loaded.toFloat() / model.downloadBytes).coerceIn(0f, 1f))
                    }
                }
            }
        } catch (error: IOException) {
            // Cancelling closes the connection, which shows up as a read error.
            ensureActive()
            throw error
        } finally {
            removeTemporary(model)
        }
    }

    fun delete(model: RecognitionModel) {
        onDisk(model).forEach { it.delete() }
    }

    /** [onBytes] gets a negative number if what was there turns out to be of no use. */
    private suspend fun fetch(model: RecognitionModel, file: ModelFile, onBytes: (Int) -> Unit) {
        val target = fileOf(model, file)
        val arrived = arrivedOf(target)
        val packed = file.packed
        copyChecked({ from -> received(file.url, from) }, arrived, file.downloadBytes, packed?.sha256 ?: file.sha256, onBytes)
        if (packed == null) {
            moveInPlace(arrived, target)
        } else {
            val unpacked = File("${target.path}.unpacked$TEMPORARY")
            GZIPInputStream(arrived.inputStream().buffered()).use { input ->
                copyChecked({ flow { forEachPiece(input) { emit(Piece(it)) } } }, unpacked, file.sizeBytes, file.sha256)
            }
            moveInPlace(unpacked, target)
            arrived.delete()
        }
    }

    /** Some bytes of a file. [fromStart]: the first ones of a transfer that does not go on where the last one stopped. */
    private class Piece(val bytes: ByteArray, val fromStart: Boolean = false)

    /**
     * What the server sends for [url], from byte [from] on if it can do that. Connecting and reading do not react
     * when a coroutine is cancelled, so they have a thread of their own. Cancelling leaves that thread behind: it
     * holds no file, nobody takes what it still receives, and it ends at the latest with its time limit.
     */
    private fun received(url: String, from: Long): Flow<Piece> = callbackFlow {
        val connection = open(url).apply {
            connectTimeout = 30_000
            readTimeout = 120_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "tldh-android")
            // The files are checked as they are stored on the server.
            setRequestProperty("Accept-Encoding", "identity")
            if (from > 0) setRequestProperty("Range", "bytes=$from-")
        }
        thread(name = "model-download", isDaemon = true) {
            try {
                val code = connection.responseCode
                // What is there reaches beyond the end of the file on the server.
                if (code == HTTP_RANGE_NOT_SATISFIABLE) throw damaged()
                if (code !in 200..299) throw ModelDownloadException("Der Download ist gerade nicht möglich (Fehler $code). Versuche es später noch einmal.")
                // Other servers, and some proxies, ignore the range and send everything again.
                var fromStart = from > 0 && !(code == HTTP_PARTIAL && connection.getHeaderField("Content-Range").orEmpty().startsWith("bytes $from-"))
                connection.inputStream.use { input ->
                    forEachPiece(input) {
                        trySendBlocking(Piece(it, fromStart)).getOrThrow()
                        fromStart = false
                    }
                }
                close()
            } catch (error: Throwable) {
                close(error)
            }
        }
        // Saves the rest of the transfer. On its own thread too: it can have to wait for the read it ends.
        awaitClose { thread(name = "model-disconnect", isDaemon = true) { runCatching { connection.disconnect() } } }
    }.buffer(BUFFERED_PIECES)

    private inline fun forEachPiece(input: InputStream, take: (ByteArray) -> Unit) {
        val buffer = ByteArray(PIECE_BYTES)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) return
            take(buffer.copyOf(read))
        }
    }

    /**
     * Writes [pieces] to [target], after what it holds already, and compares size and SHA-256 of the whole file with
     * what the model must have. If they differ, nothing of it is kept.
     */
    private suspend fun copyChecked(pieces: (Long) -> Flow<Piece>, target: File, size: Long, sha256: String, onBytes: (Int) -> Unit = {}) {
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        fun count(bytes: ByteArray) {
            total += bytes.size
            digest.update(bytes)
            onBytes(bytes.size)
        }
        if (target.isFile) {
            target.inputStream().use { input ->
                forEachPiece(input) {
                    currentCoroutineContext().ensureActive()
                    count(it)
                }
            }
        }
        try {
            FileOutputStream(target, true).use { output ->
                if (total < size) {
                    pieces(total).collect { piece ->
                        if (piece.fromStart) {
                            output.channel.truncate(0)
                            digest.reset()
                            onBytes(-total.toInt())
                            total = 0
                        }
                        if (total + piece.bytes.size > size) throw damaged()
                        output.write(piece.bytes)
                        count(piece.bytes)
                    }
                }
                output.fd.sync()
            }
            if (total < size) throw IOException("Download unvollständig ($total von $size Byte).")
            if (!digest.digest().joinToString("") { "%02x".format(it) }.equals(sha256, ignoreCase = true)) throw damaged()
        } catch (error: ModelDownloadException) {
            if (error.damaged) target.delete()
            throw error
        }
    }

    private fun damaged() = ModelDownloadException("Die geladene Datei ist beschädigt und wurde gelöscht. Versuche es noch einmal.", damaged = true)

    private fun moveInPlace(from: File, to: File) {
        to.delete()
        if (!from.renameTo(to)) throw IOException("Modell konnte nicht gespeichert werden.")
    }

    private fun dirOf(model: RecognitionModel) = File(filesDir, model.directory)

    private fun fileOf(model: RecognitionModel, file: ModelFile) = File(dirOf(model), file.fileName)

    private fun isComplete(model: RecognitionModel, file: ModelFile) = fileOf(model, file).let { it.isFile && it.length() == file.sizeBytes }

    /** Everything of [model], also what an unfinished download has left. Other models can share the folder. */
    private fun onDisk(model: RecognitionModel): List<File> = dirOf(model)
        .listFiles { found -> model.files.any { found.name == it.fileName || found.name.startsWith("${it.fileName}.") } }
        .orEmpty().toList()

    private fun arrivedOf(target: File) = File("${target.path}$TEMPORARY")

    /** How much of a file is there that the next download goes on with. */
    private fun startedBytes(model: RecognitionModel, file: ModelFile): Long =
        if (file.packed != null) 0L else arrivedOf(fileOf(model, file)).length().takeIf { it <= file.sizeBytes } ?: 0L

    /** Also what a killed app left behind, except what the next download goes on with. Other models can share the folder. */
    private fun removeTemporary(model: RecognitionModel) {
        val goesOn = model.files.filter { startedBytes(model, it) > 0 }.map { arrivedOf(fileOf(model, it)) }
        onDisk(model).filter { it.name.endsWith(TEMPORARY) && it !in goesOn }.forEach { it.delete() }
    }

    companion object {
        /** The key is from the time when there were only Whisper models. */
        private const val KEY_ACTIVE_MODEL = "whisper_model_id"
        private const val TEMPORARY = ".part"
        private const val PIECE_BYTES = 64 * 1024
        private const val BUFFERED_PIECES = 4
        private const val HTTP_RANGE_NOT_SATISFIABLE = 416

        /** Engine tests replace this: their model files have the right size but no content. */
        @VisibleForTesting
        internal var checksum: (File) -> String = Checksum::sha256
    }
}
