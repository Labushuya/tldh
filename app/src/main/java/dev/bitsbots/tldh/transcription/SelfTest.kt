package dev.bitsbots.tldh.transcription

import android.annotation.SuppressLint
import android.content.SharedPreferences
import android.util.Log
import dev.bitsbots.tldh.device.DeviceLimits
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.InputStream
import java.util.Locale

enum class TestOutcome(val wire: String) {
    PASSED("passed"),

    /** It ran to its end, but the sentence was not understood. */
    WRONG("wrong"),

    /** It ended with an error, or the app was gone during the test. */
    CRASHED("crashed"),
    TOO_SLOW("too-slow")
}

/** How a recognition did on this phone. [msPerMinute]: what it needs for one minute of audio, once that is known. */
data class TestResult(val outcome: TestOutcome, val msPerMinute: Long? = null) {
    val passed: Boolean get() = outcome == TestOutcome.PASSED
}

/**
 * Lets a recognition transcribe a German sentence that comes with the app, checks the words and takes the time. It
 * uses nothing of a voice note and its own folder [dir].
 */
class SelfTest(
    private val dir: File,
    /** 16 kHz mono mu-law, see THIRD_PARTY_NOTICES.md. */
    private val sentence: () -> InputStream,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 }
) {
    /** Null without a verdict: memory ran out, and that is not the recognition's fault. */
    suspend fun run(engine: RecognitionEngine, recognizer: SpeechRecognizer, modelFiles: List<File>, threads: Int, limitMs: Long): TestResult? =
        withContext(Dispatchers.IO) {
            try {
                dir.mkdirs()
                val pcm = File(dir, "sentence.pcm").apply { writeBytes(audio()) }
                val request = RecognitionRequest(pcm, SAMPLE_RATE, modelFiles, dir, threads)
                val started = clock()
                var ready = started
                val result = withTimeoutOrNull(limitMs) {
                    recognizer.recognize(request, RecognitionListener(onReady = { ready = clock() }))
                }
                val ended = clock()
                when {
                    result == null -> TestResult(TestOutcome.TOO_SLOW)
                    !understood(result.transcript) -> TestResult(TestOutcome.WRONG)
                    else -> TestResult(TestOutcome.PASSED, msPerMinute(engine, request.audioMs, loadMs = ready - started, workMs = ended - ready))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                Log.w(TAG, "Self-test ended with an error: ${error.javaClass.simpleName}")
                when {
                    isMemoryShort(error) -> null
                    error is Exception -> TestResult(TestOutcome.CRASHED)
                    else -> throw error
                }
            } finally {
                dir.deleteRecursively()
            }
        }

    private fun audio(): ByteArray {
        val once = decodeMuLaw(sentence().use { it.readBytes() }) + ByteArray((DeviceLimits.TEST_PAUSE_MS * SAMPLE_RATE / 1000 * 2).toInt())
        return ByteArray(once.size * DeviceLimits.TEST_REPEATS) { once[it % once.size] }
    }

    companion object {
        private const val TAG = "SelfTest"
        private const val SAMPLE_RATE = 16_000

        /** "Er schrieb Geschichten, wunderbare Geschichten zu ihren Bildern." */
        private val MAIN_WORDS = setOf("schrieb", "geschichten", "wunderbare", "bildern")

        internal fun understood(transcript: String): Boolean {
            val words = transcript.lowercase(Locale.GERMAN).split(Regex("""[^\p{L}]+""")).toSet()
            return MAIN_WORDS.count { it in words } >= DeviceLimits.TEST_MIN_WORDS
        }

        /** Loading the model counts once, the work on the audio for a whole minute of it. */
        fun msPerMinute(engine: RecognitionEngine, audioMs: Long, loadMs: Long, workMs: Long): Long {
            val windows = (audioMs + engine.windowMs - 1) / engine.windowMs
            val done = if (engine.fixedWindow) windows * engine.windowMs else audioMs
            return loadMs + workMs * 60_000 / done.coerceAtLeast(1)
        }

        /** G.711 mu-law to PCM16, little endian. */
        internal fun decodeMuLaw(bytes: ByteArray): ByteArray {
            val pcm = ByteArray(bytes.size * 2)
            bytes.forEachIndexed { i, byte ->
                val v = byte.toInt().inv() and 0xFF
                val level = (((v and 15) * 8 + 132) shl (v shr 4 and 7)) - 132
                val sample = if (v and 128 != 0) -level else level
                pcm[2 * i] = sample.toByte()
                pcm[2 * i + 1] = (sample shr 8).toByte()
            }
            return pcm
        }
    }
}

/**
 * The last [TestResult] per recognition. Holds no word of a voice note.
 *
 * A test is noted before it starts. If the app is gone before it ends, the next start finds that note and takes
 * the test for failed. It never starts one by itself, so a test that takes the app down cannot do so again.
 */
class TestResults(private val prefs: SharedPreferences) {
    fun read(models: List<RecognitionModel>): Map<RecognitionModel, TestResult> = buildMap {
        models.forEach { model -> decode(prefs.getString(key(model), null))?.let { put(model, it) } }
    }

    /** Written at once, not in the background: the app may be gone a moment later. */
    @SuppressLint("ApplySharedPref")
    fun started(model: RecognitionModel) {
        prefs.edit().putString(key(model), STARTED).commit()
    }

    fun put(model: RecognitionModel, result: TestResult) {
        prefs.edit().putString(key(model), listOfNotNull(result.outcome.wire, result.msPerMinute).joinToString(":")).apply()
    }

    fun remove(model: RecognitionModel) {
        prefs.edit().remove(key(model)).apply()
    }

    private fun decode(stored: String?): TestResult? {
        if (stored == null) return null
        if (stored == STARTED) return TestResult(TestOutcome.CRASHED)
        val outcome = TestOutcome.entries.firstOrNull { it.wire == stored.substringBefore(':') } ?: return null
        return TestResult(outcome, stored.substringAfter(':', "").toLongOrNull())
    }

    private fun key(model: RecognitionModel) = "self_test_${model.id}"

    private companion object {
        const val STARTED = "started"
    }
}
