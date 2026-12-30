package dev.bitsbots.tldhbench.compare

import org.json.JSONObject

/** Reads what tinyasr-cli prints: one JSON object per line, see native/tinyasr-cli/src/main.rs. */
object TinyAsrOutput {
    fun words(line: String): List<CompareWord> {
        val json = parse(line) ?: return emptyList()
        if (json.optString("type") != "words") return emptyList()
        val array = json.optJSONArray("words") ?: return emptyList()
        return (0 until array.length()).mapNotNull { i ->
            val item = array.optJSONObject(i) ?: return@mapNotNull null
            val text = item.optString("text", "").trim()
            if (text.isEmpty()) return@mapNotNull null
            CompareWord(
                text = text,
                startMs = Math.round(item.optDouble("start", 0.0) * 1000),
                endMs = Math.round(item.optDouble("end", 0.0) * 1000),
                probability = item.optDouble("p").takeUnless { it.isNaN() }?.toFloat()
            )
        }
    }

    /** Seconds of audio decoded so far, or null if the line carries no progress. */
    fun position(line: String): Double? = parse(line)?.optDouble("position")?.takeUnless { it.isNaN() }

    fun isDone(line: String): Boolean = parse(line)?.optString("type") == "done"

    private fun parse(line: String): JSONObject? =
        line.trim().takeIf { it.startsWith("{") }?.let { runCatching { JSONObject(it) }.getOrNull() }
}

/**
 * Reads whisper-cli's `--output-json-full` file. Sub-word tokens are joined into words exactly like in
 * tl;dh: a leading space opens a word, punctuation sticks to the word before, and the word is as sure
 * as its least sure token with a letter or digit.
 */
object WhisperJsonOutput {
    private val specialToken = Regex("""^\[_[A-Za-z0-9_]+]$|^<\|[^|]*\|>$""")

    private class Token(val text: String, val from: Long, val to: Long, val p: Float)

    fun words(json: String): List<CompareWord> {
        val segments = JSONObject(json).optJSONArray("transcription") ?: return emptyList()
        val words = mutableListOf<CompareWord>()
        for (i in 0 until segments.length()) {
            val tokens = segments.optJSONObject(i)?.optJSONArray("tokens") ?: continue
            var current = mutableListOf<Token>()
            for (j in 0 until tokens.length()) {
                val item = tokens.optJSONObject(j) ?: continue
                val text = item.optString("text", "")
                if (text.isBlank() || specialToken.matches(text.trim())) continue
                if (text.startsWith(" ") && current.isNotEmpty()) {
                    words += join(current)
                    current = mutableListOf()
                }
                val offsets = item.optJSONObject("offsets")
                current += Token(text, offsets?.optLong("from") ?: 0L, offsets?.optLong("to") ?: 0L, item.optDouble("p", 1.0).toFloat())
            }
            if (current.isNotEmpty()) words += join(current)
        }
        return words.filter { it.text.isNotBlank() }
    }

    private fun join(tokens: List<Token>) = CompareWord(
        text = tokens.joinToString("") { it.text }.trim(),
        startMs = tokens.first().from,
        endMs = tokens.last().to,
        probability = tokens.filter { token -> token.text.any(Char::isLetterOrDigit) }.minOfOrNull { it.p }
    )
}
