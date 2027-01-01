package dev.bitsbots.tldh.job

/** What to do with a job that was found on start-up. */
sealed interface RecoveryAction {
    /** Remove the job. The reason decides whether the user is told why. */
    data class Discard(val reason: DiscardReason) : RecoveryAction

    /** Show the stored result again, with corrections. */
    data object ShowResult : RecoveryAction

    /** Run transcription again from the complete working copy, without asking. */
    data object Resume : RecoveryAction

    /** Whisper runs for this job already failed twice: ask whether to retry or discard. */
    data object AskAfterCrashes : RecoveryAction
}

enum class DiscardReason { EXPIRED, INCOMPLETE, INVALID }

/** Pure decision logic for a job found on start-up; no Android or file access. */
object JobRecovery {
    /** Whisper runs allowed before the user is asked instead of restarting automatically. */
    const val MAX_ATTEMPTS = 2
    const val MAX_AGE_MS = 24L * 60L * 60L * 1000L

    /** Small tolerance for clocks that are set a little ahead; anything further in the future is invalid. */
    private const val CLOCK_SLACK_MS = 5L * 60L * 1000L

    fun isExpired(createdAtMs: Long, nowMs: Long): Boolean =
        nowMs - createdAtMs >= MAX_AGE_MS || createdAtMs > nowMs + CLOCK_SLACK_MS

    fun decide(record: JobRecord, pcmComplete: Boolean, nowMs: Long): RecoveryAction = when {
        isExpired(record.createdAtMs, nowMs) -> RecoveryAction.Discard(DiscardReason.EXPIRED)
        record.status == JobStatus.PREPARING || !pcmComplete -> RecoveryAction.Discard(DiscardReason.INCOMPLETE)
        record.meta == null -> RecoveryAction.Discard(DiscardReason.INVALID)
        record.status == JobStatus.DONE -> RecoveryAction.ShowResult
        record.attempts >= MAX_ATTEMPTS -> RecoveryAction.AskAfterCrashes
        else -> RecoveryAction.Resume
    }
}
