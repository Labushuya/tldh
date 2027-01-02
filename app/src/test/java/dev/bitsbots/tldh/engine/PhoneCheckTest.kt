package dev.bitsbots.tldh.engine

import android.os.PowerManager.THERMAL_STATUS_LIGHT
import android.os.PowerManager.THERMAL_STATUS_MODERATE
import android.os.PowerManager.THERMAL_STATUS_SEVERE
import dev.bitsbots.tldh.device.DeviceTier
import dev.bitsbots.tldh.job.JobStatus
import dev.bitsbots.tldh.transcription.RecognitionEngine
import dev.bitsbots.tldh.transcription.TestOutcome
import dev.bitsbots.tldh.transcription.TestResult
import dev.bitsbots.tldh.transcription.TinyAsrGerman
import dev.bitsbots.tldh.transcription.WhisperModelCatalog
import dev.bitsbots.tldh.ui.TldhUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The real engine on a phone that is short of memory, hot, saving power, or has just got a new recognition. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhoneCheckTest : EngineTestBase() {

    private fun useQuick() {
        installModel(TinyAsrGerman)
        engine.activateModel(TinyAsrGerman)
    }

    private fun cooling() = (state as? TldhUiState.Processing)?.info?.cooling == true

    /** Recognizers that run at this moment. Windows adds a process for the console of the first one. */
    private fun running(): Long =
        ProcessHandle.current().children().filter { it.isAlive && !it.info().command().orElse("").endsWith("conhost.exe") }.count()

    // --- Memory ---

    @Test
    fun whisperWaitsForMemoryWithoutLosingTheVoiceNoteOrAnAttempt() {
        phone(ramGb = 3.6, freeMb = 1_200)
        share(voiceNote())
        val waiting = awaitState<TldhUiState.Interrupted>()
        assertEquals("Gerade ist wenig Arbeitsspeicher frei", waiting.problem.headline)
        assertNull(waiting.problem.detail)
        assertTrue(waiting.mayInsist)
        assertEquals(WhisperModelCatalog.base, waiting.triedWith)
        assertEquals(emptyList<String>(), runs())
        assertEquals(0, onDisk().attempts)

        // As often as you like: this is no crash.
        repeat(3) {
            engine.retryInterrupted()
            settle(100)
            awaitState<TldhUiState.Interrupted>()
        }
        assertEquals(0, onDisk().attempts)
        killProcess()
        assertTrue(awaitState<TldhUiState.Interrupted>().mayInsist)

        phone(ramGb = 3.6, freeMb = 2_000)
        engine.retryInterrupted()
        assertEquals("Hallo Welt", awaitState<TldhUiState.Result>().transcription.transcript)
        assertEquals(1, runs().size)
        assertEquals(1, onDisk().attempts)
    }

    @Test
    fun whisperUsersAreNotLockedOut() {
        phone(ramGb = 2.7, freeMb = 500)
        share(voiceNote())
        awaitState<TldhUiState.Interrupted>()
        engine.tryAnyway()
        assertEquals("Hallo Welt", awaitState<TldhUiState.Result>().transcription.transcript)
    }

    @Test
    fun anotherRecognitionGetsByWithLess() {
        installModel(TinyAsrGerman)
        engine.activateModel(WhisperModelCatalog.base)
        phone(ramGb = 3.6, freeMb = 1_200)
        share(voiceNote())
        awaitState<TldhUiState.Interrupted>()
        engine.chooseOtherRecognition()
        engine.useInstalledModel(TinyAsrGerman)
        assertEquals("TinyASR", awaitState<TldhUiState.Result>().transcription.engine)
    }

    @Test
    fun quickOnlyWaitsForRealScarcity() {
        useQuick()
        phone(ramGb = 2.7, freeMb = 900, lowMemory = true)
        share(voiceNote())
        assertFalse("There is no way around this", awaitState<TldhUiState.Interrupted>().mayInsist)
        engine.tryAnyway()
        settle()
        assertEquals(emptyList<String>(), runs())

        phone(ramGb = 2.7, freeMb = 900)
        engine.retryInterrupted()
        awaitState<TldhUiState.Result>()
    }

    // --- Heat and power saving mode ---

    @Test
    fun aHotPhoneLetsTheVoiceNoteWaitAndStartsItByItself() {
        phone(heat = THERMAL_STATUS_SEVERE)
        share(voiceNote())
        await("waiting for the phone to cool down") { cooling() }
        assertEquals("Dein Handy ist zu warm", engine.currentWork()!!.title)
        await("waiting is not counted") { onDisk().attempts == 0 }
        settle()
        assertEquals(emptyList<String>(), runs())

        phone(heat = THERMAL_STATUS_MODERATE)
        val result = awaitState<TldhUiState.Result>()
        assertEquals(1, runs().size)
        assertEquals(1, onDisk().attempts)
        val details = result.summary.technicalDetails.single { it.startsWith("Transkription:") }
        assertTrue(details, details.contains("Threads (weniger, weil das Handy warm war)"))
    }

    @Test
    fun waitingForAHotPhoneCanBeCancelledAndSurvivesTheEndOfTheApp() {
        phone(heat = THERMAL_STATUS_SEVERE)
        storedJob(JobStatus.READY)
        repeat(4) {
            await("waiting for the phone to cool down") { cooling() }
            await("waiting is not counted") { onDisk().attempts == 0 }
            killProcess()
        }
        await("waiting for the phone to cool down") { cooling() }
        engine.endSession(TldhEngine.TOAST_CANCELLED)
        awaitNoJobFiles()
        phone(heat = THERMAL_STATUS_LIGHT)
        settle()
        assertEquals(emptyList<String>(), runs())
        assertEquals(TldhUiState.Idle, state)
    }

    @Test
    fun powerSavingModeDoesNotStopQuick() {
        useQuick()
        phone(powerSave = true)
        share(voiceNote())
        awaitState<TldhUiState.Result>()
    }

    @Test
    fun theSettingsNameOnlyWhatIsInTheWay() {
        installModel(TinyAsrGerman)
        assertEquals(DeviceTier.FULL to 8, engine.phoneTier to engine.phoneRamGb)
        assertEquals(emptyList<String>(), engine.phoneNotes())
        phone(ramGb = 3.6, freeMb = 1_000, heat = THERMAL_STATUS_MODERATE)
        killProcess()
        assertEquals(DeviceTier.BASE to 4, engine.phoneTier to engine.phoneRamGb)
        assertEquals(
            listOf("Dein Handy ist gerade warm. tl;dh arbeitet deshalb etwas langsamer.", "Für „Ausgewogen“ ist gerade zu wenig Arbeitsspeicher frei."),
            engine.phoneNotes()
        )
    }

    // --- Test after loading. The files are there already, so nothing is downloaded. ---

    private fun loadQuick() {
        installModel(TinyAsrGerman)
        engine.downloadModel(TinyAsrGerman)
    }

    @Test
    fun aPassedTestStartsTheWaitingVoiceNote() {
        removeModel()
        share(voiceNote())
        await("setup") { state == TldhUiState.NeedsModel }
        loadQuick()
        assertEquals("Grüße, bis 17:30 Uhr.", awaitState<TldhUiState.Result>().transcription.transcript)
        assertEquals("the test and the voice note", 2, runs().size)
        assertTrue(runs().first().contains("self-test"))
        assertEquals(TestOutcome.PASSED, engine.models.value.tests.getValue(TinyAsrGerman).outcome)
        assertNull(engine.models.value.testing)
        // Still known after a restart.
        val tests = engine.models.value.tests
        killProcess()
        assertEquals(tests, engine.models.value.tests)
    }

    @Test
    fun aFailedTestKeepsTheVoiceNoteAndTheEarlierRecognition() {
        selfTestOutput(QUICK_WORDS, QUICK_DONE)
        // Whisper is in use; the voice note waits because its recognition is gone.
        storedJob(JobStatus.READY, modelId = TinyAsrGerman.id)
        await("setup") { state == TldhUiState.NeedsModel }
        loadQuick()
        val failed = awaitState<TldhUiState.Interrupted>()
        assertEquals("Test nicht bestanden", failed.problem.headline)
        assertTrue(failed.problem.message, failed.problem.message.startsWith("„Schnell“ hat auf diesem Handy einen einfachen Testsatz nicht verstanden."))
        assertEquals(TinyAsrGerman, failed.triedWith)
        val models = engine.models.value
        assertEquals(WhisperModelCatalog.base, models.active)
        assertEquals(listOf(TinyAsrGerman), models.failed)
        assertEquals(JobStatus.READY, onDisk().status)

        engine.chooseOtherRecognition()
        engine.useInstalledModel(WhisperModelCatalog.base)
        assertEquals("whisper.cpp", awaitState<TldhUiState.Result>().transcription.engine)
    }

    @Test
    fun afterAFailedTestTheUserCanStillInsistOnTheRecognition() {
        storedJob(JobStatus.READY, modelId = TinyAsrGerman.id)
        await("setup") { state == TldhUiState.NeedsModel }
        whisper("killed")
        loadQuick()
        awaitState<TldhUiState.Interrupted>()
        assertEquals(TestResult(TestOutcome.CRASHED), engine.models.value.tests[TinyAsrGerman])
        whisper("ok")
        engine.retryInterrupted()
        assertEquals("TinyASR", awaitState<TldhUiState.Result>().transcription.engine)
    }

    @Test
    fun aSlowTestHoldsTheVoiceNoteUpForAFewSecondsOnly() {
        storedJob(JobStatus.READY, modelId = TinyAsrGerman.id)
        await("setup") { state == TldhUiState.NeedsModel }
        whisper("hold")
        loadQuick()
        await("test") { runs().size == 1 }
        // The test never ends by itself. The voice note comes second.
        await("voice note") { runs().size == 2 }
        assertEquals(1L, running())
        assertNull("No verdict", engine.models.value.tests[TinyAsrGerman])
        releaseWhisper()
        awaitState<TldhUiState.Result>()
    }

    @Test
    fun anAppThatDiesDuringTheTestDoesNotTestAgainByItself() {
        storedJob(JobStatus.READY, modelId = TinyAsrGerman.id)
        await("setup") { state == TldhUiState.NeedsModel }
        whisper("hold")
        loadQuick()
        await("test") { runs().size == 1 }
        // What is stored at this moment is all that a dead app leaves behind.
        val prefs = app.getSharedPreferences("tldh_settings", 0)
        val noted = prefs.all.filterKeys { it.startsWith("self_test_") }
        assertEquals(mapOf("self_test_tinyasr-fr-de" to "started"), noted)
        killProcess()
        prefs.edit().putString("self_test_tinyasr-fr-de", "started").commit()

        whisper("ok")
        assertEquals(TestResult(TestOutcome.CRASHED), engine.models.value.tests[TinyAsrGerman])
        assertEquals("The voice note goes on", "TinyASR", awaitState<TldhUiState.Result>().transcription.engine)
        assertEquals("the broken test and the voice note", 2, runs().size)
        assertEquals("It has worked now, but was not measured", TestResult(TestOutcome.PASSED), engine.models.value.tests[TinyAsrGerman])
    }

    @Test
    fun withoutEnoughMemoryTheTestIsLeftOut() {
        phone(ramGb = 2.7, freeMb = 200)
        loadQuick()
        await("loaded") { engine.models.value.active == TinyAsrGerman && !engine.models.value.busy }
        assertEquals(emptyList<String>(), runs())
        assertEquals(emptyMap<Any, Any>(), engine.models.value.tests)
    }

    // --- One at a time ---

    @Test
    fun aVoiceNoteEndsARunningTestAndThereIsNeverASecondRecognizer() {
        useQuick()
        whisper("hold")
        engine.measureSpeed()
        await("test") { runs().size == 1 }
        share(voiceNote())
        var most = 0L
        await("voice note") {
            most = maxOf(most, running())
            runs().size == 2
        }
        assertEquals(1L, maxOf(most, running()))
        assertFalse("The test was ended, not waited for", quickEnded())
        assertNull(engine.models.value.testing)
        releaseWhisper()
        awaitState<TldhUiState.Result>()

        // And no test while a voice note is open and being recognized.
        whisper("hold")
        share(voiceNote())
        await("second voice note") { runs().size == 3 }
        engine.measureSpeed()
        settle()
        assertNull(engine.models.value.testing)
        assertEquals(3, runs().size)
    }

    @Test
    fun aNewRecognitionIsTestedOnlyAfterTheVoiceNoteThatRuns() {
        whisper("hold")
        share(voiceNote())
        await("voice note") { runs().size == 1 }
        loadQuick()
        await("test waits") { engine.models.value.testing == TinyAsrGerman }
        settle()
        assertEquals(1, runs().size)
        assertEquals(1L, running())
        releaseWhisper()
        assertEquals("Hallo Welt", awaitState<TldhUiState.Result>().transcription.transcript)
        await("tested") { engine.models.value.tests[TinyAsrGerman]?.passed == true }
        assertEquals(2, runs().size)
    }

    // --- Speed ---

    @Test
    fun aLongVoiceNoteMeasuresTheSpeedAShortOneDoesNot() {
        useQuick()
        share(voiceNote())
        awaitState<TldhUiState.Result>()
        assertEquals(emptyMap<Any, Any>(), engine.models.value.tests)
        engine.endSession(null)
        awaitNoJobFiles()

        killProcess()
        storedJob(JobStatus.READY, pcm = ByteArray(30 * 32_000))
        awaitState<TldhUiState.Result>()
        val result = engine.models.value.tests.getValue(TinyAsrGerman)
        assertEquals(TestOutcome.PASSED, result.outcome)
        assertTrue("$result", result.msPerMinute!! < 60_000)
    }

    @Test
    fun deletingARecognitionForgetsItsTest() {
        loadQuick()
        await("tested") { TinyAsrGerman in engine.models.value.tests }
        engine.activateModel(WhisperModelCatalog.base)
        engine.deleteModels(listOf(TinyAsrGerman))
        await("deleted") { engine.models.value.tests.isEmpty() }
        killProcess()
        assertEquals(emptyMap<Any, Any>(), engine.models.value.tests)
    }

    @Test
    fun threadsDependOnTheRecognition() {
        val cores = maxOf(Runtime.getRuntime().availableProcessors(), 1)
        assertTrue(engine.autoThreads(RecognitionEngine.TINYASR) in 1..3)
        assertTrue(engine.autoThreads(RecognitionEngine.WHISPER) in 1..maxOf(1, cores - 2))
    }
}
