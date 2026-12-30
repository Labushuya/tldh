package dev.bitsbots.tldhbench.compare

import android.content.Context
import android.os.Build
import android.os.SystemClock
import dev.bitsbots.tldhbench.BuildConfig
import dev.bitsbots.tldhbench.audio.AudioPreparationProfiles
import dev.bitsbots.tldhbench.audio.PcmAudioPreparer
import dev.bitsbots.tldhbench.audio.PcmWavWriter
import dev.bitsbots.tldhbench.share.SharedAudio
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.concurrent.thread

/** What the comparison is doing right now. [progress] is 0..1, or null while it can't be measured. */
data class CompareStep(val label: String, val progress: Float?)

/** The result plus the audio it belongs to, for playing single places. */
data class CompareOutcome(val result: CompareResult, val pcmFile: File, val sampleRate: Int)

/**
 * Runs TinyASR and tl;dh's Whisper small one after the other on the same prepared audio. Each engine is
 * a child process, so a native crash ends only that run and cancelling stops it at once.
 */
class CompareRunner(private val context: Context, private val store: CompareModelStore) {
    private val libraries = File(context.applicationInfo.nativeLibraryDir)
    private val tinyBinary = File(libraries, "libtinyasr_cli.so")
    private val whisperBinary: File
        get() = File(libraries, "libwhisper_cli_dotprod.so").takeIf { it.canExecute() && cpuHasDotProd() } ?: File(libraries, "libwhisper_cli.so")

    fun isAvailable(): Boolean = tinyBinary.canExecute() && whisperBinary.canExecute()

    suspend fun run(audio: SharedAudio, language: CompareLanguage, onStep: (CompareStep) -> Unit): CompareOutcome = withContext(Dispatchers.IO) {
        check(isAvailable()) { "Die Engines fehlen in diesem Build. Er ist nur für 64-Bit-ARM-Handys." }
        val workDir = File(context.cacheDir, "bench-compare").apply {
            deleteRecursively()
            mkdirs()
        }
        onStep(CompareStep("Audio wird vorbereitet", null))
        // Decoding only, as in tl;dh: no gate or filter, so both engines hear the original.
        val pcm = PcmAudioPreparer(context, workDir).prepare(audio.uri, null, AudioPreparationProfiles.original)
        val audioMs = pcm.file.length() / 2 * 1000 / pcm.sampleRate
        val wav = PcmWavWriter.writePcm16MonoWav(pcm.file, File(workDir, "compare.wav"), pcm.sampleRate)
        val threads = EngineThreads.forCores(coreMaxFrequencies())

        val tiny = runTiny(wav, language, threads, audioMs) { onStep(CompareStep("TinyASR hört zu", it)) }
        val tinyTwo = if (threads > 2) runTiny(wav, language, 2, audioMs) { onStep(CompareStep("TinyASR mit 2 Threads", it)) }.wallMs else null
        val whisper = runWhisper(wav, language, threads, workDir) { onStep(CompareStep("Whisper small hört zu", it)) }
        wav.delete()

        CompareOutcome(
            result = CompareResult(
                language = language,
                audioMs = audioMs,
                tiny = tiny,
                tinyTwoThreadsMs = tinyTwo,
                whisper = whisper,
                diff = TranscriptDiff.compare(tiny.words, whisper.words),
                device = "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}",
                appVersion = BuildConfig.VERSION_NAME
            ),
            pcmFile = pcm.file,
            sampleRate = pcm.sampleRate
        )
    }

    private suspend fun runTiny(wav: File, language: CompareLanguage, threads: Int, audioMs: Long, onProgress: (Float?) -> Unit): EngineRun {
        val words = mutableListOf<CompareWord>()
        var done = false
        onProgress(0f)
        val wallMs = execute(
            listOf(
                tinyBinary.absolutePath,
                "--model", store.file(CompareModelCatalog.tiny(language)).absolutePath,
                "--vad", store.file(CompareModelCatalog.voiceActivity).absolutePath,
                "--audio", wav.absolutePath,
                "--lang", language.code,
                "--threads", threads.toString()
            ),
            name = "TinyASR",
            onOutput = { line ->
                words += TinyAsrOutput.words(line)
                TinyAsrOutput.position(line)?.let { onProgress((it * 1000 / audioMs).toFloat().coerceIn(0f, 1f)) }
                if (TinyAsrOutput.isDone(line)) done = true
            }
        )
        check(done) { "TinyASR hat das Ende der Aufnahme nicht erreicht." }
        return EngineRun("TinyASR", words, wallMs, threads)
    }

    private suspend fun runWhisper(wav: File, language: CompareLanguage, threads: Int, workDir: File, onProgress: (Float?) -> Unit): EngineRun {
        val output = File(workDir, "whisper-output")
        val progress = Regex("""progress\s*=\s*(\d+)%""")
        onProgress(0f)
        // The same options as tl;dh (greedy decoding on the fast cores).
        val wallMs = execute(
            listOf(
                whisperBinary.absolutePath,
                "-m", store.file(CompareModelCatalog.whisperSmall).absolutePath,
                "-f", wav.absolutePath,
                "-l", language.code,
                "-t", threads.toString(),
                "-bs", "1", "-bo", "1",
                "-ojf", "-of", output.absolutePath, "-pp"
            ),
            name = "Whisper",
            onError = { line -> progress.find(line)?.let { onProgress(it.groupValues[1].toInt() / 100f) } }
        )
        return EngineRun("Whisper small", WhisperJsonOutput.words(File("${output.absolutePath}.json").readText()), wallMs, threads)
    }

    /** Runs one engine to its end and returns the wall time in ms. */
    private suspend fun execute(command: List<String>, name: String, onOutput: (String) -> Unit = {}, onError: (String) -> Unit = {}): Long {
        val started = SystemClock.elapsedRealtime()
        val process = ProcessBuilder(command).start()
        val lastErrors = ArrayDeque<String>()
        val readers = listOf(
            thread(name = "$name-out", isDaemon = true) { runCatching { process.inputStream.bufferedReader().forEachLine(onOutput) } },
            thread(name = "$name-err", isDaemon = true) {
                runCatching {
                    process.errorStream.bufferedReader().forEachLine { line ->
                        onError(line)
                        synchronized(lastErrors) {
                            lastErrors.addLast(line)
                            if (lastErrors.size > 4) lastErrors.removeFirst()
                        }
                    }
                }
            }
        )
        try {
            val exitCode = runInterruptible(Dispatchers.IO) { process.waitFor() }
            readers.forEach { it.join(3_000) }
            check(exitCode == 0) { "$name ist abgebrochen (Code $exitCode): " + synchronized(lastErrors) { lastErrors.joinToString(" | ") } }
            return SystemClock.elapsedRealtime() - started
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }

    private fun cpuHasDotProd(): Boolean {
        val features = runCatching { File("/proc/cpuinfo").readLines() }.getOrDefault(emptyList())
            .filter { it.startsWith("Features") }
            .map { it.substringAfter(':').trim().split(' ').toSet() }
        return features.isNotEmpty() && features.all { "asimddp" in it && "asimdhp" in it }
    }

    private fun coreMaxFrequencies(): List<Long> =
        File("/sys/devices/system/cpu").listFiles { file -> file.name.matches(Regex("cpu\\d+")) }.orEmpty().mapNotNull { core ->
            runCatching { File(core, "cpufreq/cpuinfo_max_freq").readText().trim().toLong() }.getOrNull()
        }
}
