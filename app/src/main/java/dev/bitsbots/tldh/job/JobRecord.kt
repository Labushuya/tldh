package dev.bitsbots.tldh.job

import dev.bitsbots.tldh.audio.AudioFormat
import dev.bitsbots.tldh.audio.AudioMetadata
import dev.bitsbots.tldh.audio.AudioValidation
import dev.bitsbots.tldh.transcription.SpeechGap
import dev.bitsbots.tldh.transcription.TranscriptWord
import org.json.JSONArray
import org.json.JSONObject

/** Where a job stands. Unknown or missing values never reach the app: such a state is discarded. */
enum class JobStatus(val wire: String) {
    /** The working copy is being decoded; a job that stays here is incomplete and gets discarded. */
    PREPARING("preparing"),

    /** The working copy is complete; transcription has not started yet. */
    READY("ready"),

    /** The recognition was started. A job found in this state after a restart was interrupted. */
    TRANSCRIBING("transcribing"),

    /** Transcript and summary inputs are stored; the result can be shown again. */
    DONE("done");

    companion object {
        fun fromWire(value: String?): JobStatus? = entries.firstOrNull { it.wire == value }
    }
}

/** What the result card needs from the audio's metadata, stored so the card can be rebuilt. */
data class JobMeta(
    val displayName: String?,
    val sizeBytes: Long?,
    val mimeType: String?,
    val extension: String?,
    val durationMs: Long?,
    val formatName: String,
    val warnings: List<String>
) {
    fun toAudioMetadata(): AudioMetadata = AudioMetadata(
        uriString = "",
        displayName = displayName,
        mimeType = mimeType,
        sizeBytes = sizeBytes,
        durationMs = durationMs,
        format = AudioFormat.entries.firstOrNull { it.name == formatName } ?: AudioFormat.UNKNOWN,
        headerBytes = ByteArray(0),
        extension = extension,
        headerProbeBytes = 0,
        validation = AudioValidation(accepted = true, rejectReasons = emptyList(), warnings = warnings)
    )

    companion object {
        fun of(metadata: AudioMetadata): JobMeta = JobMeta(
            displayName = metadata.displayName,
            sizeBytes = metadata.sizeBytes,
            mimeType = metadata.mimeType,
            extension = metadata.extension,
            durationMs = metadata.durationMs,
            formatName = metadata.format.name,
            warnings = metadata.validation.warnings
        )
    }
}

/**
 * One voice note in progress or done. Stored as state.json inside its job folder. [corrections] maps
 * a word index to the user's own spelling; no screen writes it yet, the format is only reserved.
 */
data class JobRecord(
    val id: String,
    val status: JobStatus,
    val createdAtMs: Long,
    /** Recognition runs started for this job. Incremented before each run, so a crash during a run counts. */
    val attempts: Int = 0,
    /** [dev.bitsbots.tldh.ui.AudioOrigin] name. */
    val origin: String,
    val title: String,
    val subtitle: String,
    val meta: JobMeta? = null,
    val sampleRate: Int = 16_000,
    /** Exact byte size of the complete working copy; set once the job is READY. */
    val pcmBytes: Long? = null,
    val transcript: String? = null,
    val words: List<TranscriptWord> = emptyList(),
    /** Speech without words. Empty also in results from before this was stored: nobody looked for it. */
    val gaps: List<SpeechGap> = emptyList(),
    /** Where something may be missing. Empty also in results from before this was stored. */
    val possibleGaps: List<SpeechGap> = emptyList(),
    val performance: List<String> = emptyList(),
    /**
     * Id of the [dev.bitsbots.tldh.transcription.RecognitionModel] of the last run, so a restart continues
     * with the same one. Null before the first run and in jobs from before this was stored.
     */
    val modelId: String? = null,
    /** The run's model and settings as shown in the technical details. */
    val modelName: String? = null,
    val elapsedMs: Long? = null,
    /**
     * How often the finished result was about to be shown without reaching the screen. Counted before
     * showing it and reset once it was visible, so a result that crashes the app is noticed.
     */
    val resultOpens: Int = 0,
    val corrections: Map<Int, String> = emptyMap()
)

/** JSON codec for state.json. Formatversion 1; anything else, or any malformed field, decodes to null. */
object JobCodec {
    const val FORMAT_VERSION = 1

