package dev.bitsbots.tldh.transcription

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import androidx.annotation.VisibleForTesting
import dev.bitsbots.tldh.updates.Checksum
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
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
class ModelDownloadException(message: String) : IOException(message)

/** The files of [model] were not what was once loaded, and the recognition failed or understood nothing with them. */
class DamagedModelException(val model: RecognitionModel) : IOException("Modelldatei beschädigt")

/**
 * Models live below filesDir, outside the job folders, so ending a voice note never deletes them. They
 * are only downloaded when the user taps the button.
 *
 * A file gets its final name only when it is complete, checked and synced, so an interrupted download
 * never looks installed; the next one loads what is missing.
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

    /** Models that are not complete, with the bytes they take up: a download that ended before its last file. */
    fun unfinished(models: List<RecognitionModel>): Map<RecognitionModel, Long> = models
        .filterNot { isInstalled(it) }
        .associateWith { model -> onDisk(model).sumOf { it.length() } }
        .filterValues { it > 0 }

    /**
     * Compares the files with their checksums and deletes those that have changed since they were loaded, so
     * that the next download replaces them. True if there were any. Blocking, reads the whole model.
     */
    fun removeDamaged(model: RecognitionModel): Boolean {
        val damaged = model.files.zip(filesOf(model)).filterNot { (expected, file) ->
            runCatching { checksum(file) }.getOrNull().equals(expected.sha256, ignoreCase = true)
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
            removeTemporary(dir)
            val missing = model.files.filterNot { isComplete(model, it) }
            val needed = missing.sumOf { it.sizeBytes + (it.packed?.sizeBytes ?: 0L) }
            // 0 also means that Android does not say.
            if (freeBytes(dir) in 1 until needed) {
                throw ModelDownloadException("Zu wenig Speicherplatz. Zum Laden braucht tl;dh etwa ${megabytes(needed)} frei.")
            }
            var loaded = model.downloadBytes - missing.sumOf { it.downloadBytes }
            var lastPercent = -1
            missing.forEach { file ->
                fetch(file, fileOf(model, file)) { bytes ->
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
            removeTemporary(dir)
        }
    }

    fun delete(model: RecognitionModel) {
        onDisk(model).forEach { it.delete() }
    }

    private suspend fun fetch(file: ModelFile, target: File, onBytes: (Int) -> Unit) {
        val arrived = File("${target.path}$TEMPORARY")
        val packed = file.packed
        copyChecked(received(file.url), arrived, file.downloadBytes, packed?.sha256 ?: file.sha256, onBytes)
        if (packed == null) {
            moveInPlace(arrived, target)
        } else {
            val unpacked = File("${target.path}.unpacked$TEMPORARY")
            GZIPInputStream(arrived.inputStream().buffered()).use { input ->
                copyChecked(flow { forEachPiece(input) { emit(it) } }, unpacked, file.sizeBytes, file.sha256)
            }
            moveInPlace(unpacked, target)
            arrived.delete()
        }
    }

    /**
     * What the server sends for [url]. Connecting and reading do not react when a coroutine is cancelled, so
     * they have a thread of their own. Cancelling leaves that thread behind: it holds no file, nobody takes
     * what it still receives, and it ends at the latest with its time limit.
     */
    private fun received(url: String): Flow<ByteArray> = callbackFlow {
        val connection = open(url).apply {
            connectTimeout = 30_000
            readTimeout = 120_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "tldh-android")
            // The files are checked as they are stored on the server.
            setRequestProperty("Accept-Encoding", "identity")
        }
        thread(name = "model-download", isDaemon = true) {
            try {
                val code = connection.responseCode
                if (code !in 200..299) throw ModelDownloadException("Der Download ist gerade nicht möglich (Fehler $code). Versuche es später noch einmal.")
                connection.inputStream.use { input -> forEachPiece(input) { trySendBlocking(it).getOrThrow() } }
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

    /** Writes [pieces] to [target] and compares size and SHA-256 with what the model must have. */
    private suspend fun copyChecked(pieces: Flow<ByteArray>, target: File, size: Long, sha256: String, onBytes: (Int) -> Unit = {}) {
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        FileOutputStream(target).use { output ->
            pieces.collect { piece ->
                total += piece.size
                if (total > size) throw damaged()
                output.write(piece)
                digest.update(piece)
                onBytes(piece.size)
            }
            output.fd.sync()
        }
        if (total < size) throw IOException("Download unvollständig ($total von $size Byte).")
        if (!digest.digest().joinToString("") { "%02x".format(it) }.equals(sha256, ignoreCase = true)) throw damaged()
    }

    private fun damaged() = ModelDownloadException("Die geladene Datei ist beschädigt und wurde gelöscht. Versuche es noch einmal.")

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

    /** Also what a killed app left behind. */
    private fun removeTemporary(dir: File) {
        dir.listFiles { file -> file.name.endsWith(TEMPORARY) }.orEmpty().forEach { it.delete() }
    }

    companion object {
        /** The key is from the time when there were only Whisper models. */
        private const val KEY_ACTIVE_MODEL = "whisper_model_id"
        private const val TEMPORARY = ".part"
        private const val PIECE_BYTES = 64 * 1024
        private const val BUFFERED_PIECES = 4

        /** Engine tests replace this: their model files have the right size but no content. */
        @VisibleForTesting
        internal var checksum: (File) -> String = Checksum::sha256
    }
}
