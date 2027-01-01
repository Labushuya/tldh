package dev.bitsbots.tldh.engine

import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import dev.bitsbots.tldh.audio.AudioMetadata
import dev.bitsbots.tldh.job.JobRecord
import dev.bitsbots.tldh.job.JobStatus
import dev.bitsbots.tldh.job.JobStore
import dev.bitsbots.tldh.job.Recovery
import dev.bitsbots.tldh.share.SharedAudio
import dev.bitsbots.tldh.summarization.AudioSummary
import dev.bitsbots.tldh.summarization.RuleBasedSummaryEngine
import dev.bitsbots.tldh.transcription.TranscriptionOutcome
import dev.bitsbots.tldh.transcription.WhisperModelCatalog
import dev.bitsbots.tldh.ui.AudioOrigin
import dev.bitsbots.tldh.ui.PendingAudio
import dev.bitsbots.tldh.ui.TldhUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TldhEngineTest : EngineTestBase() {

    // --- Errors do not end a job ---

    @Test
    fun whisperFailureKeepsTheJobAndARetrySucceeds() {
        whisper("killed")
        share(voiceNote())
        val failed = awaitState<TldhUiState.Interrupted>()
        assertEquals("Erkennung abgebrochen", failed.problem.headline)
        assertEquals(JobStatus.TRANSCRIBING, onDisk().status)
        assertEquals(1, onDisk().attempts)

        whisper("ok")
        engine.retryInterrupted()
        assertEquals("Hallo Welt", awaitState<TldhUiState.Result>().transcription.transcript)
        assertEquals(2, runs().size)
    }

    @Test
    fun failedJobIsStillThereAfterProcessDeath() {
        storedJob(JobStatus.READY)
        whisper("killed")
        awaitState<TldhUiState.Interrupted>()
        killProcess()
        whisper("ok")
        assertEquals("Hallo Welt", awaitState<TldhUiState.Result>().transcription.transcript)
    }

    @Test
    fun missingWhisperOutputIsAFailureAndNotAnEmptyResult() {
        storedJob(JobStatus.READY)
        whisper("no-output")
        assertEquals("Speichern nicht möglich", awaitState<TldhUiState.Interrupted>().problem.headline)
        assertEquals(JobStatus.TRANSCRIBING, onDisk().status)
    }

    @Test
    fun resultIsShownAlthoughStoringItFails() {
        storedJob(JobStatus.READY)
        whisper("block-state")
        assertEquals("Hallo Welt", awaitState<TldhUiState.Result>().transcription.transcript)
        // Not stored as done, so after a process death the transcription simply runs again.
        assertEquals(JobStatus.TRANSCRIBING, onDisk().status)
    }

    @Test
    fun storageFailureBeforeTheCopyExistsOffersARetry() {
        awaitRestored()
        jobs.deleteRecursively()
        jobs.writeText("a file where the folder should be")
        share(voiceNote())
        assertEquals("Speichern nicht möglich", awaitState<TldhUiState.Interrupted>().problem.headline)

        assertTrue(jobs.delete())
        engine.retryInterrupted()
        awaitState<TldhUiState.Result>()
    }

    @Test
    fun attemptThatCannotBeCountedDoesNotStart() {
        val job = storedJob(JobStatus.READY)
        File(jobs, "${job.id}/state.json.tmp").mkdirs()
        awaitState<TldhUiState.Interrupted>()
        settle()
        assertEquals(emptyList<String>(), runs())
    }

    @Test
    fun rejectedAndUndecodableFilesEndTheJob() {
        val text = File(app.cacheDir, "messenger/notes.bin").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(500) { 7 }) }
        shadowOf(app.contentResolver).registerInputStreamSupplier(Uri.fromFile(text)) { text.inputStream() }
        engine.process(PendingAudio(SharedAudio(Uri.fromFile(text), "application/octet-stream"), AudioOrigin.SHARE))
        awaitState<TldhUiState.Error>()
        awaitNoJobFiles()

        // Looks like a voice note but has no audio track.
        val broken = File(app.cacheDir, "messenger/broken.opus").apply { writeBytes("OggS".toByteArray() + ByteArray(24) + "OpusHead".toByteArray()) }
        shadowOf(app.contentResolver).registerInputStreamSupplier(Uri.fromFile(broken)) { broken.inputStream() }
        engine.process(PendingAudio(SharedAudio(Uri.fromFile(broken), "audio/ogg"), AudioOrigin.SHARE))
        await("error for the second file") { (state as? TldhUiState.Error)?.message?.contains("nicht lesen") == true }
        awaitNoJobFiles()
        assertTrue(broken.isFile)
    }

    // --- Restart in every state ---

    @Test
    fun incompleteCopyIsRemovedAndTheUserIsAskedToShareAgain() {
        storedJob(JobStatus.PREPARING)
        await("toast") { engine.toast.value == TldhEngine.TOAST_INCOMPLETE }
        assertEquals(TldhUiState.Idle, state)
        awaitNoJobFiles()
    }

    @Test
    fun readyAndOnceInterruptedJobsRunAgain() {
        listOf(JobStatus.READY to 0, JobStatus.TRANSCRIBING to 1).forEachIndexed { index, (status, attempts) ->
            storedJob(status, attempts)
            assertEquals("Hallo Welt", awaitState<TldhUiState.Result>().transcription.transcript)
            assertEquals(index + 1, runs().size)
            engine.endSession(null)
            awaitNoJobFiles()
            killProcess()
        }
    }

    @Test
    fun finishedResultComesBackWithoutTranscribingAgain() {
        val createdAt = System.currentTimeMillis() - 3 * 60 * 60 * 1000L
        storedJob(JobStatus.DONE, attempts = 1, createdAtMs = createdAt)
        val result = awaitState<TldhUiState.Result>()
        assertEquals("Ich komme nicht um 17 Uhr.", result.transcription.transcript)
        assertTrue(result.transcription.pcmFile!!.isFile)
        assertEquals(emptyList<String>(), runs())
        // The note carries the time of the voice note, not of the restart.
        val received = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.GERMANY).format(Date(createdAt))
        assertTrue(result.summary.note, result.summary.note!!.contains(received))
    }

    @Test
    fun finishedResultIsShownWithoutPlaybackWhenTheAudioCopyIsGone() {
        storedJob(JobStatus.DONE, attempts = 1, withAudio = false)
        val result = awaitState<TldhUiState.Result>()
        assertEquals("Ich komme nicht um 17 Uhr.", result.transcription.transcript)
        assertNull(result.transcription.pcmFile)
    }

    @Test
    fun finishedResultIsShownWithoutPlaybackWhenTheAudioCopyIsDamaged() {
        val job = storedJob(JobStatus.DONE, attempts = 1)
        JobStore(jobs).pcmFileOf(job.id).writeBytes(ByteArray(10))
        assertNull(awaitState<TldhUiState.Result>().transcription.pcmFile)
    }

    // --- No crash loop on start ---

    @Test
    fun attemptIsStoredBeforeScreenAndServiceStart() {
        val job = storedJob(JobStatus.READY)
        whisper("hold")
        var attemptsWhenShown: Int? = null
        val observer = CoroutineScope(Dispatchers.Unconfined)
        observer.launch {
            engine.flow.first { it is TldhUiState.Processing }
            attemptsWhenShown = JobStore(jobs).read(job.id)?.attempts
        }
        awaitState<TldhUiState.Processing>()
        observer.cancel()
        assertEquals(1, attemptsWhenShown)
    }

    @Test
    fun transcriptionThatDiesTwiceIsNotStartedAThirdTime() {
        storedJob(JobStatus.READY)
        whisper("hold")
        repeat(2) { run ->
            await("run ${run + 1}") { engine.flow.value is TldhUiState.Processing && runs().size == run + 1 }
            killProcess()
        }
        assertEquals(RunFailures.INTERRUPTED, awaitState<TldhUiState.Interrupted>().problem)
        settle()
        assertEquals(2, runs().size)

        whisper("ok")
        engine.retryInterrupted()
        awaitState<TldhUiState.Result>()
    }

    @Test
    fun resultThatFailsToShowTwiceIsNotOpenedAThirdTime() {
        storedJob(JobStatus.DONE, attempts = 1)
        repeat(2) { start ->
            awaitState<TldhUiState.Result>()
            assertEquals(start + 1, onDisk().resultOpens)
            killProcess()
        }
        assertEquals(RunFailures.RESULT_NOT_SHOWN, awaitState<TldhUiState.Interrupted>().problem)

        engine.retryInterrupted()
        awaitState<TldhUiState.Result>()
        assertEquals(emptyList<String>(), runs())
    }

    @Implements(RuleBasedSummaryEngine::class)
    class BrokenSummaryEngine {
        @Suppress("unused", "UNUSED_PARAMETER")
        @Implementation
        fun summarize(metadata: AudioMetadata, transcription: TranscriptionOutcome, receivedAtMs: Long, source: String): AudioSummary =
            throw IllegalStateException("broken on purpose")
    }

    @Test
    @Config(shadows = [BrokenSummaryEngine::class], instrumentedPackages = ["dev.bitsbots.tldh.summarization"])
    fun resultThatCannotBeBuiltAsksInsteadOfCrashing() {
        storedJob(JobStatus.DONE, attempts = 1)
        assertEquals(RunFailures.RESULT_NOT_SHOWN, awaitState<TldhUiState.Interrupted>().problem)
        assertEquals(JobStatus.DONE, onDisk().status)
    }

    @Test
    fun resultThatWasShownOpensAgainAsOftenAsNeeded() {
        storedJob(JobStatus.DONE, attempts = 1)
        repeat(4) {
            awaitState<TldhUiState.Result>()
            engine.onResultShown()
            await("open counter reset") { onDisk().resultOpens == 0 }
            killProcess()
        }
    }

    @Test
    fun freshResultCountsAsOpenedUntilItWasShown() {
        share(voiceNote())
        awaitState<TldhUiState.Result>()
        assertEquals(1, onDisk().resultOpens)
        engine.onResultShown()
        await("open counter reset") { onDisk().resultOpens == 0 }
    }

    // --- 24 hours ---

    /** Turns 24 hours old a few seconds from now: Robolectric cannot move the wall clock. */
    private fun almostExpiredJob(status: JobStatus) = storedJob(status, createdAtMs = System.currentTimeMillis() - DAY_MS + 4_000)

    private fun awaitExpiry(job: JobRecord) = await("24 hours") { System.currentTimeMillis() - job.createdAtMs >= DAY_MS }

    @Test
    fun openResultOlderThan24HoursIsDeletedOnReturnToTheApp() {
        val job = almostExpiredJob(JobStatus.DONE)
        awaitState<TldhUiState.Result>()
        engine.onHidden()
        engine.onVisible()
        assertTrue(state is TldhUiState.Result)

        awaitExpiry(job)
        assertTrue("Only coming back to the app checks the age", state is TldhUiState.Result)
        engine.onVisible()
        assertEquals(TldhUiState.Idle, state)
        assertEquals(TldhEngine.TOAST_EXPIRED, engine.toast.value)
        awaitNoJobFiles()
    }

    @Test
    fun runningTranscriptionIsNotDeletedAfter24Hours() {
        val job = almostExpiredJob(JobStatus.READY)
        whisper("hold")
        await("whisper running") { engine.flow.value is TldhUiState.Processing && runs().size == 1 }
        awaitExpiry(job)
        engine.onVisible()
        assertTrue(state is TldhUiState.Processing)
        releaseWhisper()
        awaitState<TldhUiState.Result>()

        engine.onVisible()
        assertEquals(TldhUiState.Idle, state)
        awaitNoJobFiles()
    }

    @Test
    fun expiredJobIsDeletedOnStartWithANotice() {
        storedJob(JobStatus.DONE, createdAtMs = System.currentTimeMillis() - DAY_MS)
        await("toast") { engine.toast.value == TldhEngine.TOAST_EXPIRED }
        assertEquals(TldhUiState.Idle, state)
        awaitNoJobFiles()
    }

    // --- "Abbrechen" in a notification of an earlier process ---

    private fun tapCancel(voiceNote: Boolean) = Robolectric.buildService(
        TldhWorkService::class.java,
        Intent(app, TldhWorkService::class.java).setAction(TldhWorkService.ACTION_CANCEL).putExtra(TldhWorkService.EXTRA_VOICE_NOTE, voiceNote)
    ).create().startCommand(0, 1).get()

    /** Holds back what start-up has read about the stored job, so the order of events is fixed. */
    @Implements(JobStore::class)
    class HeldJobStore {
        @RealObject
        private lateinit var real: JobStore

        @Suppress("unused")
        @Implementation
        fun recover(nowMs: Long): Recovery? {
            readingDone.await()
            return Shadow.directlyOn(real, JobStore::class.java, "recover", ClassParameter.from(Long::class.javaPrimitiveType, nowMs))
        }

        companion object {
            @Volatile
            var readingDone = CountDownLatch(0)
        }
    }

    @Test
    @Config(shadows = [HeldJobStore::class], instrumentedPackages = ["dev.bitsbots.tldh.job"])
    fun cancelFromAnOldNotificationEndsTheJobInsteadOfRunningIt() {
        listOf(0, 1, 2).forEach { attempts ->
            storedJob(JobStatus.TRANSCRIBING, attempts)
            HeldJobStore.readingDone = CountDownLatch(1)
            val service = tapCancel(voiceNote = true)
            settle(50)
            assertFalse("Waits for the stored job", shadowOf(service).isStoppedBySelf)
            HeldJobStore.readingDone.countDown()
            await("service stopped") { shadowOf(service).isStoppedBySelf }
            settle()
            assertEquals(TldhUiState.Idle, state)
            assertEquals(TldhEngine.TOAST_CANCELLED, engine.toast.value)
            assertEquals(emptyList<String>(), runs())
            awaitNoJobFiles()
            killProcess()
        }
    }

    private fun assertCancelEndsTheJob() {
        val service = tapCancel(voiceNote = true)
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertEquals(TldhUiState.Idle, state)
        assertEquals(TldhEngine.TOAST_CANCELLED, engine.toast.value)
        awaitNoJobFiles()
    }

    @Test
    fun cancelEndsTheJobWhenTheAppAlreadyAsksAboutIt() {
        storedJob(JobStatus.TRANSCRIBING, attempts = 2)
        awaitState<TldhUiState.Interrupted>()
        assertCancelEndsTheJob()
        assertEquals(emptyList<String>(), runs())

        // Nothing comes back with the next start.
        killProcess()
        awaitRestored()
        assertEquals(TldhUiState.Idle, state)
    }

    @Test
    fun cancelEndsAVoiceNoteThatFailedOrWaitsForAModel() {
        whisper("killed")
        share(voiceNote())
        awaitState<TldhUiState.Interrupted>()
        assertCancelEndsTheJob()

        // Failed before there was a job folder.
        assertTrue(jobs.deleteRecursively())
        jobs.writeText("a file where the folder should be")
        share(voiceNote())
        awaitState<TldhUiState.Interrupted>()
        assertCancelEndsTheJob()
        assertTrue(jobs.delete())

        removeModel()
        killProcess()
        storedJob(JobStatus.READY)
        await("setup") { state == TldhUiState.NeedsModel }
        assertCancelEndsTheJob()
    }

    @Test
    fun cancelFromAnOldNotificationKeepsAFinishedResult() {
        storedJob(JobStatus.DONE, attempts = 1)
        tapCancel(voiceNote = true)
        awaitState<TldhUiState.Result>()
        tapCancel(voiceNote = true)
        assertTrue(state is TldhUiState.Result)
        assertEquals(JobStatus.DONE, onDisk().status)
    }

    @Test
    fun cancelKeepsAFinishedResultTheAppAsksAbout() {
        storedJob(JobStatus.DONE, attempts = 1, resultOpens = 2)
        assertEquals(RunFailures.RESULT_NOT_SHOWN, awaitState<TldhUiState.Interrupted>().problem)
        tapCancel(voiceNote = true)
        settle()
        assertTrue(state is TldhUiState.Interrupted)
        assertEquals(JobStatus.DONE, onDisk().status)
    }

    @Test
    fun cancelOfADownloadKeepsAVoiceNoteTheAppAsksAbout() {
        storedJob(JobStatus.TRANSCRIBING, attempts = 2)
        awaitState<TldhUiState.Interrupted>()
        tapCancel(voiceNote = false)
        settle()
        assertTrue(state is TldhUiState.Interrupted)
        assertEquals(JobStatus.TRANSCRIBING, onDisk().status)
    }

    @Test
    fun cancelOfAnOldDownloadKeepsTheWaitingVoiceNote() {
        storedJob(JobStatus.READY)
        removeModel()
        tapCancel(voiceNote = false)
        await("setup") { state == TldhUiState.NeedsModel }
        settle()
        assertEquals(JobStatus.READY, onDisk().status)
    }

    @Test
    fun cancelInTheNotificationOfARunningJobEndsIt() {
        whisper("hold")
        share(voiceNote())
        await("whisper running") { runs().size == 1 }
        tapCancel(voiceNote = true)
        assertEquals(TldhUiState.Idle, state)
        awaitNoJobFiles()
    }

    // --- Progress notification ---

    @Test
    fun progressNotificationLeadsWithThePercentageAndHoldsNoWordsOfTheVoiceNote() {
        whisper("hold")
        share(voiceNote())
        await("progress and live text") { (state as? TldhUiState.Processing)?.info?.let { it.progress == 50 && it.liveText.isNotEmpty() } == true }

        val status = engine.currentWork()!!
        assertTrue(status.title, status.title.startsWith("50 % "))
        assertEquals("Sprachnachricht", status.text)

        val shown = WorkNotifications.work(app, status)
        assertEquals(status.title, shown.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals(status.text, shown.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals(50, shown.extras.getInt(Notification.EXTRA_PROGRESS))
        assertFalse(shown.extras.toString(), shown.extras.toString().contains("Hallo"))
        assertTrue(shown.extras.toString().contains(status.title))
    }

    // --- First use without a model ---

    @Test
    fun voiceNoteSharedBeforeSetupSurvivesProcessDeath() {
        removeModel()
        val original = voiceNote()
        share(original)
        await("setup") { state == TldhUiState.NeedsModel }
        assertEquals(JobStatus.READY, onDisk().status)
        // The user has left the app while it was still preparing.
        val notice = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications.last()
        assertEquals("Sprachnachricht wartet", notice.extras.getString(Notification.EXTRA_TITLE))

        // The sharing app is gone too: from here on only the working copy is used.
        killProcess()
        assertTrue(original.delete())
        await("setup after restart") { state == TldhUiState.NeedsModel }

        installModel()
        engine.useInstalledModel(WhisperModelCatalog.base)
        assertEquals("Hallo Welt", awaitState<TldhUiState.Result>().transcription.transcript)
    }

    @Test
    fun closingTheSetupSaysThatTheVoiceNoteIsDiscarded() {
        storedJob(JobStatus.READY)
        removeModel()
        await("setup") { state == TldhUiState.NeedsModel }
        engine.closeSetup()
        assertEquals(TldhUiState.Idle, state)
        assertEquals(TldhEngine.TOAST_DISCARDED, engine.toast.value)
        awaitNoJobFiles()
    }

    // --- Cancel and share again, in every phase ---

    @Test
    fun cancelWhileTheJobFolderIsCreatedLeavesNothingBehind() {
        awaitRestored()
        repeat(40) { round ->
            share(voiceNote())
            Thread.sleep(round % 8L)
            engine.endSession(TldhEngine.TOAST_CANCELLED)
            settle(40)
        }
        awaitNoJobFiles()
        killProcess()
        awaitRestored()
        assertNull(engine.toast.value)
    }

    @Test
    fun cancelWhilePreparingEndsTheJob() {
        val reading = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        share(voiceNote { file -> reading.countDown(); goOn.await(); file.inputStream() })
        await("reading the shared file") { reading.count == 0L }
        assertEquals(JobStatus.PREPARING, onDisk().status)
        engine.endSession(TldhEngine.TOAST_CANCELLED)
        goOn.countDown()
        settle()
        assertEquals(TldhUiState.Idle, state)
        assertEquals(emptyList<String>(), runs())
        awaitNoJobFiles()
    }

    @Test
    fun cancelWhileTranscribingEndsTheJobAndTheProcess() {
        whisper("hold")
        share(voiceNote())
        await("whisper running") { runs().size == 1 }
        engine.endSession(TldhEngine.TOAST_CANCELLED)
        releaseWhisper()
        settle()
        assertEquals(TldhUiState.Idle, state)
        awaitNoJobFiles()
    }

    @Test
    fun discardingAnInterruptedJobDeletesIt() {
        storedJob(JobStatus.TRANSCRIBING, attempts = 2)
        awaitState<TldhUiState.Interrupted>()
        engine.discardInterrupted()
        assertEquals(TldhEngine.TOAST_DISCARDED, engine.toast.value)
        awaitNoJobFiles()
    }

    @Test
    fun newVoiceNoteDuringRestoreReplacesTheOldOneBeforeItRuns() {
        val old = storedJob(JobStatus.READY)
        share(voiceNote())
        awaitState<TldhUiState.Result>()
        assertFalse(File(jobs, old.id).exists())
        assertEquals("Only the new voice note is transcribed", 1, runs().size)
        assertFalse(runs().single().contains(old.id))
    }

    @Test
    fun newVoiceNoteDuringTranscriptionReplacesTheRunningOne() {
        whisper("hold")
        share(voiceNote("first.opus"))
        await("whisper running") { runs().size == 1 }
        val first = onDisk().id
        whisper("ok")
        share(voiceNote("second.opus"))
        awaitState<TldhUiState.Result>()
        await("only the second job left") { jobs.list()!!.size == 1 }
        assertFalse(File(jobs, first).exists())
        assertTrue(onDisk().meta!!.displayName!!.endsWith("second.opus"))
    }

    // --- Background service and child process ---

    @Test
    fun serviceIsStartedAgainWhenTheUserComesBack() {
        storedJob(JobStatus.READY)
        whisper("hold")
        await("whisper running") { runs().size == 1 }
        // As if Android had refused the start because the user left right away.
        startedServices()
        engine.onVisible()
        assertEquals(1, startedServices())
        releaseWhisper()
        awaitState<TldhUiState.Result>()
        startedServices()
        engine.onVisible()
        assertEquals("Nothing runs, nothing to start", 0, startedServices())
    }

    @Test
    fun everyRunUsesItsOwnFilesAndRemovesThoseOfDeadRuns() {
        val job = storedJob(JobStatus.TRANSCRIBING, attempts = 1)
        val leftover = File(jobs, "${job.id}/tldh-whisper-output.json").apply { writeText("{}") }
        whisper("killed")
        awaitState<TldhUiState.Interrupted>()
        assertFalse(leftover.exists())
        whisper("ok")
        engine.retryInterrupted()
        awaitState<TldhUiState.Result>()
        assertEquals(2, runs().toSet().size)
        assertEquals(setOf("state.json", JobStore.PCM_NAME), File(jobs, job.id).list()!!.toSet())
    }

    // --- The original ---

    @Test
    fun originalStaysByteIdenticalThroughFailureRetryRestartAndClose() {
        val original = voiceNote()
        val bytes = original.readBytes()
        val modified = original.lastModified()
        whisper("killed")
        share(original)
        awaitState<TldhUiState.Interrupted>()
        whisper("ok")
        engine.retryInterrupted()
        awaitState<TldhUiState.Result>()
        killProcess()
        awaitState<TldhUiState.Result>()
        engine.endSession(TldhEngine.TOAST_SESSION_DELETED)
        awaitNoJobFiles()
        assertArrayEquals(bytes, original.readBytes())
        assertEquals(modified, original.lastModified())
        assertEquals(listOf(original.name), original.parentFile!!.list()!!.toList())
    }

    /** The start-up restore of a fresh engine is over. */
    private fun awaitRestored() {
        assertNotNull(engine)
        settle()
    }
}
