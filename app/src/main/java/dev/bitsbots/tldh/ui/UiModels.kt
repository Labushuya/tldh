package dev.bitsbots.tldh.ui

import dev.bitsbots.tldh.engine.RunProblem
import dev.bitsbots.tldh.share.SharedAudio
import dev.bitsbots.tldh.summarization.AudioSummary
import dev.bitsbots.tldh.transcription.TranscriptionOutcome
import dev.bitsbots.tldh.transcription.WhisperModelSpec

/** Audio shared into tl;dh or picked by the user, not decoded yet. */
data class PendingAudio(val audio: SharedAudio, val origin: AudioOrigin)

enum class ProcessingStage { Prepare, Transcribe, Summarize }

data class ProcessingInfo(
    /** Identifies the run, so late callbacks from a cancelled run are ignored. */
    val token: Int,
    val title: String,
    val subtitle: String,
    val stage: ProcessingStage = ProcessingStage.Prepare,
    val prepareMs: Long? = null,
    val progress: Int = 0,
    val remainingSeconds: Int? = null,
    val levels: List<Float> = emptyList(),
    val liveText: String = "",
    val durationMs: Long? = null
)

sealed interface TldhUiState {
    data object Idle : TldhUiState

    /** A voice note is stored and waits until a recognition model is installed. */
    data object NeedsModel : TldhUiState
    data class Processing(val info: ProcessingInfo) : TldhUiState
    data class Result(
        val summary: AudioSummary,
        val transcription: TranscriptionOutcome,
        val title: String,
        val subtitle: String
    ) : TldhUiState

    /** The file can't be used; there is no voice note open any more. */
    data class Error(val title: String, val message: String) : TldhUiState

    /** The voice note is still there, but [problem] stopped it: the user retries or discards it. */
    data class Interrupted(val title: String, val problem: RunProblem) : TldhUiState
}

data class ModelDownload(val spec: WhisperModelSpec, val progress: Float)

data class ModelUiState(
    val runtimeAvailable: Boolean,
    val recommended: WhisperModelSpec,
    val installed: List<WhisperModelSpec>,
    val active: WhisperModelSpec?,
    val download: ModelDownload?,
    val error: String?
) {
    val storageBytes: Long get() = installed.sumOf { it.sizeBytes }
}
