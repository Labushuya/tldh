package dev.bitsbots.tldhbench.compare

import java.util.Locale

/** A place where the two engines heard something different. Either side can be empty (word left out). */
data class Difference(
    val left: List<CompareWord>,
    val right: List<CompareWord>,
    /** The agreed words around it, so the place can be recognized while listening. */
    val before: String,
    val after: String,
    val startMs: Long,
    val endMs: Long
)

data class DiffResult(val differences: List<Difference>, val agreedWords: Int, val leftWords: Int, val rightWords: Int) {
    /** Share of the longer transcript's words both engines agree on. */
    val agreement: Double get() = maxOf(leftWords, rightWords).let { if (it == 0) 1.0 else agreedWords.toDouble() / it }
}

/**
 * Aligns two transcripts word by word. Case and punctuation don't count, nor do spellings that only look
 * different: "15 Uhr 30" and "15:30 Uhr", "zehn" and "10", "dass" and "daß".
 */
object TranscriptDiff {
    private const val CONTEXT_WORDS = 4
    private const val PAD_MS = 600L

    private val numberWords = mapOf(
        "null" to "0", "eins" to "1", "zwei" to "2", "drei" to "3", "vier" to "4", "fünf" to "5", "sechs" to "6",
        "sieben" to "7", "acht" to "8", "neun" to "9", "zehn" to "10", "elf" to "11", "zwölf" to "12",
        "zwanzig" to "20", "dreißig" to "30", "fünfzig" to "50", "hundert" to "100",
        "one" to "1", "two" to "2", "three" to "3", "four" to "4", "five" to "5", "six" to "6", "seven" to "7",
        "eight" to "8", "nine" to "9", "ten" to "10", "eleven" to "11", "twelve" to "12", "twenty" to "20",
        "thirty" to "30", "fifty" to "50"
    )

    fun key(word: String): String {
        val plain = word.lowercase(Locale.GERMAN).replace('ß', 's').filter(Char::isLetterOrDigit)
        val single = numberWords.entries.firstOrNull { it.key.replace('ß', 's') == plain }?.value ?: plain
        val time = Regex("^(\\d+)uhr(\\d*)$").find(single)?.takeIf { word.any(Char::isWhitespace) }?.let { it.groupValues[1] + it.groupValues[2] }
        return (time ?: single).replace("ss", "s")
    }

    fun compare(left: List<CompareWord>, right: List<CompareWord>): DiffResult {
        val a = joinTimes(left.filter { key(it.text).isNotEmpty() })
        val b = joinTimes(right.filter { key(it.text).isNotEmpty() })
        val pairs = align(a.map { key(it.text) }, b.map { key(it.text) })
        val differences = mutableListOf<Difference>()
        var i = 0
        var j = 0
        for ((nextA, nextB) in pairs + (a.size to b.size)) {
            if (nextA > i || nextB > j) {
                val onlyA = a.subList(i, nextA)
                val onlyB = b.subList(j, nextB)
                if (!sameWhenJoined(onlyA, onlyB)) differences += difference(a, onlyA, onlyB, i, nextA)
            }
            i = nextA + 1
            j = nextB + 1
        }
        return DiffResult(differences, pairs.size, a.size, b.size)
    }

    /** "Vereins Fest" and "Vereinsfest". */
    private fun sameWhenJoined(a: List<CompareWord>, b: List<CompareWord>): Boolean =
        a.isNotEmpty() && b.isNotEmpty() && a.joinToString("") { key(it.text) } == b.joinToString("") { key(it.text) }

    /** Makes one word of "15 Uhr 30" and of "15:30 Uhr", so both ways to write a time line up. */
    private fun joinTimes(words: List<CompareWord>): List<CompareWord> {
        val joined = mutableListOf<CompareWord>()
        var i = 0
        while (i < words.size) {
            val hour = key(words[i].text)
            val isTime = hour.all(Char::isDigit) && i + 1 < words.size && key(words[i + 1].text) == "uhr"
            val minutes = if (isTime && hour.length <= 2) words.getOrNull(i + 2)?.let { key(it.text) }?.takeIf { it.length == 2 && it.all(Char::isDigit) } else null
            val count = if (minutes != null) 3 else if (isTime && hour.length in 3..4) 2 else 1
            val parts = words.subList(i, i + count)
            joined += if (count == 1) parts.single() else CompareWord(
                text = parts.joinToString(" ") { it.text },
                startMs = parts.first().startMs,
                endMs = parts.last().endMs,
                probability = parts.mapNotNull { it.probability }.minOrNull()
            )
            i += count
        }
        return joined
    }

    private fun difference(a: List<CompareWord>, onlyA: List<CompareWord>, onlyB: List<CompareWord>, from: Int, to: Int): Difference {
        val heard = onlyA + onlyB
        return Difference(
            left = onlyA,
            right = onlyB,
            before = a.subList(maxOf(0, from - CONTEXT_WORDS), from).joinToString(" ") { it.text },
            after = a.subList(to, minOf(a.size, to + CONTEXT_WORDS)).joinToString(" ") { it.text },
            startMs = maxOf(0L, heard.minOf { it.startMs } - PAD_MS),
            endMs = heard.maxOf { it.endMs } + PAD_MS
        )
    }

    /** Index pairs of the longest common subsequence. */
    private fun align(a: List<String>, b: List<String>): List<Pair<Int, Int>> {
        val length = Array(a.size + 1) { IntArray(b.size + 1) }
        for (i in a.indices.reversed()) {
            for (j in b.indices.reversed()) {
                length[i][j] = if (a[i] == b[j]) length[i + 1][j + 1] + 1 else maxOf(length[i + 1][j], length[i][j + 1])
            }
        }
        val pairs = mutableListOf<Pair<Int, Int>>()
        var i = 0
        var j = 0
        while (i < a.size && j < b.size) {
            when {
                a[i] == b[j] -> pairs += (i++ to j++)
                length[i + 1][j] >= length[i][j + 1] -> i++
                else -> j++
            }
        }
        return pairs
    }
}
