package dev.bitsbots.tldh.transcription

import android.content.Context
import android.util.Log
import dev.bitsbots.tldh.BuildConfig
import dev.bitsbots.tldh.job.JobFileGuard
import dev.bitsbots.tldh.job.JobStorageException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** The whisper-cli build bundled for this CPU, extracted by Android into the native library dir. */
data class WhisperRuntime(val executable: File, val variant: String)

object WhisperRuntimeLocator {
    fun locate(context: Context, cpu: CpuFeatures): WhisperRuntime? {
        val libDir = File(context.applicationInfo.nativeLibraryDir)
        val dotProd = File(libDir, "libwhisper_cli_dotprod.so")
        val baseline = File(libDir, "libwhisper_cli.so")
        return when {
            cpu.supportsDotProdBuild && dotProd.canExecute() -> WhisperRuntime(dotProd, "armv8.2-a+dotprod+fp16")
            baseline.canExecute() -> WhisperRuntime(baseline, "armv8-a")
            else -> null
        }
    }
}

data class WhisperRunResult(
    val transcript: String,
    val segments: List<WhisperSegment>,
    val words: List<TranscriptWord>,
    val elapsedMs: Long
)

/** whisper-cli ended with an error. Exit codes above 128 mean it was killed by a signal. */
class WhisperExitException(val exitCode: Int, message: String) : IllegalStateException(message)

class WhisperTimeoutException(message: String) : IllegalStateException(message)

/**
 * Runs whisper-cli as a child process per audio. A native crash or hang only ends this run, and
 * cancelling the coroutine destroys the process. The full JSON output carries per-token
 * probabilities and timestamps; a plain-text output is written alongside as a fallback.
 *
 * Everything written into [workDir] (the WAV input, whisper's outputs) is removed in the finally
 * block, also when the WAV could not be written or the process could not be started. Each run uses
 * its own file names: if the app died and its child process is still writing, it cannot mix its
 * output into the run that continues the job. Files of such an earlier run are removed first.
 */
class WhisperCliTranscriber(private val runtime: WhisperRuntime) {
    suspend fun transcribe(
        pcmFile: File,
        sampleRate: Int,
        model: File,
        workDir: File,
        audioDurationMs: Long?,
        threads: Int = 4,
        onStarted: (Process) -> Unit = {},
        onSegment: (String) -> Unit = {},
        onProgress: (Int) -> Unit
    ): WhisperRunResult = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        val run = UUID.randomUUID()
        val wav = File(workDir, "$RUN_FILE_PREFIX$run.wav")
        val outputBase = File(workDir, "$RUN_FILE_PREFIX$run")
        workDir.listFiles { file -> file.name.startsWith(RUN_FILE_PREFIX) }.orEmpty()
            .forEach { JobFileGuard.delete(workDir, it) }
        var process: Process? = null
        try {
            WavWriter.writePcm16Mono(pcmFile, wav, sampleRate)
            val command = listOf(
                runtime.executable.absolutePath,
                "-m", model.absolutePath,
                "-f", wav.absolutePath,
                "-l", "de",
                "-t", threads.toString(),
                "-bs", WhisperDecoding.BEAM_SIZE.toString(),
                "-bo", WhisperDecoding.BEST_OF.toString(),
                "-ojf",
                "-otxt",
                "-of", outputBase.absolutePath,
                "-pp"
            )
            val proc = ProcessBuilder(command)
                .directory(workDir)
                .start()
            process = proc
            runCatching { onStarted(proc) }
            // whisper-cli prints each finished segment to stdout (flushed), so the UI can show the
            // first recognized sentences while the rest is still being transcribed.
            val stdoutReader = thread(name = "whisper-cli-stdout", isDaemon = true) {
                runCatching {
                    proc.inputStream.bufferedReader().forEachLine { line ->
                        WhisperStdout.segmentText(line)?.let(onSegment)
                    }
                }
            }
            val stderrTail = ArrayDeque<String>()
            val progressPattern = Regex("""progress\s*=\s*(\d+)%""")
            val stderrReader = thread(name = "whisper-cli-stderr", isDaemon = true) {
                runCatching {
                    proc.errorStream.bufferedReader().forEachLine { line ->
                        progressPattern.find(line)?.let { onProgress(it.groupValues[1].toInt().coerceIn(0, 100)) }
                        synchronized(stderrTail) {
                            stderrTail.addLast(line)
                            if (stderrTail.size > 20) stderrTail.removeFirst()
                        }
                    }
                }
            }
            val timeoutMs = maxOf(10L * 60_000L, (audioDurationMs ?: 0L) * 10L)
            val finished = runInterruptible { proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS) }
            if (!finished) {
                throw WhisperTimeoutException("Transkription nach ${timeoutMs / 60_000} min abgebrochen (Zeitlimit).")
            }
            stderrReader.join(2_000)
            stdoutReader.join(2_000)
            val exitCode = proc.exitValue()
            if (exitCode != 0) {
                // The recognized text goes to stdout only, so stderr holds settings, paths and progress.
                if (BuildConfig.DEBUG) Log.d(TAG, "whisper-cli ended with $exitCode: ${synchronized(stderrTail) { stderrTail.joinToString(" | ") }}")
                throw WhisperExitException(exitCode, "whisper.cpp beendet mit Code $exitCode")
            }

