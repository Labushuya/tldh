package dev.bitsbots.tldh.transcription

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.bitsbots.tldh.device.DeviceLimits
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SelfTestTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val dir = File(app.cacheDir, "self-test")
    private var now = 0L
    private val selfTest = SelfTest(dir, { app.assets.open("sentence-de.ulaw") }, clock = { now })

    private val sentence = "Er schrieb Geschichten, wunderbare Geschichten zu ihren Bildern."

    private fun run(engine: RecognitionEngine = RecognitionEngine.TINYASR, limitMs: Long = 20_000, recognize: suspend (RecognitionRequest, RecognitionListener) -> String) = runBlocking {
        val recognizer = object : SpeechRecognizer {
            override val executable = File("fake")
            override val details = ""
            override suspend fun recognize(request: RecognitionRequest, listener: RecognitionListener) =
                RecognitionResult(transcript = recognize(request, listener), words = emptyList(), elapsedMs = 0)
        }
        selfTest.run(engine, recognizer, emptyList(), threads = 2, limitMs = limitMs)
    }

    @Test
    fun aPassedTestTellsTheTimeForOneMinute() {
        var audioMs = 0L
        val result = run { request, listener ->
            audioMs = request.audioMs
            assertEquals(2, request.threads)
            now += 300
            listener.onReady()
            now += 900
            sentence
        }
        // Three times 3.69 s and half a second of silence.
        assertEquals(12_570.0, audioMs.toDouble(), 5.0)
        assertEquals(TestOutcome.PASSED, result!!.outcome)
        assertEquals(300 + 900 * 60_000 / audioMs, result.msPerMinute)
        assertFalse("Nothing stays behind", dir.exists())
    }

    @Test
    fun whisperIsMeasuredByTheWindowsItWorksOn() {
        val result = run(RecognitionEngine.WHISPER) { _, _ -> now += 7_000; sentence }
        // 12.6 s take as long as 30 s, so a minute takes twice that.
        assertEquals(14_000L, result!!.msPerMinute)
        assertEquals(21_000L, SelfTest.msPerMinute(RecognitionEngine.WHISPER, audioMs = 31_000, loadMs = 1_000, workMs = 20_000))
    }

    @Test
    fun theTestSentenceIsCleanSpeech() {
        run { request, _ ->
            val samples = request.pcmFile.readBytes().toList().chunked(2) { (it[0].toInt() and 0xFF) or (it[1].toInt() shl 8) }
            val loudest = samples.maxOf { abs(it) }
            assertTrue("$loudest", loudest in 5_000..32_000)
            // The pause after each of the three sentences.
            assertTrue(samples.takeLast(8_000).all { it == 0 })
            assertEquals(samples.take(1_000), samples.drop(samples.size / 3).take(1_000))
            sentence
        }
        assertTrue("Small enough for the APK", app.assets.open("sentence-de.ulaw").use { it.readBytes() }.size < 100_000)
    }

    @Test
    fun oneMisheardWordIsFineTwoAreNot() {
        assertEquals(TestOutcome.PASSED, run { _, _ -> "er schrieb Geschichten wunderbare Geschichten zu ihren Bilder" }?.outcome)
        assertEquals(TestOutcome.WRONG, run { _, _ -> "Er schrieb Gedichte, wunderbar zu ihren Bildern." }?.outcome)
        assertEquals(TestResult(TestOutcome.WRONG), run { _, _ -> "" })
    }

    @Test
    fun anErrorOfTheRecognizerIsACrash() {
        listOf(RecognizerExitException(139, "x"), RecognizerOutputException("x"), IOException("cannot run program")).forEach { error ->
            assertEquals(TestResult(TestOutcome.CRASHED), run { _, _ -> throw error })
            assertFalse(dir.exists())
        }
    }

    @Test
    fun runningOutOfMemoryIsNoVerdict() {
        listOf(
            RecognizerExitException(137, "x"),
            OutOfMemoryError("x"),
            IOException("Cannot run program \"fake\": error=12, Cannot allocate memory", IOException("error=12, Cannot allocate memory"))
        ).forEach { error ->
            assertNull("$error", run { _, _ -> throw error })
            assertFalse(dir.exists())
        }
    }

    @Test
    fun aTestThatTakesTooLongIsEnded() {
        var ended = false
        val result = run(limitMs = 100) { _, _ ->
            try {
                awaitCancellation()
            } finally {
                ended = true
            }
        }
        assertEquals(TestResult(TestOutcome.TOO_SLOW), result)
        assertTrue(ended)
    }

    // --- Stored results ---

    private val prefs = app.getSharedPreferences("test", Context.MODE_PRIVATE)
    private val results = TestResults(prefs)

    private fun read() = TestResults(prefs).read(RecognitionModels.all)

    @Test
    fun resultsAreKeptPerRecognition() {
        assertEquals(emptyMap<RecognitionModel, TestResult>(), read())
        results.put(TinyAsrGerman, TestResult(TestOutcome.PASSED, 2_400))
        results.put(WhisperModelCatalog.small, TestResult(TestOutcome.TOO_SLOW))
        assertEquals(
            mapOf(TinyAsrGerman to TestResult(TestOutcome.PASSED, 2_400), WhisperModelCatalog.small to TestResult(TestOutcome.TOO_SLOW)),
            read()
        )
        results.remove(TinyAsrGerman)
        assertEquals(setOf<RecognitionModel>(WhisperModelCatalog.small), read().keys)
    }

    @Test
    fun aTestThatTookTheAppDownCountsAsCrashed() {
        results.started(TinyAsrGerman)
        assertEquals(mapOf<RecognitionModel, TestResult>(TinyAsrGerman to TestResult(TestOutcome.CRASHED)), read())
    }

    @Test
    fun limitsFitTogether() {
        assertTrue("Above the group many phones keep on slow cores", DeviceLimits.RECOGNIZER_NICE < android.os.Process.THREAD_PRIORITY_BACKGROUND)
        assertTrue(DeviceLimits.TEST_MAX_MS_WITH_VOICE_NOTE < DeviceLimits.TEST_MAX_MS)
        assertTrue(DeviceLimits.WARM < DeviceLimits.HOT)
    }
}
