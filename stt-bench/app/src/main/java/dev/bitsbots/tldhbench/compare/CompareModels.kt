package dev.bitsbots.tldhbench.compare

/** Language of the voice note; every engine here recognizes exactly the one it is given. */
enum class CompareLanguage(val code: String, val label: String) {
    GERMAN("de", "Deutsch"),
    ENGLISH("en", "Englisch")
}

/** A recognized word with the time it starts and how sure the engine was (0..1, least sure part). */
data class CompareWord(val text: String, val startMs: Long, val endMs: Long, val probability: Float?) {
    /** The same limits as in tl;dh, so "unsure" means the same thing for both engines. */
    val unsure: Boolean get() = probability != null && probability < UNSURE_BELOW

    companion object {
        const val UNSURE_BELOW = 0.70f
    }
}

/** A model file: downloaded from a pinned revision, checked by SHA-256 and stored unpacked. */
data class ModelFile(
    val fileName: String,
    val url: String,
    val sha256: String,
    val downloadBytes: Long,
    val gzip: Boolean,
    val storedBytes: Long
)

object CompareModelCatalog {
    private const val TINY = "https://huggingface.co/TelegramMessenger/TinyASR/resolve/0b8ad96c026b90e3d47e20fa2b3d7b0c87a68239/models"
    private const val WHISPER = "https://huggingface.co/ggerganov/whisper.cpp/resolve/5359861c739e955e79d9a303bcbc70fb988958b1"

    /** TinyASR's pack with French and German. */
    val tinyGerman = ModelFile(
        "tinyasr-fr-de.tzf", "$TINY/fr-de.tzf.gz",
        "bad824503ae2250abab9004e36e863746e540209e01200a2294314e185a6b226", 32_274_593L, true, 37_013_290L
    )

    /** TinyASR's pack with English, Spanish, Italian and Portuguese. */
    val tinyEnglish = ModelFile(
        "tinyasr-en-es-it-pt.tzf", "$TINY/en-es-it-pt.tzf.gz",
        "7f2dcfcf16abd076769291aff538afa48ae08697c1ec69b90c7b9896f28b2e20", 32_201_841L, true, 36_923_569L
    )

    /** Finds the pauses for TinyASR (Silero VAD, MIT). */
    val voiceActivity = ModelFile(
        "silero_vad.onnx", "$TINY/silero_vad.onnx.gz",
        "4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13", 1_936_861L, true, 2_204_103L
    )

    /** The very file tl;dh uses as "Genau". */
    val whisperSmall = ModelFile(
        "ggml-small-q5_1.bin", "$WHISPER/ggml-small-q5_1.bin",
        "ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb", 190_085_487L, false, 190_085_487L
    )

    fun tiny(language: CompareLanguage): ModelFile = when (language) {
        CompareLanguage.GERMAN -> tinyGerman
        CompareLanguage.ENGLISH -> tinyEnglish
    }

    fun filesFor(language: CompareLanguage): List<ModelFile> = listOf(tiny(language), voiceActivity, whisperSmall)
}

/** One engine's result for one voice note. */
data class EngineRun(
    val name: String,
    val words: List<CompareWord>,
    /** From starting the engine to its last word, model loading included: what the user waits for. */
    val wallMs: Long,
    val threads: Int
) {
    val transcript: String get() = words.joinToString(" ") { it.text }

    fun speed(audioMs: Long): Double? = if (wallMs > 0 && audioMs > 0) audioMs.toDouble() / wallMs else null
}

object EngineThreads {
    /** The same rule as tl;dh: the phone's fast cores (at least 70 % of the top clock), 2 to 6. */
    fun forCores(coreMaxFreqKhz: List<Long>): Int {
        val known = coreMaxFreqKhz.filter { it > 0 }
        if (known.isEmpty()) return 4
        return known.count { it >= known.max() * 0.7 }.coerceIn(2, 6)
    }
}
