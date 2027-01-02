package dev.bitsbots.tldh.transcription

import android.content.Context
import android.util.Log
import dev.bitsbots.tldh.BuildConfig
import dev.bitsbots.tldh.device.DeviceLimits
import dev.bitsbots.tldh.device.RunVerdict
import kotlinx.coroutines.runInterruptible
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** One run of a recognizer on the working copy of a voice note. */
class RecognitionRequest(
    /** 16 kHz mono PCM16. Read only. */
    val pcmFile: File,
    val sampleRate: Int,
    /** In the order of [RecognitionModel.files]. */
    val modelFiles: List<File>,
    /** The job folder. Files written here need names of their own per run; the next run removes what a dead one left. */
    val workDir: File,
    val threads: Int
) {
    val audioMs: Long get() = pcmFile.length() / 2 * 1000 / sampleRate

    /** Generous: this only ends a run that hangs. */
    val timeoutMs: Long get() = maxOf(10L * 60_000L, audioMs * 10L)
}

/** What a run reports while it works, from threads of its own. */
class RecognitionListener(
    val onStarted: (Process) -> Unit = {},
    /** The model is loaded and the work on the audio begins. Not every recognizer says so. */
    val onReady: () -> Unit = {},
    /** The next recognized piece of text. */
    val onText: (String) -> Unit = {},
    /** 0..100 */
    val onProgress: (Int) -> Unit = {}
)

data class RecognitionResult(
    /** Empty if there was no speech. */
    val transcript: String,
    val words: List<TranscriptWord>,
    val elapsedMs: Long,
    /** Where the recognizer's own voice detection hears speech; null if it has none. See [SpeechGaps]. */
    val speech: List<TimeSpan>? = null
)

/**
 * A way to turn audio into words with times and probabilities. Implementations run their program as a
 * child process (see [CliProcess]) and keep no state between runs, so a job can be given to any of them,
 * also more than once.
 */
interface SpeechRecognizer {
    val executable: File

    /** Build and decoding settings for the technical details. */
    val details: String

    /** Cancelling the coroutine ends the process. Throws if the result is missing or incomplete. */
    suspend fun recognize(request: RecognitionRequest, listener: RecognitionListener): RecognitionResult
}

/** The recognizers this build contains for this phone. */
object Recognizers {
    fun locate(context: Context, cpu: CpuFeatures): Map<RecognitionEngine, SpeechRecognizer> = buildMap {
        val tinyAsr = File(context.applicationInfo.nativeLibraryDir, "libtinyasr_cli.so")
        if (tinyAsr.canExecute()) put(RecognitionEngine.TINYASR, TinyAsrTranscriber(tinyAsr))
        CohereTranscriber.locate(context, cpu)?.let { put(RecognitionEngine.COHERE, it) }
        WhisperRuntimeLocator.locate(context, cpu)?.let { put(RecognitionEngine.WHISPER, WhisperCliTranscriber(it)) }
    }
}

/** The phone cannot take on [model] right now; nothing was started. */
class PhoneNotReadyException(val model: RecognitionModel, val verdict: RunVerdict) : IllegalStateException(verdict.name)

/** A recognizer ended with an error. Exit codes above 128 mean it was killed by a signal. */
class RecognizerExitException(val exitCode: Int, message: String) : IllegalStateException(message) {
    /** 128 + SIGKILL: Android ended the process, usually because memory ran out. */
    val killed: Boolean get() = exitCode == 137
}

/**
 * Memory ran out: in the app, for starting the recognizer, or so much that Android ended it. That says something about
 * this moment and nothing about the recognition.
 */
fun isMemoryShort(error: Throwable): Boolean = generateSequence(error) { it.cause }.take(8).any { cause ->
    cause is OutOfMemoryError || (cause is RecognizerExitException && cause.killed) ||
        // How Java reports that a process could not be started for lack of memory.
        cause.message.orEmpty().let { "ENOMEM" in it || "Cannot allocate memory" in it }
}

class RecognizerTimeoutException(message: String) : IllegalStateException(message)