            val jsonFile = File("${outputBase.absolutePath}.json")
            val segments = runCatching { WhisperJsonParser.parse(jsonFile.readText()) }.getOrNull()
            val words = segments?.let { WordAssembler.assemble(it) }.orEmpty()
            val transcript = segments?.joinToString(" ") { it.text }?.takeIf { it.isNotBlank() }
                ?: File("${outputBase.absolutePath}.txt").takeIf { it.isFile }?.readText()
                ?: ""
            // whisper-cli also ends with code 0 when it could not write its output, e.g. on a full disk.
            // That is a failed run, not a voice note without speech.
            if (segments == null && transcript.isBlank()) throw JobStorageException("whisper.cpp konnte sein Ergebnis nicht schreiben.")
            WhisperRunResult(
                transcript = transcript.replace(Regex("\\s+"), " ").trim(),
                segments = segments.orEmpty(),
                words = words,
                elapsedMs = System.currentTimeMillis() - started
            )
        } finally {
            process?.let {
                it.destroyForcibly()
                // Gone before its files are removed, so it cannot write new ones afterwards.
                runCatching { it.waitFor(KILL_WAIT_SECONDS, TimeUnit.SECONDS) }
            }
            listOf(wav, File("${outputBase.absolutePath}.json"), File("${outputBase.absolutePath}.txt"))
                .forEach { JobFileGuard.delete(workDir, it) }
        }
    }

    private companion object {
        const val TAG = "WhisperCli"
        const val RUN_FILE_PREFIX = "tldh-whisper-"
        const val KILL_WAIT_SECONDS = 2L
    }
}

internal object WavWriter {
    fun writePcm16Mono(pcmFile: File, wavFile: File, sampleRate: Int): File {
        val dataSize = pcmFile.length()
        require(dataSize > 0L) { "Audio konnte nicht dekodiert werden (keine PCM-Daten)." }
        FileOutputStream(wavFile).use { output ->
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray(Charsets.US_ASCII))
                putInt((36L + dataSize).toInt())
                put("WAVE".toByteArray(Charsets.US_ASCII))
                put("fmt ".toByteArray(Charsets.US_ASCII))
                putInt(16)
                putShort(1)
                putShort(1)
                putInt(sampleRate)
                putInt(sampleRate * 2)
                putShort(2)
                putShort(16)
                put("data".toByteArray(Charsets.US_ASCII))
                putInt(dataSize.toInt())
            }
            output.write(header.array())
            FileInputStream(pcmFile).use { it.copyTo(output) }
        }
        return wavFile
    }
}
