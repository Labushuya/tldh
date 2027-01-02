package dev.bitsbots.tldh.ui

import dev.bitsbots.tldh.device.RunVerdict
import dev.bitsbots.tldh.engine.RunProblem
import dev.bitsbots.tldh.share.SharedAudio
import dev.bitsbots.tldh.summarization.AudioSummary
import dev.bitsbots.tldh.transcription.RecognitionEngine
import dev.bitsbots.tldh.transcription.RecognitionModel
import dev.bitsbots.tldh.transcription.TestResult
import dev.bitsbots.tldh.transcription.TinyAsrGerman
import dev.bitsbots.tldh.transcription.TranscriptionOutcome
import dev.bitsbots.tldh.transcription.downloadBytes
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
    val windowMs: Int = 30_000,
    /** Too hot to start: the run waits and then starts by itself. */
    val cooling: Boolean = false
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

    /** The voice note is still there, but [problem] stopped it: the user retries it, takes another recognition or discards it. */
    data class Interrupted(
        val title: String,
        val problem: RunProblem,
        /** The recognition it was tried with. Null if another one would not help, e.g. because there is a result already. */
        val triedWith: RecognitionModel? = null,
        /** The files of [triedWith] were damaged and are deleted: they have to be loaded again. */
        val damaged: Boolean = false,
        /** What the phone is short of, if that is why it did not start. */
        val notReady: RunVerdict? = null,
        /** The phone is short of something, but the user may start it anyway. */
        val mayInsist: Boolean = false,
        /** "Schnell" can do it in spite of that, and is the better way. */
        val quickInstead: Boolean = false
    ) : TldhUiState

    /** The user picks the recognition for the voice note that [interrupted] stopped. Closing leads back there. */
    data class ChooseRecognition(
        val interrupted: Interrupted,
        /** Load the damaged recognition again instead of taking another one. */
        val reload: Boolean
    ) : TldhUiState
}

data class ModelDownload(val spec: RecognitionModel, val progress: Float)

/** Loading [spec] would transfer [bytes] over mobile data or a hotspot. Nothing is loaded until the user says yes. */
data class MeteredQuestion(val spec: RecognitionModel, val bytes: Long)

data class ModelUiState(
    /** What this build can run on this phone; empty if nothing. */
    val offered: List<RecognitionModel>,
    val recommended: RecognitionModel,
    val installed: List<RecognitionModel>,
    val active: RecognitionModel?,
    val download: ModelDownload?,
    val error: String?,
    /** Not complete, but on the phone: a download that ended too early, with the bytes it takes up. */
    val unfinished: Map<RecognitionModel, Long> = emptyMap(),
    /** Just loaded, now transcribing the test sentence. */
    val testing: RecognitionModel? = null,
    val tests: Map<RecognitionModel, TestResult> = emptyMap(),
    /** Can never run on this phone. */
    val unsuitable: List<RecognitionModel> = emptyList(),
    /** Start also if memory is short, without asking: the user wanted that once. Can be taken back in the settings. */
    val startsAnyway: Set<RecognitionModel> = emptySet(),
    val meteredQuestion: MeteredQuestion? = null
) {
    /** Nothing about the models can be changed right now. */
    val busy: Boolean get() = download != null || testing != null

    /** On the phone, but it did not pass its test here. */
    val failed: List<RecognitionModel> get() = installed.filter { tests[it]?.passed == false }

    val runtimeAvailable: Boolean get() = offered.isNotEmpty()
    val storageBytes: Long get() = installed.sumOf { it.storageBytes } + unfinished.values.sum()

    /**
     * What a setup selects first: nothing has to be loaded if something is there, else the recommendation, else the
     * smallest download. What failed its test on this phone only comes last.
     */
    val suggestion: RecognitionModel?
        get() = (listOfNotNull(active) + installed + recommended + offered.sortedBy { it.downloadBytes }).filter { it in offered }.let { order ->
            order.firstOrNull { it !in failed } ?: order.firstOrNull()
        }

    /** Not in use: can be deleted without having to load anything again for the next voice note. */
    val unused: List<RecognitionModel> get() = installed.filter { it != active } + unfinished.keys

    fun bytesOf(model: RecognitionModel): Long = unfinished[model] ?: model.storageBytes

    /** Somebody who set up Whisper in an earlier version and does not have "Schnell" yet. */
    val suggestsQuick: Boolean
        get() = active?.engine == RecognitionEngine.WHISPER && TinyAsrGerman in offered && TinyAsrGerman !in installed && !busy
}
