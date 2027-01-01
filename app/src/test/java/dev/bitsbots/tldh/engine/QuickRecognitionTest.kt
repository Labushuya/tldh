package dev.bitsbots.tldh.engine

import dev.bitsbots.tldh.job.JobCodec
import dev.bitsbots.tldh.job.JobStatus
import dev.bitsbots.tldh.job.JobStore
import dev.bitsbots.tldh.transcription.TinyAsrGerman
import dev.bitsbots.tldh.transcription.TranscriptionStatus
import dev.bitsbots.tldh.transcription.WhisperModelCatalog
import dev.bitsbots.tldh.ui.TldhUiState
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** "Schnell" (TinyASR) in the real engine: which recognition is used, and the same safety as with Whisper. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class QuickRecognitionTest : EngineTestBase() {

    private fun onlyQuickInstalled() {
        removeModel()
        installModel(TinyAsrGerman)
    }

    // --- New and existing installations ---

    @Test
    fun newInstallationIsOfferedQuickAndLoadsNothingByItself() {
        removeModel()
        share(voiceNote())
        await("setup") { state == TldhUiState.NeedsModel }
        settle()
        val models = engine.models.value
        assertSame(TinyAsrGerman, models.recommended)
        assertNull(models.active)
        assertNull(models.download)
        assertFalse(File(app.filesDir, TinyAsrGerman.directory).exists())

        installModel(TinyAsrGerman)
        engine.useInstalledModel(TinyAsrGerman)
        assertEquals("Grüße, bis 17:30 Uhr.", awaitState<TldhUiState.Result>().transcription.transcript)
    }

    @Test
    fun whisperUsersKeepWhisperAndGetQuickSuggested() {
        share(voiceNote())
        val result = awaitState<TldhUiState.Result>()
        assertEquals("whisper.cpp", result.transcription.engine)
        assertEquals("Hallo Welt", result.transcription.transcript)
        assertEquals(WhisperModelCatalog.base.id, onDisk().modelId)
        assertTrue(engine.models.value.suggestsQuick)
        assertFalse(File(app.filesDir, TinyAsrGerman.directory).exists())
    }

    @Test
    fun afterSwitchingTheOldModelCanBeDeleted() {
        installModel(TinyAsrGerman)
        engine.activateModel(TinyAsrGerman)
        val models = engine.models.value
        assertFalse(models.suggestsQuick)
        assertEquals(listOf(WhisperModelCatalog.base), models.unused)
        engine.deleteModels(models.unused)
        await("deleted") { engine.models.value.installed == listOf(TinyAsrGerman) }
        assertSame(TinyAsrGerman, engine.models.value.active)
        assertTrue(File(app.filesDir, "whisper-models").list()!!.isEmpty())
    }

    // --- The result ---

    @Test
    fun resultHasWordTimesMarksAndNamesTheRecognition() {
        onlyQuickInstalled()
        share(voiceNote())
        val result = awaitState<TldhUiState.Result>()
        assertEquals(TranscriptionStatus.COMPLETED, result.transcription.status)
        val time = result.transcription.words[2]
        assertEquals("17:30", time.text)
        assertEquals(600L, time.startMs)
        assertEquals(880L, time.endMs)
        assertTrue(result.transcription.pcmFile!!.isFile)
        assertEquals(listOf(time), result.summary.checks.map { it.word })
        assertEquals(setOf("bis 17:30 Uhr"), result.summary.unsurePhrases.keys)
        val details = result.summary.technicalDetails.single { it.startsWith("Transkription:") }
        assertTrue(details, details.startsWith("Transkription: TinyASR · TinyASR (Schnell) · "))
        assertTrue(details, details.contains("Threads (automatisch)"))

        // The same after a restart.
        killProcess()
        val restored = awaitState<TldhUiState.Result>()
        assertEquals(result.transcription.words, restored.transcription.words)
        assertEquals(details, restored.summary.technicalDetails.single { it.startsWith("Transkription:") })
        assertEquals(1, runs().size)
    }

    @Test
    fun recordingWithoutSpeechIsSaidPlainly() {
        onlyQuickInstalled()
        quickOutput(QUICK_DONE)
        share(voiceNote())
        val result = awaitState<TldhUiState.Result>()
        assertEquals(TranscriptionStatus.FAILED, result.transcription.status)
        assertEquals("In dieser Aufnahme wurde keine Sprache erkannt.", result.transcription.message)
    }

    @Test
    fun progressFollowsTheRecordingAndNeverGoesBack() {
        onlyQuickInstalled()
        quickOutput(QUICK_WORDS, """{"type":"words","position":0.40,"words":[]}""", QUICK_DONE)
        storedJob(JobStatus.READY)
        whisper("hold")
        fun info() = (state as? TldhUiState.Processing)?.info
        await("half") { info()?.progress == 50 && info()?.liveText == "Grüße, bis 17:30 Uhr." }
        assertEquals(20_000, info()!!.windowMs)
        releaseWhisper()
        awaitState<TldhUiState.Result>()
    }

    // --- Crash safety ---

    @Test
    fun interruptedJobContinuesWithTheRecognitionItWasStartedWith() {
        installModel(TinyAsrGerman)
        // In use since then: Whisper.
        app.getSharedPreferences("tldh_settings", 0).edit().putString("whisper_model_id", WhisperModelCatalog.base.id).commit()
        storedJob(JobStatus.TRANSCRIBING, attempts = 1, modelId = TinyAsrGerman.id)
        assertEquals("TinyASR", awaitState<TldhUiState.Result>().transcription.engine)
        assertTrue(runs().single(), runs().single().startsWith("tinyasr "))
    }

    @Test
    fun jobFromBeforeTheUpdateUsesTheModelInUse() {
        val job = storedJob(JobStatus.TRANSCRIBING, attempts = 1)
        val stateFile = File(jobs, "${job.id}/${JobStore.STATE_NAME}")
        stateFile.writeText(JSONObject(JobCodec.encode(job)).apply { remove("modelId") }.toString())
        assertEquals("whisper.cpp", awaitState<TldhUiState.Result>().transcription.engine)
    }

    @Test
    fun jobWhoseModelIsGoneAsksInTheSetupInsteadOfFailing() {
        storedJob(JobStatus.TRANSCRIBING, attempts = 1, modelId = TinyAsrGerman.id)
        await("setup") { state == TldhUiState.NeedsModel }
        settle()
        assertEquals(emptyList<String>(), runs())
        assertEquals(1, onDisk().attempts)

        engine.useInstalledModel(WhisperModelCatalog.base)
        assertEquals("whisper.cpp", awaitState<TldhUiState.Result>().transcription.engine)
        assertEquals(WhisperModelCatalog.base.id, onDisk().modelId)
    }

    @Test
    fun jobWithAnUnknownModelAsksToo() {
        storedJob(JobStatus.READY, modelId = "from-a-later-version")
        await("setup") { state == TldhUiState.NeedsModel }
    }

    @Test
    fun endedRecognitionKeepsTheJobAndARetryUsesItAgain() {
        onlyQuickInstalled()
        whisper("killed")
        share(voiceNote())
        val failed = awaitState<TldhUiState.Interrupted>()
        assertEquals("Erkennung beendet, Code 137", failed.problem.detail)
        assertEquals(TinyAsrGerman.id, onDisk().modelId)
        whisper("ok")
        engine.retryInterrupted()
        awaitState<TldhUiState.Result>()
    }

    @Test
    fun cutOffOutputIsAFailureAndNotAShortTranscript() {
        onlyQuickInstalled()
        listOf(arrayOf(QUICK_WORDS), arrayOf(QUICK_WORDS, QUICK_WORDS.take(90)), arrayOf(QUICK_WORDS.take(90), QUICK_DONE)).forEach { lines ->
            quickOutput(*lines)
            share(voiceNote())
            val failed = awaitState<TldhUiState.Interrupted>()
            assertEquals("Erkennung abgebrochen", failed.problem.headline)
            assertEquals("Die Ausgabe der Erkennung ist unvollständig.", failed.problem.detail)
            engine.discardInterrupted()
            awaitNoJobFiles()
        }
    }

    @Test
    fun cancellingEndsTheProcessAndTheJob() {
        onlyQuickInstalled()
        whisper("hold")
        share(voiceNote())
        await("tinyasr running") { runs().size == 1 }
        engine.endSession(TldhEngine.TOAST_CANCELLED)
        awaitNoJobFiles()
        releaseWhisper()
        settle(1_000)
        assertFalse("tinyasr-cli was not stopped", quickEnded())
        assertEquals(TldhUiState.Idle, state)
    }

    @Test
    fun twoCrashesAskBeforeAThirdRun() {
        onlyQuickInstalled()
        storedJob(JobStatus.READY)
        whisper("hold")
        repeat(2) { run ->
            await("run ${run + 1}") { engine.flow.value is TldhUiState.Processing && runs().size == run + 1 }
            killProcess()
        }
        assertEquals(RunFailures.INTERRUPTED, awaitState<TldhUiState.Interrupted>().problem)
    }

    @Test
    fun filesOfADeadWhisperRunAreRemovedAndQuickLeavesNone() {
        onlyQuickInstalled()
        val job = storedJob(JobStatus.TRANSCRIBING, attempts = 1)
        listOf("wav", "json", "txt").forEach { File(jobs, "${job.id}/tldh-whisper-1.$it").writeText("left over") }
        awaitState<TldhUiState.Result>()
        assertEquals(setOf(JobStore.STATE_NAME, JobStore.PCM_NAME), File(jobs, job.id).list()!!.toSet())
    }
}
