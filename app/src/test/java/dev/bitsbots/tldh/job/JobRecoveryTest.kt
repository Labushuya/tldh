package dev.bitsbots.tldh.job

import org.junit.Assert.assertEquals
import org.junit.Test

class JobRecoveryTest {
    private val now = 1_800_000_000_000L
    private val hour = 60L * 60L * 1000L

    private fun record(
        status: JobStatus,
        attempts: Int = 0,
        createdAtMs: Long = now - hour,
        withMeta: Boolean = true,
        resultOpens: Int = 0
    ) = JobRecord(
        id = "id",
        status = status,
        createdAtMs = createdAtMs,
        attempts = attempts,
        origin = "SHARE",
        title = "t",
        subtitle = "s",
        meta = if (withMeta) JobMeta(null, null, null, null, null, "UNKNOWN", emptyList()) else null,
        pcmBytes = 100L,
        resultOpens = resultOpens
    )

    @Test
    fun preparingJobIsIncompleteAndDiscarded() {
        assertEquals(RecoveryAction.Discard(DiscardReason.INCOMPLETE), JobRecovery.decide(record(JobStatus.PREPARING), pcmComplete = false, nowMs = now))
    }

    @Test
    fun readyJobWithCompleteAudioResumesWithoutAsking() {
        assertEquals(RecoveryAction.Resume, JobRecovery.decide(record(JobStatus.READY), pcmComplete = true, nowMs = now))
    }

    @Test
    fun readyJobWithDamagedAudioIsDiscarded() {
        assertEquals(RecoveryAction.Discard(DiscardReason.INCOMPLETE), JobRecovery.decide(record(JobStatus.READY), pcmComplete = false, nowMs = now))
    }

    @Test
    fun firstInterruptedRunResumesAutomatically() {
        assertEquals(RecoveryAction.Resume, JobRecovery.decide(record(JobStatus.TRANSCRIBING, attempts = 1), pcmComplete = true, nowMs = now))
    }

    @Test
    fun secondInterruptedRunAsksInsteadOfRestarting() {
        assertEquals(RecoveryAction.AskAfterCrashes, JobRecovery.decide(record(JobStatus.TRANSCRIBING, attempts = 2), pcmComplete = true, nowMs = now))
        assertEquals(RecoveryAction.AskAfterCrashes, JobRecovery.decide(record(JobStatus.READY, attempts = 3), pcmComplete = true, nowMs = now))
    }

    @Test
    fun doneJobShowsItsResult() {
        assertEquals(RecoveryAction.ShowResult, JobRecovery.decide(record(JobStatus.DONE, attempts = 1), pcmComplete = true, nowMs = now))
    }

    @Test
    fun doneJobWithDamagedAudioStillShowsItsResult() {
        assertEquals(RecoveryAction.ShowResult, JobRecovery.decide(record(JobStatus.DONE, attempts = 1), pcmComplete = false, nowMs = now))
    }

    @Test
    fun resultThatFailedToShowTwiceAsksInsteadOfOpening() {
        assertEquals(RecoveryAction.ShowResult, JobRecovery.decide(record(JobStatus.DONE, resultOpens = 1), pcmComplete = true, nowMs = now))
        assertEquals(RecoveryAction.AskAfterCrashes, JobRecovery.decide(record(JobStatus.DONE, resultOpens = 2), pcmComplete = true, nowMs = now))
    }

    @Test
    fun doneJobWithoutMetadataIsInvalid() {
        assertEquals(RecoveryAction.Discard(DiscardReason.INVALID), JobRecovery.decide(record(JobStatus.DONE, withMeta = false), pcmComplete = true, nowMs = now))
    }

    @Test
    fun jobOlderThan24HoursExpiresInEveryStatus() {
        val old = now - 24 * hour
        JobStatus.entries.forEach { status ->
            assertEquals(RecoveryAction.Discard(DiscardReason.EXPIRED), JobRecovery.decide(record(status, createdAtMs = old), pcmComplete = true, nowMs = now))
        }
    }

    @Test
    fun jobJustUnder24HoursIsKept() {
        assertEquals(RecoveryAction.ShowResult, JobRecovery.decide(record(JobStatus.DONE, createdAtMs = now - 24 * hour + 1), pcmComplete = true, nowMs = now))
    }

    @Test
    fun jobFromTheFutureIsInvalidAndDiscarded() {
        assertEquals(RecoveryAction.Discard(DiscardReason.EXPIRED), JobRecovery.decide(record(JobStatus.DONE, createdAtMs = now + 3 * hour), pcmComplete = true, nowMs = now))
    }
}
