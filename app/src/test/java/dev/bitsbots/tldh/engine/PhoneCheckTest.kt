package dev.bitsbots.tldh.engine

import android.content.Intent
import android.os.Looper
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager
import java.util.concurrent.TimeUnit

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

    /** On a phone with 3 or 4 GB it would otherwise ask for every voice note. */
    @Test
    fun startingAnywayIsKeptForThisRecognitionUntilItIsTakenBack() {
        phone(ramGb = 3.6, freeMb = 1_200)
        share(voiceNote())
        awaitState<TldhUiState.Interrupted>()
        engine.tryAnyway()
        awaitState<TldhUiState.Result>()
        assertEquals(setOf(WhisperModelCatalog.base), engine.models.value.startsAnyway)
        assertEquals("Nothing is in the way any more", emptyList<String>(), engine.phoneNotes())

        killProcess()
        share(voiceNote())
        await("second voice note without a question") { runs().size == 2 && state is TldhUiState.Result }

        engine.askAboutMemoryAgain(WhisperModelCatalog.base)
        share(voiceNote())
        awaitState<TldhUiState.Interrupted>()
        killProcess()
        assertEquals(emptySet<Any>(), engine.models.value.startsAnyway)
    }

    @Test
    fun onAPhoneWithLittleMemoryQuickIsOfferedAsTheBetterWay() {
        phone(ramGb = 3.6, freeMb = 1_200)
        share(voiceNote())
        assertTrue(awaitState<TldhUiState.Interrupted>().quickInstead)
        // In the place of the download: the files are there when it looks for what is missing.
        installModel(TinyAsrGerman)
        engine.continueWithQuick()
        assertEquals("TinyASR", awaitState<TldhUiState.Result>().transcription.engine)
        assertEquals(TinyAsrGerman, engine.models.value.active)

        // With "Schnell" in use there is nothing better to offer.
        phone(ramGb = 3.6, freeMb = 1_200, lowMemory = true)
        share(voiceNote())
        assertFalse(awaitState<TldhUiState.Interrupted>().quickInstead)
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

    /** One step, not many small ones: the clock of the test moves on at once. */
    private fun waitMinutes(minutes: Long) = shadowOf(Looper.getMainLooper()).idleFor(minutes, TimeUnit.MINUTES)

    private fun awaitCooling() {
        await("waiting for the phone to cool down") { cooling() }
        await("waiting is not counted") { onDisk().attempts == 0 }
    }

    @Test
    fun aPhoneThatStaysHotAsksAfterAQuarterOfAnHour() {
        phone(heat = THERMAL_STATUS_SEVERE)
        share(voiceNote())
        awaitCooling()
        waitMinutes(13)
        settle(100)
        assertTrue(cooling())
        waitMinutes(3)
        val question = awaitState<TldhUiState.Interrupted>()
        assertEquals("Dein Handy ist noch zu warm", question.problem.headline)
        assertTrue(question.mayInsist)
        assertNull("Another recognition would not help", question.triedWith)
        assertEquals(0, onDisk().attempts)
        assertNull("The service has nothing to do", engine.currentWork())

        // "Erneut versuchen" waits once more.
        engine.retryInterrupted()
        awaitCooling()
        assertEquals(emptyList<String>(), runs())
        waitMinutes(16)
        awaitState<TldhUiState.Interrupted>()
        engine.tryAnyway()
        awaitState<TldhUiState.Result>()
        assertEquals(1, runs().size)
        assertEquals(1, onDisk().attempts)
        assertEquals("Only memory is kept for the next time", emptySet<Any>(), engine.models.value.startsAnyway)
        share(voiceNote())
        await("the next voice note waits again") { cooling() }
    }

    @Test
    fun aVoiceNoteThatWaitsForAHotPhoneEndsAfter24HoursToo() {
        listOf(true, false).forEach { userComesBack ->
            phone(heat = THERMAL_STATUS_SEVERE)
            val job = storedJob(JobStatus.READY, createdAtMs = System.currentTimeMillis() - DAY_MS + 3_000)
            await("waiting for the phone to cool down") { cooling() }
            await("24 hours") { System.currentTimeMillis() - job.createdAtMs >= DAY_MS }
            if (userComesBack) engine.onVisible() else waitMinutes(1)
            await("start") { state == TldhUiState.Idle }
            assertEquals(TldhEngine.TOAST_EXPIRED, engine.toast.value)
            awaitNoJobFiles()
            assertEquals(emptyList<String>(), runs())
            killProcess()
        }
    }

    @Test
    fun whileWaitingForAHotPhoneTheProcessorMaySleep() {
        phone(heat = THERMAL_STATUS_SEVERE)
        share(voiceNote())
        await("waiting for the phone to cool down") { cooling() }
        val service = Robolectric.buildService(TldhWorkService::class.java, Intent(app, TldhWorkService::class.java)).create()
        val wakeLock = ShadowPowerManager.getLatestWakeLock()
        service.startCommand(0, 1)
        assertFalse(wakeLock.isHeld)

        whisper("hold")
        phone()
        await("whisper running") { runs().size == 1 }
        await("wake lock") { wakeLock.isHeld }
        releaseWhisper()
        awaitState<TldhUiState.Result>()
        service.destroy()
        assertFalse(wakeLock.isHeld)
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
        whisper("crashed")
        loadQuick()
        awaitState<TldhUiState.Interrupted>()
        assertEquals(TestResult(TestOutcome.CRASHED), engine.models.value.tests[TinyAsrGerman])
        whisper("ok")
        engine.retryInterrupted()
        assertEquals("TinyASR", awaitState<TldhUiState.Result>().transcription.engine)
    }

    @Test
    fun aTestEndedByAndroidIsNoVerdictAndTheRecognitionIsUsed() {
        whisper("killed")
        loadQuick()
        await("loaded") { engine.models.value.active == TinyAsrGerman && !engine.models.value.busy }
        assertEquals(1, runs().size)
        assertEquals(emptyMap<Any, Any>(), engine.models.value.tests)
        assertNull(engine.models.value.error)
    }

    @Test
    fun afterAFailedTestTheVoiceNoteDoesNotStartWithThatRecognitionOnItsOwn() {
        removeModel()
        storedJob(JobStatus.READY)
        await("setup") { state == TldhUiState.NeedsModel }
        selfTestOutput(QUICK_WORDS, QUICK_DONE)
        loadQuick()
        awaitState<TldhUiState.Interrupted>()
        await("question stored") { onDisk().modelId == TinyAsrGerman.id }
        killProcess()
        val question = awaitState<TldhUiState.Interrupted>()
        assertEquals("Test nicht bestanden", question.problem.headline)
        assertEquals(TinyAsrGerman, question.triedWith)
        settle()
        assertEquals("the test only", 1, runs().size)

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
        assertEquals("Test nicht bestanden", awaitState<TldhUiState.Interrupted>().problem.headline)
        settle()
        assertEquals("Nothing runs on its own", 1, runs().size)
        engine.retryInterrupted()
        assertEquals("TinyASR", awaitState<TldhUiState.Result>().transcription.engine)
        assertEquals("the broken test and the voice note", 2, runs().size)
        assertEquals("It has worked now, but was not measured", TestResult(TestOutcome.PASSED), engine.models.value.tests[TinyAsrGerman])
    }

    /** The recognition that took the app down must not be the one it starts with next. */
    @Test
    fun anAppThatDiesDuringTheTestKeepsTheEarlierRecognition() {
        assertEquals(WhisperModelCatalog.base, engine.models.value.active)
        whisper("hold")
        loadQuick()
        await("test") { runs().size == 1 }
        assertEquals(WhisperModelCatalog.base, engine.models.value.active)
        killProcess()
        whisper("ok")
        assertEquals(WhisperModelCatalog.base, engine.models.value.active)
        assertTrue(TinyAsrGerman in engine.models.value.installed)
        share(voiceNote())
        assertEquals("whisper.cpp", awaitState<TldhUiState.Result>().transcription.engine)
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
        engine.measureSpeed(engine.models.value.active!!)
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
        engine.measureSpeed(engine.models.value.active!!)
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
