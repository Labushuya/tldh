package dev.bitsbots.tldh.transcription

import android.content.Context
import dev.bitsbots.tldh.job.JobFileGuard
import dev.bitsbots.tldh.job.JobStorageException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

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

/**
 * Runs whisper-cli. The full JSON output carries per-token probabilities and timestamps; a plain-text
 * output is written alongside as a fallback.
 *
 * Everything written into the job folder (the WAV input, whisper's outputs) is removed in the finally
 * block, also when the WAV could not be written or the process could not be started. Each run uses
 * its own file names: if the app died and its child process is still writing, it cannot mix its
 * output into the run that continues the job.
 */
class WhisperCliTranscriber(private val runtime: WhisperRuntime) : SpeechRecognizer {
    override val executable: File get() = runtime.executable
    override val details: String get() = "${runtime.variant}, greedy"

    override suspend fun recognize(request: RecognitionRequest, listener: RecognitionListener): RecognitionResult = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        val workDir = request.workDir
        val outputBase = File(workDir, "tldh-whisper-${UUID.randomUUID()}")
        val wav = File("${outputBase.absolutePath}.wav")
        val jsonFile = File("${outputBase.absolutePath}.json")
        val textFile = File("${outputBase.absolutePath}.txt")
        val progressPattern = Regex("""progress\s*=\s*(\d+)%""")
        try {
            WavWriter.writePcm16Mono(request.pcmFile, wav, request.sampleRate)
            CliProcess.run(
                name = "whisper-cli",
                command = listOf(
                    executable.absolutePath,
                    "-m", request.modelFiles.single().absolutePath,
                    "-f", wav.absolutePath,
                    "-l", "de",
                    "-t", request.threads.toString(),
                    "-bs", WhisperDecoding.BEAM_SIZE.toString(),
                    "-bo", WhisperDecoding.BEST_OF.toString(),
                    "-ojf",
                    "-otxt",
                    "-of", outputBase.absolutePath,
                    "-pp"
                ),
                request = request,
                onStarted = listener.onStarted,
                // whisper-cli prints each finished segment to stdout (flushed), so the UI can show the
                // first recognized sentences while the rest is still being transcribed.
                onStdout = { line -> WhisperStdout.segmentText(line)?.let(listener.onText) },
                onStderr = { line -> progressPattern.find(line)?.let { listener.onProgress(it.groupValues[1].toInt().coerceIn(0, 100)) } }
            )
            val segments = runCatching { WhisperJsonParser.parse(jsonFile.readText()) }.getOrNull()
            val transcript = segments?.joinToString(" ") { it.text }?.takeIf { it.isNotBlank() }
                ?: textFile.takeIf { it.isFile }?.readText()
                ?: ""
            // whisper-cli also ends with code 0 when it could not write its output, e.g. on a full disk.
            // That is a failed run, not a voice note without speech.
            if (segments == null && transcript.isBlank()) throw JobStorageException("whisper.cpp konnte sein Ergebnis nicht schreiben.")
            RecognitionResult(
                transcript = transcript.replace(Regex("\\s+"), " ").trim(),
                words = segments?.let { WordAssembler.assemble(it) }.orEmpty(),
                elapsedMs = System.currentTimeMillis() - started
            )
        } finally {
            listOf(wav, jsonFile, textFile).forEach { JobFileGuard.delete(workDir, it) }
        }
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
