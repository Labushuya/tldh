package dev.bitsbots.tldh.engine

import dev.bitsbots.tldh.job.HeldFile
import dev.bitsbots.tldh.job.JobStatus
import dev.bitsbots.tldh.job.JobStore
import dev.bitsbots.tldh.transcription.TinyAsrGerman
import dev.bitsbots.tldh.transcription.WhisperModelCatalog
import dev.bitsbots.tldh.ui.TldhUiState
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
import java.io.RandomAccessFile

/** Ways out when a recognition keeps failing, its files are damaged or only half there, or the job cannot be read. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OtherRecognitionTest : EngineTestBase() {

    /** "Schnell" is in use and fails every time; Whisper works. */
    private fun quickAlwaysFails() {
        installModel(TinyAsrGerman)
        engine.activateModel(TinyAsrGerman)
        quickOutput(QUICK_WORDS)
    }

    // --- Another recognition ---

    @Test
    fun aVoiceNoteThatKeepsFailingGoesOnWithTheRecognitionTheUserPicks() {
        quickAlwaysFails()
        share(voiceNote())
        assertSame(TinyAsrGerman, awaitState<TldhUiState.Interrupted>().triedWith)
        engine.retryInterrupted()
        await("second failure") { runs().size == 2 && state is TldhUiState.Interrupted }
        val job = onDisk()
        assertEquals(2, job.attempts)

        engine.chooseOtherRecognition()
        assertFalse((state as TldhUiState.ChooseRecognition).reload)
        assertEquals("Nothing changes until one is picked", job, onDisk())

        engine.useInstalledModel(WhisperModelCatalog.base)
        assertEquals("Hallo Welt", awaitState<TldhUiState.Result>().transcription.transcript)
        assertEquals(job.id, onDisk().id)
        assertEquals(WhisperModelCatalog.base.id, onDisk().modelId)
        assertEquals("The attempts of the other recognition do not count", 1, onDisk().attempts)
        assertEquals(WhisperModelCatalog.base, engine.models.value.active)
    }

    @Test
    fun closingTheChoiceLeadsBackAndKeepsTheVoiceNote() {
        quickAlwaysFails()
        share(voiceNote())
        val question = awaitState<TldhUiState.Interrupted>()
        engine.chooseOtherRecognition()
        engine.closeChoice()
        assertEquals(question, state)
        engine.chooseOtherRecognition()

        // The same after the app was killed on that screen.
        killProcess()
        assertSame(TinyAsrGerman, awaitState<TldhUiState.Interrupted>().triedWith)
        assertEquals(JobStatus.TRANSCRIBING, onDisk().status)
        engine.discardInterrupted()
        awaitNoJobFiles()
    }

    @Test
    fun afterTwoCrashesAnotherRecognitionIsOfferedToo() {
        installModel(TinyAsrGerman)
        storedJob(JobStatus.TRANSCRIBING, attempts = 2, modelId = TinyAsrGerman.id)
        assertSame(TinyAsrGerman, awaitState<TldhUiState.Interrupted>().triedWith)
        engine.chooseOtherRecognition()
        engine.useInstalledModel(WhisperModelCatalog.base)
        assertEquals("whisper.cpp", awaitState<TldhUiState.Result>().transcription.engine)
    }

    @Test
    fun anotherRecognitionIsNotOfferedWhereItWouldNotHelp() {
        storedJob(JobStatus.DONE, attempts = 1, resultOpens = 2)
        assertNull(awaitState<TldhUiState.Interrupted>().triedWith)
        engine.chooseOtherRecognition()
        assertTrue(state is TldhUiState.Interrupted)
        engine.discardInterrupted()
        awaitNoJobFiles()

        // There is no working copy yet.
        assertTrue(jobs.deleteRecursively())
        jobs.writeText("a file where the folder should be")
        share(voiceNote())
        assertNull(awaitState<TldhUiState.Interrupted>().triedWith)
    }

    @Test
    fun cancelInAnOldNotificationEndsTheVoiceNoteAlsoDuringTheChoice() {
        quickAlwaysFails()
        share(voiceNote())
        awaitState<TldhUiState.Interrupted>()
        engine.chooseOtherRecognition()
        engine.endSession(TldhEngine.TOAST_CANCELLED)
        assertEquals(TldhUiState.Idle, state)
        awaitNoJobFiles()
    }

    // --- Damaged files ---

    @Test
    fun nothingUnderstoodWithADamagedModelIsNotCalledSilence() {
        installModel(TinyAsrGerman)
        engine.activateModel(TinyAsrGerman)
        val file = damageModel(TinyAsrGerman)
        quickOutput(QUICK_DONE)
        share(voiceNote())
        val failed = awaitState<TldhUiState.Interrupted>()
        assertEquals("Erkennung beschädigt", failed.problem.headline)
        assertTrue(failed.problem.message, failed.problem.message.contains("„Schnell“"))
        assertEquals("Modelldatei beschädigt", failed.problem.detail)
        assertTrue(failed.damaged)
        assertFalse("The next download has to replace it", file.exists())
        assertFalse(TinyAsrGerman in engine.models.value.installed)
        assertEquals(JobStatus.TRANSCRIBING, onDisk().status)

        // In the place of the download: the files are there again when it looks for what is missing.
        installModel(TinyAsrGerman)
        quickOutput(QUICK_WORDS, QUICK_DONE)
        engine.reloadRecognition()
        assertEquals("Grüße, bis 17:30 Uhr.", awaitState<TldhUiState.Result>().transcription.transcript)
        assertEquals(TinyAsrGerman.id, onDisk().modelId)
    }

    @Test
    fun aRecognitionThatFailsWithADamagedModelSaysSoToo() {
        quickAlwaysFails()
        damageModel(TinyAsrGerman)
        share(voiceNote())
        assertTrue(awaitState<TldhUiState.Interrupted>().damaged)
        engine.retryInterrupted()
        await("setup instead of a run without a model") { state == TldhUiState.NeedsModel }
        assertEquals(1, runs().size)
    }

    @Test
    fun damagedWhisperModelsAreFoundTheSameWay() {
        damageModel(WhisperModelCatalog.base)
        whisper("empty")
        share(voiceNote())
        assertTrue(awaitState<TldhUiState.Interrupted>().damaged)
    }

    @Test
    fun aRunEndedByAndroidIsNotBlamedOnTheModel() {
        damageModel(WhisperModelCatalog.base)
        whisper("killed")
        share(voiceNote())
        assertFalse(awaitState<TldhUiState.Interrupted>().damaged)
    }

    // --- Half loaded ---

    private fun halfLoaded() {
        installModel(TinyAsrGerman)
        assertTrue(modelFile(TinyAsrGerman, TinyAsrGerman.voiceActivity).delete())
        RandomAccessFile(File(app.filesDir, "tinyasr-models/silero_vad.onnx.part"), "rw").use { it.setLength(1_000_000) }
    }

    @Test
    fun aHalfLoadedModelCountsAsStorageAndCanBeDeleted() {
        halfLoaded()
        val models = engine.models.value
        assertEquals(listOf(WhisperModelCatalog.base), models.installed)
        assertEquals(mapOf(TinyAsrGerman to TinyAsrGerman.recognizer.sizeBytes + 1_000_000), models.unfinished)
        assertEquals(WhisperModelCatalog.base.sizeBytes + TinyAsrGerman.recognizer.sizeBytes + 1_000_000, models.storageBytes)
        assertEquals(listOf(TinyAsrGerman), models.unused)

        engine.deleteModels(models.unused)
        await("deleted") { engine.models.value.unfinished.isEmpty() }
        assertTrue(File(app.filesDir, "tinyasr-models").list()!!.isEmpty())
        assertEquals(listOf(WhisperModelCatalog.base), engine.models.value.installed)
        assertEquals(WhisperModelCatalog.base.sizeBytes, engine.models.value.storageBytes)
    }

    @Test
    fun deletingOneWhisperModelKeepsAnUnfinishedOneInTheSameFolder() {
        val rest = File(app.filesDir, "whisper-models/ggml-small-q5_1.bin.part").apply { writeBytes(ByteArray(2_000_000)) }
        engine.deleteModels(listOf(WhisperModelCatalog.base))
        await("deleted") { engine.models.value.installed.isEmpty() }
        assertEquals(mapOf<Any, Long>(WhisperModelCatalog.small to 2_000_000L), engine.models.value.unfinished)
        assertTrue(rest.isFile)
    }

    // --- state.json that cannot be read for a while ---

    private fun hold(id: String) = HeldFile(File(jobs, "$id/${JobStore.STATE_NAME}"))

    @Test
    fun aStateThatIsHeldForAMomentAtTheStartIsReadAgain() {
        val job = storedJob(JobStatus.DONE, attempts = 1)
        val held = hold(job.id)
        assertEquals(TldhUiState.Idle, state)
        Thread.sleep(100)
        held.close()
        assertEquals("Ich komme nicht um 17 Uhr.", awaitState<TldhUiState.Result>().transcription.transcript)
    }

    @Test
    fun aVoiceNoteThatCannotBeReadIsNotPassedOverInSilence() {
        val job = storedJob(JobStatus.DONE, attempts = 1)
        hold(job.id).use {
            assertEquals(RunFailures.NOT_READABLE, awaitState<TldhUiState.Interrupted>().problem)
            engine.retryInterrupted()
            settle(600)
            assertEquals(RunFailures.NOT_READABLE, (state as TldhUiState.Interrupted).problem)
            assertTrue(File(jobs, job.id).isDirectory)
        }
        engine.retryInterrupted()
        assertEquals("Ich komme nicht um 17 Uhr.", awaitState<TldhUiState.Result>().transcription.transcript)
    }

    @Test
    fun aVoiceNoteThatCannotBeReadCanBeDiscardedOrReplaced() {
        listOf({ engine.discardInterrupted() }, { share(voiceNote()) }).forEach { end ->
            val job = storedJob(JobStatus.DONE, attempts = 1)
            val held = hold(job.id)
            awaitState<TldhUiState.Interrupted>()
            held.close()
            end()
            await("old job gone") { files().none { it.contains(job.id) } }
            await("result of the new one, or the start") { state is TldhUiState.Result || state == TldhUiState.Idle }
            engine.endSession(null)
            awaitNoJobFiles()
            killProcess()
        }
    }
}
