package dev.bitsbots.tldh.transcription

import dev.bitsbots.tldh.device.DeviceLimits
import dev.bitsbots.tldh.device.PhoneNeeds
import java.util.Locale

/**
 * The programs that turn audio into text. Adding one takes an entry here, a [SpeechRecognizer] in
 * [Recognizers] and its models in [RecognitionModels]; engine, job state and screens only use those.
 */
enum class RecognitionEngine(
    /** As named in the technical details. */
    val label: String,
    /** About how much audio it works on at once; the processing waveform shows it. */
    val windowMs: Int,
    val maxThreads: Int,
    /** A window takes the same time whether it is full or not. */
    val fixedWindow: Boolean
) {
    TINYASR("TinyASR", 20_000, DeviceLimits.TINYASR_MAX_THREADS, fixedWindow = false),
    WHISPER("whisper.cpp", 30_000, DeviceLimits.WHISPER_MAX_THREADS, fixedWindow = true)
}

/** One file of a model: downloaded from a pinned revision, checked by size and SHA-256. */
data class ModelFile(
    val fileName: String,
    val url: String,
    val sha256: String,
    val sizeBytes: Long,
    /** Set if [url] serves the file gzipped: what arrives is checked before it is unpacked, the file itself after. */
    val packed: PackedFile? = null
) {
    val downloadBytes: Long get() = packed?.sizeBytes ?: sizeBytes
}

data class PackedFile(val sha256: String, val sizeBytes: Long)

/** What the user chooses between: an engine with its model files. */
interface RecognitionModel {
    /** Stored in the settings and in open jobs; never change it. */
    val id: String
    val engine: RecognitionEngine
    val displayName: String
    /** The name of the mode, e.g. "Schnell". */
    val qualityLabel: String
    val description: String
    /** Folder below filesDir. */
    val directory: String
    val files: List<ModelFile>
    val needs: PhoneNeeds
}

/** What is transferred; differs from [storageBytes] if files come gzipped. */
val RecognitionModel.downloadBytes: Long get() = files.sumOf { it.downloadBytes }
val RecognitionModel.storageBytes: Long get() = files.sumOf { it.sizeBytes }
val RecognitionModel.downloadLabel: String get() = megabytes(downloadBytes)
val RecognitionModel.storageLabel: String get() = megabytes(storageBytes)

/** Whole megabytes; a small rest does not become nothing. */
fun megabytes(bytes: Long): String = "%.0f MB".format(Locale.GERMANY, bytes.coerceAtLeast(1_000_000L) / 1_000_000.0)

/** "Schnell": TinyASR with its French/German model, and Silero VAD, which finds the pauses for it. */
object TinyAsrGerman : RecognitionModel {
    private const val BASE_URL =
        "https://huggingface.co/TelegramMessenger/TinyASR/resolve/0b8ad96c026b90e3d47e20fa2b3d7b0c87a68239/models"

    val recognizer = ModelFile(
        fileName = "fr-de.tzf",
        url = "$BASE_URL/fr-de.tzf.gz",
        sha256 = "18d414e8063fc51930fde88790432d1072043f8a23962c494371471d3cdbb4dc",
        sizeBytes = 37_013_290L,
        packed = PackedFile("bad824503ae2250abab9004e36e863746e540209e01200a2294314e185a6b226", 32_274_593L)
    )
    val voiceActivity = ModelFile(
        fileName = "silero_vad.onnx",
        url = "$BASE_URL/silero_vad.onnx.gz",
        sha256 = "f6f4407b41e05e277e7f5cfd9b9ae957b1dfe763c6076a934734c0b448e09b31",
        sizeBytes = 2_204_103L,
        packed = PackedFile("4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13", 1_936_861L)
    )

    override val id = "tinyasr-fr-de"
    override val engine = RecognitionEngine.TINYASR
    override val displayName = "TinyASR"
    override val qualityLabel = "Schnell"
    override val description = "Meist in Sekunden fertig, auch bei langen Sprachnachrichten. Kleinster Download."
    override val directory = "tinyasr-models"
    override val files = listOf(recognizer, voiceActivity)
    override val needs = PhoneNeeds(memory = DeviceLimits.TINYASR_MEMORY, small = true)
}

/** All models tl;dh knows, in the order the screens list them. */
object RecognitionModels {
    val all: List<RecognitionModel> = listOf(TinyAsrGerman) + WhisperModelCatalog.models

    fun byId(id: String?): RecognitionModel? = all.firstOrNull { it.id == id }

    /** "Schnell" for every phone. Builds without TinyASR (test emulators) get the matching Whisper model. */
    fun recommendedFor(offered: List<RecognitionModel>, profile: DeviceProfile): RecognitionModel =
        if (TinyAsrGerman in offered) TinyAsrGerman else WhisperModelCatalog.recommendedFor(profile)
}
