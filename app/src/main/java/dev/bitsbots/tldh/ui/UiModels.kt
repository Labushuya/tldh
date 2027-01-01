package dev.bitsbots.tldh.ui

import dev.bitsbots.tldh.engine.RunProblem
import dev.bitsbots.tldh.share.SharedAudio
import dev.bitsbots.tldh.summarization.AudioSummary
import dev.bitsbots.tldh.transcription.TranscriptionOutcome
import dev.bitsbots.tldh.transcription.RecognitionEngine
import dev.bitsbots.tldh.transcription.RecognitionModel
import dev.bitsbots.tldh.transcription.TinyAsrGerman
import dev.bitsbots.tldh.transcription.storageBytes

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
    val durationMs: Long? = null,
    /** How much audio the recognizer works on at once. */
    val windowMs: Int = 30_000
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

data class ModelDownload(val spec: RecognitionModel, val progress: Float)

data class ModelUiState(
    /** What this build can run on this phone; empty if nothing. */
    val offered: List<RecognitionModel>,
    val recommended: RecognitionModel,
    val installed: List<RecognitionModel>,
    val active: RecognitionModel?,
    val download: ModelDownload?,
    val error: String?
) {
    val runtimeAvailable: Boolean get() = offered.isNotEmpty()
    val storageBytes: Long get() = installed.sumOf { it.storageBytes }

    /** Installed, but another model is in use: can be deleted without having to load anything again. */
    val unused: List<RecognitionModel> get() = installed.filter { it != active }

    /** Somebody who set up Whisper in an earlier version and does not have "Schnell" yet. */
    val suggestsQuick: Boolean
        get() = active?.engine == RecognitionEngine.WHISPER && TinyAsrGerman in offered && TinyAsrGerman !in installed && download == null
}
