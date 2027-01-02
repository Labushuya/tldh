package dev.bitsbots.tldh.transcription

import java.io.File

enum class TranscriptionStatus {
    COMPLETED,
    SKIPPED,
    UNAVAILABLE,
    FAILED
}

data class TranscriptionOutcome(
    val status: TranscriptionStatus,
    val transcript: String? = null,
    val message: String,
    val engine: String = "whisper.cpp",
    val elapsedMs: Long? = null,
    val modelName: String? = null,
    val words: List<TranscriptWord> = emptyList(),
    /** Prepared 16 kHz mono PCM16 for snippet playback; null when the copy is missing or damaged. */
    val pcmFile: File? = null,
    val sampleRate: Int = 16_000,
    /** Speed, cores and clock per display/app state while whisper ran, for the technical details. */
    val performance: List<String> = emptyList(),
    /** Where somebody speaks but no words were recognized, in order. */
    val gaps: List<SpeechGap> = emptyList(),
    /** Where something may be missing, in order; see [SpeechGaps.findPossible]. Only hinted at in the transcript. */
    val possibleGaps: List<SpeechGap> = emptyList(),
    /** So much is missing that the result says so first, see [SpeechGaps.isMuch]. */
    val muchMissing: Boolean = false,
    /** The recognition tends to leave out single words without a trace; the result says so below the text. */
    val mayOmitWords: Boolean = false,
    /** Words about numbers, times, amounts or negations that another recognition understood differently. */
    val doubtful: Set<Int> = emptySet()
) {
    val hasTranscript: Boolean = status == TranscriptionStatus.COMPLETED && !transcript.isNullOrBlank()
    val uncertainWords: List<TranscriptWord> get() = words.filter { it.confidence != ConfidenceLevel.SICHER }
}
