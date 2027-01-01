package dev.bitsbots.tldh.transcription

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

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

/**
 * Models live below filesDir, outside the job folders, so ending a voice note never deletes them. They
 * are only downloaded when the user taps the button.
 *
 * A file gets its final name only when it is complete, checked and synced, so an interrupted download
 * never looks installed; the next one loads what is missing.
 */
class RecognitionModelStore(context: Context, private val freeBytes: (File) -> Long = { it.usableSpace }) {
    private val filesDir = context.filesDir
    private val prefs = context.getSharedPreferences("tldh_settings", Context.MODE_PRIVATE)

    /** In the order of [RecognitionModel.files]. */
    fun filesOf(model: RecognitionModel): List<File> = model.files.map { fileOf(model, it) }

    fun isInstalled(model: RecognitionModel): Boolean = model.files.all { isComplete(model, it) }

    fun installed(models: List<RecognitionModel>): List<RecognitionModel> = models.filter { isInstalled(it) }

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
        filesOf(model).forEach { it.delete() }
        removeTemporary(dirOf(model))
    }

    private suspend fun fetch(file: ModelFile, target: File, onBytes: (Int) -> Unit) {
        val arrived = File("${target.path}$TEMPORARY")
        val packed = file.packed
        openConnection(file.url) { input -> copyChecked(input, arrived, file.downloadBytes, packed?.sha256 ?: file.sha256, onBytes) }
        if (packed == null) {
            moveInPlace(arrived, target)
        } else {
            val unpacked = File("${target.path}.unpacked$TEMPORARY")
            GZIPInputStream(arrived.inputStream().buffered()).use { copyChecked(it, unpacked, file.sizeBytes, file.sha256) }
            moveInPlace(unpacked, target)
            arrived.delete()
        }
    }

    /** Hands the response to [read]. Cancelling closes the connection, so it also ends while the network stalls. */
    private suspend fun openConnection(url: String, read: suspend (InputStream) -> Unit) = coroutineScope {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 30_000
            readTimeout = 120_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "tldh-android")
            // The files are checked as they are stored on the server.
            setRequestProperty("Accept-Encoding", "identity")
        }
        // Started at once, so that it also runs its finally block if the scope ends right away.
        val closer = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                connection.disconnect()
            }
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) throw ModelDownloadException("Der Download ist gerade nicht möglich (Fehler $code). Versuche es später noch einmal.")
            connection.inputStream.use { read(it) }
        } finally {
            closer.cancel()
        }
    }

    /** Writes [input] to [target] and compares size and SHA-256 with what the model must have. */
    private suspend fun copyChecked(input: InputStream, target: File, size: Long, sha256: String, onBytes: (Int) -> Unit = {}) {
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        FileOutputStream(target).use { output ->
            val buffer = ByteArray(256 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > size) throw damaged()
                output.write(buffer, 0, read)
                digest.update(buffer, 0, read)
                onBytes(read)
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

    /** Also what a killed app left behind. */
    private fun removeTemporary(dir: File) {
        dir.listFiles { file -> file.name.endsWith(TEMPORARY) }.orEmpty().forEach { it.delete() }
    }

    private companion object {
        /** The key is from the time when there were only Whisper models. */
        const val KEY_ACTIVE_MODEL = "whisper_model_id"
        const val TEMPORARY = ".part"
    }
}
