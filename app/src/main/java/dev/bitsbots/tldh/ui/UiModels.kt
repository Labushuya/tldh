package dev.bitsbots.tldh.ui

import dev.bitsbots.tldh.analysis.CorrectedText
import dev.bitsbots.tldh.analysis.Correction
import dev.bitsbots.tldh.analysis.DifferenceFinding
import dev.bitsbots.tldh.analysis.TextComparison
import dev.bitsbots.tldh.device.RunVerdict
import dev.bitsbots.tldh.engine.RunProblem
import dev.bitsbots.tldh.job.CheckStop
import dev.bitsbots.tldh.share.SharedAudio
import dev.bitsbots.tldh.summarization.AudioSummary
import dev.bitsbots.tldh.transcription.CohereNano
import dev.bitsbots.tldh.transcription.RecognitionEngine
import dev.bitsbots.tldh.transcription.RecognitionModel
import dev.bitsbots.tldh.transcription.TestResult
import dev.bitsbots.tldh.transcription.TinyAsrGerman
import dev.bitsbots.tldh.transcription.TranscriptWord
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
    val cooling: Boolean = false,
    /** "Genau" checks the text afterwards, so reaching the end of this run is not the end of the work. */
    val checkFollows: Boolean = false
)

/** How far the check of a text from "Schnell" with "Genau" is. */
sealed interface SecondPass {
    data class Running(val progress: Int) : SecondPass

    /** "Genauer prüfen" starts it. [reason] says why it did not run by itself or not to its end. */
    data class Stopped(val reason: CheckStop?) : SecondPass

    /** Both texts are there, and the user can switch between them. What the user has corrected or confirmed does not count. */
    data class Done(
        val differences: Int,
        /** Those about a number, a time, an amount or a negation. */
        val critical: Int,
        /** Corrections in the quick text that nobody can say the place of in the accurate one. */
        val questions: Int = 0
    ) : SecondPass
}

/** The last change somebody has made to a text, as long as it can be taken back with one tap. */
data class TextChange(
    val message: String,
    /** What all corrections were before. */
    val before: List<Correction>,
    /** False if the phone could not store it, e.g. because the storage is full. */
    val stored: Boolean = true
)

/** What the text of "Genau" is compared with, and what came of it. Counts the words as they are shown. */
class CheckedText(
    val comparison: TextComparison,
    val quickWords: List<TranscriptWord>,
    /** The differences that are listed under "Stellen prüfen". */
    val critical: List<DifferenceFinding>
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
        val subtitle: String,
        /** Set exactly for the text of "Genau" that checked one of "Schnell". */
        val checked: CheckedText? = null,
        /** How the words of [transcription] came about: what was recognized and what the user made of it. */
        val text: CorrectedText = CorrectedText.of(transcription.words, transcription.gaps, transcription.possibleGaps)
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
    val meteredQuestion: MeteredQuestion? = null,
    /** The setting "Automatisch genau prüfen". It is kept while [canCheck] is false, but has no meaning then. */
    val autoCheck: Boolean = true
) {
    /** "Schnell" and "Genau" are both ready on this phone. */
    val canCheck: Boolean get() = listOf(TinyAsrGerman, CohereNano).all { it in installed && it !in failed }

    /** The next voice note runs with "Schnell" first and then with "Genau". Whoever uses Whisper keeps it alone. */
    val checksAfterwards: Boolean get() = autoCheck && canCheck && active?.engine != RecognitionEngine.WHISPER

    /** What the next voice note starts with. */
    val first: RecognitionModel? get() = if (checksAfterwards) TinyAsrGerman else active

    /** In the order they run. */
    val inUse: List<RecognitionModel> get() = if (checksAfterwards) listOf(TinyAsrGerman, CohereNano) else listOfNotNull(active)

    /**
     * What setup and settings offer. Whisper is the way out if "Schnell" does not work on this phone, and stays for
     * those who have it.
     */
    val choices: List<RecognitionModel>
        get() = offered.filter {
            it.engine != RecognitionEngine.WHISPER || it in installed || it in unfinished || TinyAsrGerman !in offered || TinyAsrGerman in failed
        }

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
        get() = (inUse + installed + recommended + offered.sortedBy { it.downloadBytes }).filter { it in offered }.let { order ->
            order.firstOrNull { it !in failed } ?: order.firstOrNull()
        }

    /** Not in use: can be deleted without having to load anything again for the next voice note. */
    val unused: List<RecognitionModel> get() = installed.filter { it !in inUse } + unfinished.keys

    fun bytesOf(model: RecognitionModel): Long = unfinished[model] ?: model.storageBytes

    /** Somebody who set up Whisper in an earlier version and does not have "Schnell" yet. */
    val suggestsQuick: Boolean
        get() = active?.engine == RecognitionEngine.WHISPER && TinyAsrGerman in offered && TinyAsrGerman !in installed && !busy

    /** "Schnell" works here, and this phone could also check its texts. */
    val suggestsAccurate: Boolean
        get() = active == TinyAsrGerman && TinyAsrGerman !in failed && CohereNano in offered && CohereNano !in installed && !busy
}
