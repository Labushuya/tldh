package dev.bitsbots.tldh.engine

import android.app.Notification
import android.app.NotificationManager
import android.os.Looper
import android.os.PowerManager.THERMAL_STATUS_SEVERE
import dev.bitsbots.tldh.job.CheckRecord
import dev.bitsbots.tldh.job.CheckStatus
import dev.bitsbots.tldh.job.CheckStop
import dev.bitsbots.tldh.job.JobStatus
import dev.bitsbots.tldh.job.JobStore
import dev.bitsbots.tldh.transcription.CohereNano
import dev.bitsbots.tldh.transcription.RecognitionModel
import dev.bitsbots.tldh.transcription.TestOutcome
import dev.bitsbots.tldh.transcription.TestResult
import dev.bitsbots.tldh.transcription.TestResults
import dev.bitsbots.tldh.transcription.TinyAsrGerman
import dev.bitsbots.tldh.transcription.WhisperModelCatalog
import dev.bitsbots.tldh.ui.SecondPass
import dev.bitsbots.tldh.ui.TldhUiState
import dev.bitsbots.tldh.ui.UiText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.TimeUnit

/** First "Schnell", then "Genau" over the same voice note, in the real engine. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SecondPassTest : EngineTestBase() {
    private val settings get() = app.getSharedPreferences("tldh_settings", 0)
    private val secondPass get() = engine.secondPass.value
    private val result get() = state as TldhUiState.Result

    /** "Schnell" hears 5, "Genau" hears 15. */
    @Before
    fun bothAreThere() {
        removeModel()
        installModel(TinyAsrGerman)
        installModel(CohereNano)
        settings.edit().putString("whisper_model_id", TinyAsrGerman.id).commit()
        quickOutput(words("Ich", "komme", "um", "5", "Uhr."), QUICK_DONE)
        accurateOutput(words("Ich", "komme", "um", "15", "Uhr."), QUICK_DONE)
        killProcess()
    }

    private fun words(vararg words: String) = """{"type":"words","position":2.0,"words":[""" +
        words.mapIndexed { i, word -> """{"text":"$word","start":${i * 0.3},"end":${i * 0.3 + 0.2},"p":0.95}""" }.joinToString(",") + "]}"

    private fun awaitQuick() = await("quick text") { (state as? TldhUiState.Result)?.transcription?.engine == "TinyASR" }

    private fun awaitChecked() = await("checked") { secondPass is SecondPass.Done }

    private fun awaitStopped(reason: CheckStop?) = await("stopped: $reason") { secondPass == SecondPass.Stopped(reason) }

    private fun awaitAccurateRunning(run: Int = 1) = await("accurate running") { runs().count { it.startsWith("cohere") } == run }

    private fun notifications(): List<String> = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications
        .map { it.extras.getCharSequence(Notification.EXTRA_TITLE).toString() }

    // --- The normal way ---

    @Test
    fun whoeverIsReadingIsOfferedTheAccurateTextInsteadOfGettingIt() {
        accurate("hold")
        engine.onVisible()
        share(voiceNote())
        awaitQuick()
        assertEquals(SecondPass.Running(0), secondPass)
        assertNull(result.checked)
        val quick = result
        awaitAccurateRunning()
        await("progress") { secondPass == SecondPass.Running(100) }
        val work = engine.currentWork()!!
        assertEquals("Wird genauer geprüft · 100 %", work.title)
        assertFalse("${work.title} ${work.text}", "fertig" in work.title + work.text)
        releaseWhisper()
        awaitChecked()
        assertEquals(SecondPass.Done(differences = 1, critical = 1), secondPass)
        assertTrue("The text on the screen did not change", quick === state)
        assertNull(engine.currentWork())
        assertEquals("Nobody needs to be called who is there", emptyList<String>(), notifications())

        engine.showVersion(accurate = true)
        assertEquals("Ich komme um 15 Uhr.", result.transcription.transcript)
        assertEquals("transcribe.cpp", result.transcription.engine)
        assertEquals("All of it is about this text", listOf("um 15 Uhr"), result.summary.datesAndNumbers)
        assertEquals("The time is unsure, because the other one heard another", setOf("um 15 Uhr"), result.summary.unsurePhrases.keys)
        assertEquals("Ich komme um 15 Uhr.", result.summary.tldr)
        assertEquals("15 Uhr.", result.checked!!.critical.single().difference.accurate.of(result.transcription.words).joinToString(" ") { it.text })
        // How long it took depends on the computer the test runs on.
        assertEquals("WhatsApp · ${UiText.checkedIn(onDisk().check!!.result!!.elapsedMs)}", result.subtitle)
        assertTrue(result.summary.technicalDetails.toString(), "Vergleich mit „Schnell“: 1 Unterschied, davon 1 bei Zahlen, Zeiten oder Verneinungen" in result.summary.technicalDetails)
        engine.showVersion(accurate = false)
        assertEquals("Ich komme um 5 Uhr.", result.summary.tldr)
        assertTrue(quick.transcription == result.transcription)
    }

    @Test
    fun inTheBackgroundTheAccurateTextIsThereAtOnceAndOnlyThenTheUserIsCalled() {
        accurate("hold")
        share(voiceNote())
        awaitQuick()
        awaitAccurateRunning()
        settle()
        assertEquals("Not over yet", emptyList<String>(), notifications())
        releaseWhisper()
        awaitChecked()
        assertEquals("Ich komme um 15 Uhr.", result.transcription.transcript)
        assertNotNull(result.checked)
        assertEquals(listOf("Genau geprüft und fertig"), notifications())
        await("stored") { onDisk().check?.status == CheckStatus.DONE }
        assertEquals("About to be shown", 1, onDisk().resultOpens)
        engine.onVisible()
        engine.onResultShown()
        await("shown") { onDisk().resultOpens == 0 }
    }

    /** They come back in the middle: what they see does not change, also if they leave again. */
    @Test
    fun whatCountsIsTheMomentInWhichTheCheckEnds() {
        accurate("hold")
        share(voiceNote())
        awaitAccurateRunning()
        engine.onVisible()
        releaseWhisper()
        awaitChecked()
        assertNull(result.checked)
        engine.onHidden()
        engine.onVisible()
        assertNull("The offer stays", result.checked)
    }

    @Test
    fun bothRunOnTheSameCopyOneAfterTheOther() {
        share(voiceNote())
        awaitChecked()
        val (first, second) = runs()
        assertTrue(first, first.startsWith("tinyasr ") && first.endsWith(JobStore.PCM_NAME))
        assertEquals(first.substringAfter(' '), second.substringAfter(' '))
        assertTrue(second, second.startsWith("cohere "))
        assertEquals("Nothing else is left", setOf(JobStore.STATE_NAME, JobStore.PCM_NAME), jobs.listFiles()!!.single().list()!!.toSet())
    }

    /** The animation before belongs to the first text; the second pass never brings it back. */
    @Test
    fun theProcessingScreenShowsOnlyOnce() {
        val seen = mutableListOf<String>()
        accurate("hold")
        share(voiceNote())
        await("check running") {
            val now = state::class.java.simpleName
            if (seen.lastOrNull() != now) seen += now
            (state as? TldhUiState.Processing)?.info?.let { assertTrue("Says that more follows", it.levels.isEmpty() || it.checkFollows) }
            runs().size == 2
        }
        releaseWhisper()
        await("done") {
            if (seen.last() != state::class.java.simpleName) seen += state::class.java.simpleName
            secondPass is SecondPass.Done
        }
        assertEquals(listOf("Processing", "Result"), seen.filter { it != "Idle" })
    }

    // --- The phone cannot do it right now ---

    @Test
    fun whatTheSecondPassNeedsIsLookedAtAgainAndTheQuickTextStays() {
        listOf(
            CheckStop.MEMORY to { phone(freeMb = 1_500) },
            CheckStop.POWER_SAVE to { phone(powerSave = true) },
            CheckStop.HEAT to { phone(heat = THERMAL_STATUS_SEVERE) }
        ).forEach { (reason, change) ->
            phone()
            whisper("hold")
            share(voiceNote())
            await("quick running") { (state as? TldhUiState.Processing)?.info?.liveText?.isNotEmpty() == true }
            change()
            releaseWhisper()
            awaitStopped(reason)
            assertEquals("Ich komme um 5 Uhr.", result.transcription.transcript)
            assertNull(engine.currentWork())
            assertEquals("It is over, so now the user is called", "Zusammenfassung fertig", notifications().last())
            await("stored") { onDisk().check == CheckRecord(CheckStatus.STOPPED, 0, reason) }
            assertEquals("Only the quick one", 0, runs().count { it.startsWith("cohere") })
            engine.endSession(null)
            awaitNoJobFiles()
        }
    }

    @Test
    fun inPowerSavingModeAndOnAHotPhoneTheButtonStartsItAllTheSame() {
        phone(powerSave = true, heat = 0)
        share(voiceNote())
        awaitStopped(CheckStop.POWER_SAVE)
        phone(powerSave = true, heat = THERMAL_STATUS_SEVERE)
        engine.checkNow()
        awaitStopped(CheckStop.HEAT)
        engine.checkNow()
        awaitChecked()
        assertTrue(result.summary.technicalDetails.single { it.startsWith("Transkription:") }, result.summary.technicalDetails.any { "weniger, weil das Handy warm war" in it })
    }

    @Test
    fun withTooLittleMemoryTheButtonOnlyLooksAgain() {
        phone(freeMb = 1_500)
        share(voiceNote())
        awaitStopped(CheckStop.MEMORY)
        engine.checkNow()
        assertEquals(SecondPass.Running(0), secondPass)
        awaitStopped(CheckStop.MEMORY)
        assertEquals(1, runs().size)
        phone()
        engine.checkNow()
        awaitChecked()
    }

    // --- Cancelling, closing, a new voice note ---

    @Test
    fun cancellingTheCheckKeepsTheQuickText() {
        accurate("hold")
        engine.onVisible()
        share(voiceNote())
        awaitAccurateRunning()
        engine.cancelCheck()
        assertEquals(SecondPass.Stopped(CheckStop.CANCELLED), secondPass)
        assertEquals("Ich komme um 5 Uhr.", result.transcription.transcript)
        await("stored") { onDisk().check?.stop == CheckStop.CANCELLED }
        releaseWhisper()
        settle(1_000)
        assertFalse("cohere-cli was not stopped", accurateEnded())
        assertEquals(SecondPass.Stopped(CheckStop.CANCELLED), secondPass)

        killProcess()
        awaitStopped(CheckStop.CANCELLED)
        settle()
        assertEquals("It does not start again by itself", 2, runs().size)
        engine.checkNow()
        accurate("ok")
        awaitChecked()
    }

    @Test
    fun cancelInTheNotificationDoesTheSame() {
        accurate("hold")
        share(voiceNote())
        awaitAccurateRunning()
        runOnMain { engine.cancelWork(voiceNote = true) }
        awaitStopped(CheckStop.CANCELLED)
        assertEquals("Ich komme um 5 Uhr.", result.transcription.transcript)
        assertNull(engine.toast.value)

        // The notification can be older than this process.
        engine.checkNow()
        awaitAccurateRunning(run = 2)
        await("counted") { onDisk().check?.attempts == 1 }
        killProcess()
        runOnMain { engine.cancelWork(voiceNote = true) }
        awaitStopped(CheckStop.CANCELLED)
        assertEquals("Ich komme um 5 Uhr.", result.transcription.transcript)
        assertEquals(2, runs().count { it.startsWith("cohere") })
    }

    private fun runOnMain(block: suspend () -> Unit) {
        CoroutineScope(Dispatchers.Main).launch { block() }
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun closingTheResultEndsTheCheckAndLeavesNothing() {
        accurate("hold")
        share(voiceNote())
        awaitAccurateRunning()
        engine.endSession(TldhEngine.TOAST_SESSION_DELETED)
        assertNull(secondPass)
        awaitNoJobFiles()
        releaseWhisper()
        settle(1_000)
        assertFalse(accurateEnded())
        assertEquals(TldhUiState.Idle to null, state to secondPass)
        assertEquals(emptyList<String>(), files())
    }

    @Test
    fun aNewVoiceNoteEndsTheCheckAndIsNeverRecognizedNextToIt() {
        accurate("hold")
        share(voiceNote())
        awaitAccurateRunning()
        val old = jobs.list()!!.single()
        share(voiceNote("PTT-20270102-WA0002.opus"))
        await("new one") { runs().size == 3 }
        assertFalse("The check has ended first", accurateEnded())
        assertNull(secondPass)
        awaitQuick()
        awaitAccurateRunning(run = 2)
        assertFalse(old in jobs.list()!!)
        releaseWhisper()
        awaitChecked()
        await("one job") { jobs.list()!!.size == 1 }
    }

    @Test
    fun after24HoursACheckedResultIsGoneToo() {
        share(voiceNote())
        awaitChecked()
        await("stored") { onDisk().check?.status == CheckStatus.DONE }
        val record = onDisk()
        killProcess()
        JobStore(jobs).write(record.copy(createdAtMs = System.currentTimeMillis() - DAY_MS))
        engine.onVisible()
        awaitNoJobFiles()
        assertEquals(TldhEngine.TOAST_EXPIRED, engine.toast.value)
        assertNull(secondPass)
    }

    // --- The app ends in every phase ---

    @Test
    fun afterACrashTheQuickTextIsBackAtOnceAndTheCheckGoesOn() {
        accurate("hold")
        share(voiceNote())
        awaitAccurateRunning()
        await("counted") { onDisk().check == CheckRecord(CheckStatus.OPEN, attempts = 1) }
        killProcess()
        awaitQuick()
        assertTrue(secondPass is SecondPass.Running)
        awaitAccurateRunning(run = 2)
        assertEquals("The first pass is not repeated", 1, runs().count { it.startsWith("tinyasr") })
        await("counted again") { onDisk().check?.attempts == 2 }
        killProcess()
        awaitStopped(CheckStop.INTERRUPTED)
        assertEquals("Ich komme um 5 Uhr.", result.transcription.transcript)
        settle()
        assertEquals("After two crashes it does not start by itself", 2, runs().count { it.startsWith("cohere") })

        accurate("ok")
        engine.checkNow()
        awaitChecked()
    }

    @Test
    fun aCrashWhileReadingIsNotTakenForOneByShowingTheText() {
        accurate("hold")
        repeat(2) { round ->
            engine.onVisible()
            if (round == 0) share(voiceNote())
            awaitQuick()
            engine.onResultShown()
            awaitAccurateRunning(run = round + 1)
            await("counted") { onDisk().let { it.check?.attempts == round + 1 && it.resultOpens == 0 } }
            killProcess()
        }
        awaitStopped(CheckStop.INTERRUPTED)
        assertTrue(state is TldhUiState.Result)
    }

    @Test
    fun aCrashBetweenBothRunsGoesOnWithTheSecondOne() {
        val job = storedJob(JobStatus.DONE, modelId = TinyAsrGerman.id)
        JobStore(jobs).write(job.copy(check = CheckRecord(CheckStatus.OPEN)))
        awaitChecked()
        assertEquals(1, runs().size)
        assertTrue(runs().single().startsWith("cohere "))
        assertEquals("Ich komme um 15 Uhr.", result.transcription.transcript)
    }

    @Test
    fun aCrashInTheFirstRunRepeatsItAndThenChecks() {
        storedJob(JobStatus.TRANSCRIBING, attempts = 1, modelId = TinyAsrGerman.id)
        awaitChecked()
        assertEquals(listOf("tinyasr", "cohere"), runs().map { it.substringBefore(' ') })
    }

    @Test
    fun aCheckedResultComesBackWithBothTexts() {
        share(voiceNote())
        awaitChecked()
        val before = result
        await("stored") { onDisk().check?.status == CheckStatus.DONE }
        killProcess()
        awaitChecked()
        assertEquals(before.summary, result.summary)
        assertEquals(before.transcription, result.transcription)
        assertEquals(before.checked!!.comparison.differences, result.checked!!.comparison.differences)
        engine.showVersion(accurate = false)
        assertEquals("Ich komme um 5 Uhr.", result.transcription.transcript)
        assertEquals("Nothing runs again", 2, runs().size)
    }

    @Test
    fun withoutTheAudioCopyOrWithoutAccurateTheTextIsJustShown() {
        val job = storedJob(JobStatus.DONE, modelId = TinyAsrGerman.id)
        JobStore(jobs).write(job.copy(check = CheckRecord(CheckStatus.OPEN)))
        JobStore(jobs).pcmFileOf(job.id).writeBytes(ByteArray(10))
        awaitQuick()
        assertNull("Nothing to check it with", secondPass)
        engine.checkNow()
        killProcess()
        JobStore(jobs).pcmFileOf(job.id).writeBytes(ByteArray(PCM_BYTES))
        removeModel(CohereNano)
        awaitQuick()
        settle()
        assertNull(secondPass)
        assertEquals(emptyList<String>(), runs())
    }

    // --- "Genau" fails ---

    @Test
    fun whateverGoesWrongInTheCheckTheQuickTextStays() {
        listOf("killed" to CheckStop.MEMORY, "crashed" to CheckStop.FAILED).forEach { (mode, reason) ->
            accurate(mode)
            share(voiceNote())
            awaitStopped(reason)
            assertEquals("Ich komme um 5 Uhr.", result.transcription.transcript)
        }
        accurate("ok")
        accurateOutput(words("Ich"))
        share(voiceNote())
        awaitStopped(CheckStop.FAILED)
        // No text at all is no better version of one.
        accurateOutput(QUICK_DONE)
        share(voiceNote())
        awaitStopped(CheckStop.FAILED)
        assertEquals("Ich komme um 5 Uhr.", result.transcription.transcript)
        killProcess()
        awaitStopped(CheckStop.FAILED)
    }

    @Test
    fun damagedFilesAreNamedAndCannotBeUsedAgain() {
        damageModel(CohereNano)
        accurate("crashed")
        share(voiceNote())
        awaitStopped(CheckStop.DAMAGED)
        assertFalse(engine.models.value.canCheck)
        engine.checkNow()
        settle()
        assertEquals(SecondPass.Stopped(CheckStop.DAMAGED), secondPass)
        assertEquals(2, runs().size)
    }

    /** "Schnell" understood nothing: then the check is worth even more. */
    @Test
    fun anEmptyQuickTextIsCheckedToo() {
        quickOutput(QUICK_DONE)
        share(voiceNote())
        awaitChecked()
        assertEquals("Ich komme um 15 Uhr.", result.transcription.transcript)
    }

    // --- The switch ---

    @Test
    fun withoutTheSwitchOnlyQuickRunsAndTheButtonStaysThere() {
        engine.setAutoCheck(false)
        share(voiceNote())
        awaitStopped(null)
        settle()
        assertEquals(1, runs().size)
        assertEquals(listOf("Zusammenfassung fertig"), notifications())
        assertNull(onDisk().check)
        engine.checkNow()
        awaitChecked()
        assertEquals("Asked for this one only", false, engine.models.value.autoCheck)
    }

    @Test
    fun theSwitchNeedsBothAndIsRememberedWithoutThem() {
        assertTrue("On unless somebody turned it off", engine.models.value.let { it.canCheck && it.checksAfterwards })
        assertEquals(listOf(TinyAsrGerman, CohereNano), engine.models.value.inUse)
        assertEquals("Neither is unused", emptyList<RecognitionModel>(), engine.models.value.unused)

        engine.setAutoCheck(false)
        killProcess()
        assertFalse(engine.models.value.checksAfterwards)
        assertEquals(listOf<RecognitionModel>(CohereNano), engine.models.value.unused)
        engine.deleteModels(listOf(CohereNano))
        await("deleted") { CohereNano !in engine.models.value.installed }
        assertFalse(engine.models.value.canCheck)
        installModel(CohereNano)
        killProcess()
        assertTrue(engine.models.value.canCheck)
        assertFalse("Still off", engine.models.value.checksAfterwards)
        engine.setAutoCheck(true)
        killProcess()
        assertTrue(engine.models.value.checksAfterwards)
    }

    @Test
    fun aRecognitionThatFailedItsTestDoesNotCheck() {
        TestResults(settings).put(CohereNano, TestResult(TestOutcome.WRONG))
        killProcess()
        assertFalse(engine.models.value.canCheck)
        share(voiceNote())
        awaitQuick()
        settle()
        assertNull(secondPass)
        assertEquals(1, runs().size)
    }

    /** Loaded last, "Genau" is the one in use; still the quick text comes first. */
    @Test
    fun itDoesNotMatterWhichOneWasLoadedLast() {
        settings.edit().putString("whisper_model_id", CohereNano.id).commit()
        killProcess()
        assertEquals(TinyAsrGerman, engine.models.value.first)
        share(voiceNote())
        awaitChecked()
        assertEquals(listOf("tinyasr", "cohere"), runs().map { it.substringBefore(' ') })
        engine.setAutoCheck(false)
        assertEquals("Off means the quick text only", TinyAsrGerman, engine.models.value.first)
    }

    @Test
    fun whoeverPicksAccurateReadsOnlyThat() {
        engine.activateModel(CohereNano)
        assertFalse(engine.models.value.checksAfterwards)
        share(voiceNote())
        assertEquals("transcribe.cpp", awaitState<TldhUiState.Result>().transcription.engine)
        settle()
        assertNull(secondPass)
        assertNull(result.checked)
        assertEquals(1, runs().size)
        engine.activateModel(TinyAsrGerman)
        assertFalse("Off stays off", engine.models.value.checksAfterwards)
    }

    @Test
    fun whisperUsersKeepWhisperAlone() {
        installModel(WhisperModelCatalog.base)
        killProcess()
        engine.activateModel(WhisperModelCatalog.base)
        assertTrue(engine.models.value.canCheck)
        assertFalse(engine.models.value.checksAfterwards)
        share(voiceNote())
        assertEquals("whisper.cpp", awaitState<TldhUiState.Result>().transcription.engine)
        settle()
        assertNull(secondPass)
        assertEquals(1, runs().size)
        engine.setAutoCheck(true)
        assertEquals(TinyAsrGerman, engine.models.value.active)
        assertTrue(engine.models.value.checksAfterwards)
    }

    /** "Schnell" did not get through this one; "Genau" was picked for it and must not wait for "Schnell" again. */
    @Test
    fun accuratePickedForAStuckVoiceNoteRunsAlone() {
        whisper("crashed")
        accurate("ok")
        share(voiceNote())
        awaitState<TldhUiState.Interrupted>()
        engine.chooseOtherRecognition()
        engine.useInstalledModel(CohereNano)
        assertEquals("transcribe.cpp", awaitState<TldhUiState.Result>().transcription.engine)
        assertEquals(listOf("tinyasr", "cohere"), runs().map { it.substringBefore(' ') })
        assertNull(secondPass)
    }

    @Test
    fun afterLoadingAccurateBothAreUsedAndNothingWasLoadedUnasked() {
        removeModel(CohereNano)
        killProcess()
        assertTrue(engine.models.value.suggestsAccurate)
        share(voiceNote())
        awaitQuick()
        settle()
        assertNull("No button for what is not there", secondPass)
        assertNull(engine.models.value.download)
        assertFalse(modelFile(CohereNano, CohereNano.files.single()).exists())
        engine.endSession(null)
        network(wifi = true)
        // The files are there already where something has to be loaded, so nothing goes over the network.
        installModel(CohereNano)
        engine.downloadModel(CohereNano)
        await("tested") { !engine.models.value.busy }
        assertEquals(listOf(TinyAsrGerman, CohereNano), engine.models.value.inUse)
        assertFalse(engine.models.value.suggestsAccurate)
    }

    // --- Long recordings ---

    /** Fifteen minutes with about 2,000 words: the main thread is free all the time. */
    @Test
    fun longTextsAreComparedOffTheMainThread() {
        fun long(other: (Int) -> String) = (0 until 2_100).chunked(70).map { chunk ->
            """{"type":"words","position":${chunk.last() * 0.42},"words":[""" +
                chunk.joinToString(",") { i -> """{"text":"${other(i)}","start":${i * 0.42},"end":${i * 0.42 + 0.3},"p":0.95}""" } + "]}"
        }.toTypedArray()
        quickOutput(*long { if (it % 15 == 0) "anders$it" else "wort${it % 300}" }, QUICK_DONE)
        accurateOutput(*long { "wort${it % 300}" }, QUICK_DONE)
        storedJob(JobStatus.READY, pcm = ByteArray(32_000 * 60))
        var longest = 0L
        await("checked") {
            val started = System.nanoTime()
            shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
            longest = maxOf(longest, (System.nanoTime() - started) / 1_000_000)
            secondPass is SecondPass.Done
        }
        assertEquals(SecondPass.Done(140, critical = 140), secondPass)
        assertTrue("main thread was busy for $longest ms", longest < 300)
        assertEquals(2_100, onDisk().words.size)
        await("stored") { onDisk().check?.result?.words?.size == 2_100 }
        assertTrue("state.json has ${File(jobs.listFiles()!!.single(), JobStore.STATE_NAME).length()} bytes", File(jobs.listFiles()!!.single(), JobStore.STATE_NAME).length() < 1_000_000)
    }
}
