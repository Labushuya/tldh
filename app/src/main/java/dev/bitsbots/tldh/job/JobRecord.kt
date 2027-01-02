package dev.bitsbots.tldh.job

import dev.bitsbots.tldh.analysis.Correction
import dev.bitsbots.tldh.analysis.WordRange
import dev.bitsbots.tldh.audio.AudioFormat
import dev.bitsbots.tldh.audio.AudioMetadata
import dev.bitsbots.tldh.audio.AudioValidation
import dev.bitsbots.tldh.transcription.SpeechGap
import dev.bitsbots.tldh.transcription.TimeSpan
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

/** Where the check of a result from "Schnell" with "Genau" stands. */
enum class CheckStatus(val wire: String) {
    /** To be done, or running: a restart goes on with it. */
    OPEN("open"),

    /** It does not go on by itself, see [CheckStop]. */
    STOPPED("stopped"),
    DONE("done")
}

/** Why a check did not run to its end. The result from "Schnell" stays as it is. */
enum class CheckStop(val wire: String) {
    MEMORY("memory"),
    POWER_SAVE("powerSave"),
    HEAT("heat"),

    /** The app ended twice while it ran. */
    INTERRUPTED("interrupted"),
    CANCELLED("cancelled"),
    DAMAGED("damaged"),
    FAILED("failed")
}

/** What a second recognition made of the same recording. The fields mean the same as in [JobRecord]. */
data class CheckResult(
    val transcript: String?,
    val words: List<TranscriptWord>,
    val gaps: List<SpeechGap> = emptyList(),
    val possibleGaps: List<SpeechGap> = emptyList(),
    val performance: List<String> = emptyList(),
    val modelId: String,
    val modelName: String,
    val elapsedMs: Long
)

data class CheckRecord(
    val status: CheckStatus,
    /** Runs started for the check. Counted before each run, like [JobRecord.attempts]. */
    val attempts: Int = 0,
    val stop: CheckStop? = null,
    /** Set exactly if [status] is DONE. */
    val result: CheckResult? = null
)