/** A recognizer ended normally, but its result is cut off or unreadable. */
class RecognizerOutputException(message: String) : IllegalStateException(message)

/**
 * Runs a recognizer as a child process. A native crash or hang only ends this run, and cancelling the
 * coroutine destroys the process. Blocking: call from Dispatchers.IO.
 */
internal object CliProcess {
    private const val TAG = "CliProcess"
    private const val READERS_WAIT_MS = 10_000L
    private const val KILL_WAIT_SECONDS = 2L

    /**
     * Starts a process that steps behind the app and its user interface ([DeviceLimits.RECOGNIZER_NICE]).
     *
     * On Linux every thread has its own nice value, and a new process takes over that of the thread that starts
     * it, then hands it on to all its threads. So a thread is made for just that. Changing the value afterwards
     * would only reach the process's first thread. The process stays in the app's CPU group.
     */
    internal fun startBehindTheApp(builder: ProcessBuilder): Process {
        var started: Result<Process>? = null
        thread(name = "recognizer-start") {
            runCatching { android.os.Process.setThreadPriority(DeviceLimits.RECOGNIZER_NICE) }
                .onFailure { Log.w(TAG, "Recognizer runs with normal priority", it) }
            started = runCatching { builder.start() }
        }.join()
        return started!!.getOrThrow()
    }

    /**
     * Ends recognizers that outlived an earlier app process. Normally Android does that; but two of them at the
     * same time must never happen. Call once at the start, before anything runs. Blocking.
     */
    fun endLeftovers(executables: List<File>, processes: File = File("/proc"), kill: (Int) -> Unit = android.os.Process::killProcess) {
        val paths = executables.map { it.absolutePath }
        processes.listFiles { file -> file.name.all(Char::isDigit) }.orEmpty().forEach { process ->
            // An app only sees its own processes here. The arguments are separated by zero bytes.
            val program = runCatching { File(process, "cmdline").readText().substringBefore('\u0000') }.getOrNull()
            if (program != null && program in paths) kill(process.name.toInt())
        }
    }

    /** Returns once the process has ended without an error and everything it printed was handed over. */
    suspend fun run(
        name: String,
        command: List<String>,
        request: RecognitionRequest,
        onStarted: (Process) -> Unit,
        onStdout: (String) -> Unit,
        onStderr: (String) -> Unit = {}
    ) {
        val process = startBehindTheApp(ProcessBuilder(command).directory(request.workDir))
        try {
            runCatching { onStarted(process) }
            val stderrTail = ArrayDeque<String>()
            val readers = listOf(
                thread(name = "$name-stdout", isDaemon = true) {
                    runCatching { process.inputStream.bufferedReader().forEachLine(onStdout) }
                },
                thread(name = "$name-stderr", isDaemon = true) {
                    runCatching {
                        process.errorStream.bufferedReader().forEachLine { line ->
                            onStderr(line)
                            synchronized(stderrTail) {
                                stderrTail.addLast(line)
                                if (stderrTail.size > 20) stderrTail.removeFirst()
                            }
                        }
                    }
                }
            )
            val finished = runInterruptible { process.waitFor(request.timeoutMs, TimeUnit.MILLISECONDS) }
            if (!finished) {
                throw RecognizerTimeoutException("Transkription nach ${request.timeoutMs / 60_000} min abgebrochen (Zeitlimit).")
            }
            readers.forEach { it.join(READERS_WAIT_MS) }
            val exitCode = process.exitValue()
            if (exitCode != 0) {
                // Recognized text goes to stdout only, so stderr holds settings, paths and progress.
                if (BuildConfig.DEBUG) Log.d(TAG, "$name ended with $exitCode: ${synchronized(stderrTail) { stderrTail.joinToString(" | ") }}")
                throw RecognizerExitException(exitCode, "$name beendet mit Code $exitCode")
            }
        } finally {
            process.destroyForcibly()
            // Gone before its files are removed, so it cannot write new ones afterwards.
            runCatching { process.waitFor(KILL_WAIT_SECONDS, TimeUnit.SECONDS) }
        }
    }
}
