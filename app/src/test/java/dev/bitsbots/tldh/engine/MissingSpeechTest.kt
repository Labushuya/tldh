package dev.bitsbots.tldh.engine

import dev.bitsbots.tldh.job.JobCodec
import dev.bitsbots.tldh.job.JobStatus
import dev.bitsbots.tldh.job.JobStore
import dev.bitsbots.tldh.transcription.SpeechGap
import dev.bitsbots.tldh.transcription.TestSounds
import dev.bitsbots.tldh.transcription.TestSounds.silence
import dev.bitsbots.tldh.transcription.TestSounds.voice
import dev.bitsbots.tldh.transcription.TinyAsrGerman
import dev.bitsbots.tldh.transcription.TranscriptionStatus
import dev.bitsbots.tldh.ui.TldhUiState
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Speech without words in the real engine, with either recognition: found, stored and back after a restart. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MissingSpeechTest : EngineTestBase() {
    /** Words for the first and the last three seconds of twelve. */
    private val beginning = piece(6, "Ich" to 0, "komme" to 1, "nicht" to 2)
    private val end = piece(12, "am" to 9, "Samstag" to 10, "Abend." to 11)
    private val allSpeech = """{"type":"speech","sections":[[0.00,12.00]]}"""

    private fun piece(position: Int, vararg words: Pair<String, Int>) =
        """{"type":"words","position":$position.00,"words":[${list(*words)}]}"""

    private fun list(vararg words: Pair<String, Int>) =
        words.joinToString(",") { (text, second) -> """{"text":"$text","start":$second.00,"end":${second + 1}.00,"p":0.95}""" }

    private fun quickResult(vararg lines: String): TldhUiState.Result {
        removeModel()
        installModel(TinyAsrGerman)
        quickOutput(*lines, QUICK_DONE)
        storedJob(JobStatus.READY, pcm = TestSounds.pcm(12_000L to voice()))
        return awaitState()
    }

    @Test
    fun quickGapIsFoundStoredAndRestored() {
        val result = quickResult(beginning, end, allSpeech)
        val gap = result.transcription.gaps.single()
        assertEquals(SpeechGap(3_000, 9_000), gap)
        assertTrue(result.transcription.muchMissing)
        assertEquals("Ich komme nicht am Samstag Abend.", result.transcription.transcript)
        assertTrue(result.summary.tldr, result.summary.tldr.contains("Ich komme nicht …"))
        assertTrue(result.summary.note!!.endsWith("Nicht verstanden:\n• 0:03–0:09"))
        assertNotNull(result.summary.technicalDetails.singleOrNull { it == "Gesprochen, aber ohne Text: 1 (zusammen 6 s)" })
        assertEquals(listOf(gap), onDisk().gaps)

        killProcess()
        val restored = awaitState<TldhUiState.Result>()
        assertEquals(result.transcription.gaps, restored.transcription.gaps)
        assertTrue(restored.transcription.muchMissing)
        assertEquals(result.summary, restored.summary)
        assertEquals("only the first run", 1, runs().size)
    }

    @Test
    fun wordsOfTheSecondTryCloseTheGap() {
        val result = quickResult(beginning, end, """{"type":"found","words":[${list("zum" to 3, "Training," to 4, "aber" to 5, "ich" to 6, "komme" to 7, "danach" to 8)}]}""", allSpeech)
        assertEquals("Ich komme nicht zum Training, aber ich komme danach am Samstag Abend.", result.transcription.transcript)
        assertEquals(emptyList<SpeechGap>(), result.transcription.gaps)
        assertFalse(result.transcription.muchMissing)
        assertEquals(12, onDisk().words.size)
    }

    /** Whisper reports words only, here "Hallo Welt" in the first second. */
    @Test
    fun whisperGapIsFoundTheSameWay() {
        storedJob(JobStatus.READY, pcm = TestSounds.pcm(7_000L to voice(), 5_000L to silence()))
        val result = awaitState<TldhUiState.Result>()
        assertEquals("whisper.cpp", result.transcription.engine)
        val gap = result.transcription.gaps.single()
        assertEquals(1_000.0, gap.startMs.toDouble(), 100.0)
        assertEquals(7_000.0, gap.endMs.toDouble(), 300.0)
        assertEquals(listOf(gap), onDisk().gaps)
    }

    @Test
    fun speechWithoutASingleWordIsNotCalledSilence() {
        val result = quickResult(allSpeech)
        assertEquals(TranscriptionStatus.FAILED, result.transcription.status)
        assertEquals("In dieser Aufnahme wird gesprochen, aber es wurde kein Wort verstanden.", result.transcription.message)
        assertEquals(listOf(SpeechGap(0, 12_000)), result.transcription.gaps)
    }

    @Test
    fun resultFromBeforeTheUpdateIsShownAsBefore() {
        val job = storedJob(JobStatus.DONE, attempts = 1)
        File(jobs, "${job.id}/${JobStore.STATE_NAME}").writeText(JSONObject(JobCodec.encode(job)).apply { remove("gaps") }.toString())
        val result = awaitState<TldhUiState.Result>()
        assertEquals("Ich komme nicht um 17 Uhr.", result.transcription.transcript)
        assertEquals(emptyList<SpeechGap>(), result.transcription.gaps)
        assertFalse(result.transcription.muchMissing)
    }
}