/** One voice note in progress or done. Stored as state.json inside its job folder. */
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
    /** What the user said about places of the texts. [words] and those of [check] stay as they were recognized. */
    val corrections: List<Correction> = emptyList(),
    /** The second pass with "Genau" over a result from "Schnell". Null if nobody asked for one; also in older files. */
    val check: CheckRecord? = null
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
        put("words", encodeWords(record.words))
        put("gaps", encodeGaps(record.gaps))
        put("possibleGaps", encodeGaps(record.possibleGaps))
        put("performance", JSONArray(record.performance))
        put("modelId", record.modelId ?: JSONObject.NULL)
        put("modelName", record.modelName ?: JSONObject.NULL)
        put("elapsedMs", record.elapsedMs ?: JSONObject.NULL)
        put("resultOpens", record.resultOpens)
        put("corrections", JSONArray().also { array -> record.corrections.forEach { array.put(CorrectionCodec.encode(it)) } })
        record.check?.let { put("check", encodeCheck(it)) }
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
        val words = decodeWords(json.getJSONArray("words"))
        // The result from "Schnell" is worth showing even if the check is not readable; it can be done again.
        val check = json.optJSONObject("check")?.let { runCatching { decodeCheck(it) }.getOrNull() }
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
            words = words,
            gaps = decodeGaps(json, "gaps"),
            possibleGaps = decodeGaps(json, "possibleGaps"),
            performance = json.getJSONArray("performance").let { array -> List(array.length()) { array.getString(it) } },
            modelId = json.optStringOrNull("modelId"),
            modelName = json.optStringOrNull("modelName"),
            elapsedMs = json.optLongOrNull("elapsedMs"),
            resultOpens = resultOpens,
            corrections = decodeCorrections(json.optJSONArray("corrections"), words.size, check?.result?.words?.size ?: -1),
            check = check
        )
    }

    /**
     * In files from before there were any, [array] is null. A correction that cannot be read costs neither the others nor
     * the text. One whose words are gone (the check was not readable) is kept; the user is asked where it belongs.
     */
    private fun decodeCorrections(array: JSONArray?, quickWords: Int, accurateWords: Int): List<Correction> =
        (0 until (array?.length() ?: 0)).mapNotNull { runCatching { CorrectionCodec.decode(array!!.getJSONObject(it)) }.getOrNull() }.map { correction ->
            correction.copy(quick = correction.quick?.takeIf { it.to <= quickWords }, accurate = correction.accurate?.takeIf { it.to <= accurateWords })
        }

    private fun encodeCheck(check: CheckRecord) = JSONObject().apply {
        put("status", check.status.wire)
        put("attempts", check.attempts)
        put("stop", check.stop?.wire ?: JSONObject.NULL)
        check.result?.let { result ->
            put("result", JSONObject().apply {
                put("transcript", result.transcript ?: JSONObject.NULL)
                put("words", encodeWords(result.words))
                put("gaps", encodeGaps(result.gaps))
                put("possibleGaps", encodeGaps(result.possibleGaps))
                put("performance", JSONArray(result.performance))
                put("modelId", result.modelId)
                put("modelName", result.modelName)
                put("elapsedMs", result.elapsedMs)
            })
        }
    }

    private fun decodeCheck(json: JSONObject): CheckRecord {
        val status = CheckStatus.entries.first { it.wire == json.getString("status") }
        return CheckRecord(
            status = status,
            attempts = json.getInt("attempts").also { require(it >= 0) },
            stop = json.optStringOrNull("stop")?.let { wire -> CheckStop.entries.first { it.wire == wire } },
            result = if (status != CheckStatus.DONE) null else json.getJSONObject("result").let { result ->
                CheckResult(
                    transcript = result.optStringOrNull("transcript"),
                    words = decodeWords(result.getJSONArray("words")),
                    gaps = decodeGaps(result, "gaps"),
                    possibleGaps = decodeGaps(result, "possibleGaps"),
                    performance = result.getJSONArray("performance").let { array -> List(array.length()) { array.getString(it) } },
                    modelId = result.getString("modelId"),
                    modelName = result.getString("modelName"),
                    elapsedMs = result.getLong("elapsedMs")
                )
            }
        )
    }

    private fun encodeWords(words: List<TranscriptWord>) = JSONArray().also { array ->
        words.forEach { word ->
            array.put(JSONObject().apply {
                put("t", word.text)
                put("s", word.startMs ?: JSONObject.NULL)
                put("e", word.endMs ?: JSONObject.NULL)
                put("p", word.probability.toDouble())
            })
        }
    }

    private fun decodeWords(array: JSONArray) = List(array.length()) { index -> decodeWord(array.getJSONObject(index)) }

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

internal object CorrectionCodec {
    fun encode(correction: Correction): JSONObject = JSONObject().apply {
        correction.quick?.let { put("quick", encodeRange(it)) }
        correction.accurate?.let { put("accurate", encodeRange(it)) }
        put("text", correction.text)
        put("time", encodeSpan(correction.span))
        if (correction.confirmed) put("confirmed", true)
        if (correction.declined) put("declined", true)
    }

    fun decode(json: JSONObject) = Correction(
        quick = json.optJSONArray("quick")?.let(::decodeRange),
        accurate = json.optJSONArray("accurate")?.let(::decodeRange),
        text = Correction.clean(json.getString("text")),
        span = decodeSpan(json.optJSONArray("time")),
        confirmed = json.optBoolean("confirmed"),
        declined = json.optBoolean("declined")
    )

    fun encodeRange(range: WordRange): JSONArray = JSONArray().put(range.from).put(range.to)

    fun decodeRange(array: JSONArray): WordRange = WordRange(array.getInt(0), array.getInt(1)).also { require(it.from in 0..it.to) }

    fun encodeSpan(span: TimeSpan?): Any = span?.let { JSONArray().put(it.startMs).put(it.endMs) } ?: JSONObject.NULL

    fun decodeSpan(array: JSONArray?): TimeSpan? = array?.let { TimeSpan(it.getLong(0), it.getLong(1)) }?.also { require(it.startMs <= it.endMs) }
}
