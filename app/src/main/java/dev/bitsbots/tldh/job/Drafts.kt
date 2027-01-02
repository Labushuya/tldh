package dev.bitsbots.tldh.job

import dev.bitsbots.tldh.analysis.TextPlace
import dev.bitsbots.tldh.analysis.TextVersion
import org.json.JSONObject

/** The place somebody has open, and what they have typed for it so far; null while they only look at it. */
data class Draft(val place: TextPlace, val typed: String? = null)

/** One per text: switching to the other one and back loses nothing. */
data class Drafts(val quick: Draft? = null, val accurate: Draft? = null) {
    fun of(version: TextVersion): Draft? = if (version == TextVersion.QUICK) quick else accurate

    fun with(version: TextVersion, draft: Draft?): Drafts = if (version == TextVersion.QUICK) copy(quick = draft) else copy(accurate = draft)
}

/** Kept next to state.json in a small file of its own, because it changes with every letter. */
internal object DraftCodec {
    /** Null if there is nothing to keep. */
    fun encode(drafts: Drafts): String? = if (drafts == Drafts()) null else JSONObject().apply {
        TextVersion.entries.forEach { version -> drafts.of(version)?.let { put(version.name, encode(it)) } }
    }.toString()

    /** What is not readable is not there. Never throws. */
    fun decode(text: String): Drafts {
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return Drafts()
        return TextVersion.entries.fold(Drafts()) { drafts, version ->
            drafts.with(version, runCatching { json.optJSONObject(version.name)?.let(::decode) }.getOrNull())
        }
    }

    private fun encode(draft: Draft) = JSONObject()
        .put("words", CorrectionCodec.encodeRange(draft.place.range))
        .put("time", CorrectionCodec.encodeSpan(draft.place.span))
        .put("typed", draft.typed ?: JSONObject.NULL)

    private fun decode(json: JSONObject) = Draft(
        TextPlace(CorrectionCodec.decodeRange(json.getJSONArray("words")), CorrectionCodec.decodeSpan(json.optJSONArray("time"))),
        if (json.isNull("typed")) null else json.getString("typed")
    )
}