    fun encode(record: JobRecord): String = JSONObject().apply {
        put("formatVersion", FORMAT_VERSION)
        put("id", record.id)
        put("status", record.status.wire)
        put("createdAtMs", record.createdAtMs)
        put("attempts", record.attempts)
        put("origin", record.origin)
        put("title", record.title)
        put("subtitle", record.subtitle)
        put("meta", record.meta?.let { meta ->
            JSONObject().apply {
                put("displayName", meta.displayName ?: JSONObject.NULL)
                put("sizeBytes", meta.sizeBytes ?: JSONObject.NULL)
                put("mimeType", meta.mimeType ?: JSONObject.NULL)
                put("extension", meta.extension ?: JSONObject.NULL)
                put("durationMs", meta.durationMs ?: JSONObject.NULL)
                put("formatName", meta.formatName)
                put("warnings", JSONArray(meta.warnings))
            }
        } ?: JSONObject.NULL)
        put("sampleRate", record.sampleRate)
        put("pcmBytes", record.pcmBytes ?: JSONObject.NULL)
        put("transcript", record.transcript ?: JSONObject.NULL)
        put("words", JSONArray().also { array ->
            record.words.forEach { word ->
                array.put(JSONObject().apply {
                    put("t", word.text)
                    put("s", word.startMs ?: JSONObject.NULL)
                    put("e", word.endMs ?: JSONObject.NULL)
                    put("p", word.probability.toDouble())
                })
            }
        })
        put("gaps", encodeGaps(record.gaps))
        put("possibleGaps", encodeGaps(record.possibleGaps))
        put("performance", JSONArray(record.performance))
        put("modelId", record.modelId ?: JSONObject.NULL)
        put("modelName", record.modelName ?: JSONObject.NULL)
        put("elapsedMs", record.elapsedMs ?: JSONObject.NULL)
        put("resultOpens", record.resultOpens)
        put("corrections", JSONObject().also { obj -> record.corrections.forEach { (index, text) -> obj.put(index.toString(), text) } })
    }.toString()

    /** Returns null for unreadable, unknown or inconsistent data. Never throws. */
    fun decode(text: String): JobRecord? = runCatching { decodeUnchecked(JSONObject(text)) }.getOrNull()

    private fun decodeUnchecked(json: JSONObject): JobRecord? {
        if (json.getInt("formatVersion") != FORMAT_VERSION) return null
        val status = JobStatus.fromWire(json.getString("status")) ?: return null
        val attempts = json.getInt("attempts")
        val sampleRate = json.getInt("sampleRate")
        val pcmBytes = json.optLongOrNull("pcmBytes")
        val resultOpens = json.optInt("resultOpens", 0)
        if (attempts < 0 || resultOpens < 0 || sampleRate <= 0 || (pcmBytes != null && pcmBytes < 0)) return null
        val id = json.getString("id")
        if (id.isBlank()) return null
        return JobRecord(
            id = id,
            status = status,
            createdAtMs = json.getLong("createdAtMs"),
            attempts = attempts,
            origin = json.getString("origin"),
            title = json.getString("title"),
            subtitle = json.getString("subtitle"),
            meta = json.optJSONObject("meta")?.let { decodeMeta(it) },
            sampleRate = sampleRate,
            pcmBytes = pcmBytes,
            transcript = json.optStringOrNull("transcript"),
            words = json.getJSONArray("words").let { array ->
                List(array.length()) { index -> decodeWord(array.getJSONObject(index)) }
            },
            gaps = decodeGaps(json, "gaps"),
            possibleGaps = decodeGaps(json, "possibleGaps"),
            performance = json.getJSONArray("performance").let { array -> List(array.length()) { array.getString(it) } },
            modelId = json.optStringOrNull("modelId"),
            modelName = json.optStringOrNull("modelName"),
            elapsedMs = json.optLongOrNull("elapsedMs"),
            resultOpens = resultOpens,
            corrections = json.getJSONObject("corrections").let { obj ->
                obj.keys().asSequence().associate { key -> key.toInt() to obj.getString(key) }
            }
        )
    }

    private fun encodeGaps(gaps: List<SpeechGap>) = JSONArray().also { array ->
        gaps.forEach { gap -> array.put(JSONObject().put("s", gap.startMs).put("e", gap.endMs)) }
    }

    private fun decodeGaps(json: JSONObject, key: String): List<SpeechGap> = if (!json.has(key)) emptyList() else json.getJSONArray(key).let { array ->
        List(array.length()) { array.getJSONObject(it).let { gap -> SpeechGap(gap.getLong("s"), gap.getLong("e")) } }
    }

    private fun decodeMeta(json: JSONObject) = JobMeta(
        displayName = json.optStringOrNull("displayName"),
        sizeBytes = json.optLongOrNull("sizeBytes"),
        mimeType = json.optStringOrNull("mimeType"),
        extension = json.optStringOrNull("extension"),
        durationMs = json.optLongOrNull("durationMs"),
        formatName = json.getString("formatName"),
        warnings = json.getJSONArray("warnings").let { array -> List(array.length()) { array.getString(it) } }
    )

    private fun decodeWord(json: JSONObject) = TranscriptWord(
        text = json.getString("t"),
        startMs = json.optLongOrNull("s"),
        endMs = json.optLongOrNull("e"),
        probability = json.getDouble("p").toFloat().coerceIn(0f, 1f)
    )

    private fun JSONObject.optLongOrNull(key: String): Long? = if (isNull(key) || !has(key)) null else getLong(key)
    private fun JSONObject.optStringOrNull(key: String): String? = if (isNull(key) || !has(key)) null else getString(key)
}
