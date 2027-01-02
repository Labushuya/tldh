package dev.bitsbots.tldh.analysis

import dev.bitsbots.tldh.transcription.ConfidenceLevel
import dev.bitsbots.tldh.transcription.SpeechGap
import dev.bitsbots.tldh.transcription.TimeSpan
import dev.bitsbots.tldh.transcription.TranscriptWord
import kotlin.math.abs

/** Words [from] until before [to] of a transcript. An empty range still says where the words would stand. */
data class WordRange(val from: Int, val to: Int) {
    val isEmpty: Boolean get() = to <= from
    val size: Int get() = (to - from).coerceAtLeast(0)
    operator fun contains(index: Int): Boolean = index in from until to
    fun of(words: List<TranscriptWord>): List<TranscriptWord> = words.subList(from, to)
}

/**
 * A place where the two recognitions understood different words. Both sides are kept as ranges of words, so that
 * either one can be shown, played, and later be taken over or corrected.
 */
data class Difference(
    /** In the text of "Schnell"; empty if it has nothing there. */
    val quick: WordRange,
    /** In the text of "Genau"; empty if it has nothing there. */
    val accurate: WordRange,
    /** About a number, a time, an amount or a negation. */
    val critical: Boolean
) {
    /** From the first to the last moment either of them heard something here. Null without word times. */
    fun span(quickWords: List<TranscriptWord>, accurateWords: List<TranscriptWord>): TimeSpan? {
        val words = quick.of(quickWords) + accurate.of(accurateWords)
        return TimeSpan(words.mapNotNull { it.startMs }.minOrNull() ?: return null, words.mapNotNull { it.endMs }.maxOrNull() ?: return null)
    }
}

/** A critical difference as the result lists it, with the sentence of the accurate text it belongs to. */
data class DifferenceFinding(val difference: Difference, val category: CriticalCategory, val sentence: String)

/** How strongly a word of the accurate text is marked. */
enum class WordMark {
    /** "Genau" was not sure, or "Schnell" understood something else. */
    SUBTLE,

    /** Both, or it is about a number, a time, an amount or a negation. */
    CLEAR
}

/**
 * What "Schnell" and "Genau" understood differently in the same recording. Spelling does not count, see
 * [SpokenForm]. The words are aligned by what they say and when they were said.
 */
class TextComparison private constructor(
    /** In the order of the recording. */
    val differences: List<Difference>,
    /** By word of the accurate text; words without a mark are left out. */
    val marks: Map<Int, WordMark>,
    /** Where a place of one text is in the other. Always counts the words as they were recognized. */
    val links: TextLinks
) {
    /** The difference a word of the accurate text belongs to. */
    fun at(accurateWord: Int): Difference? = differences.firstOrNull { accurateWord in it.accurate }

    /** What has to be checked by ear first, in the order of the recording. */
    fun critical(quick: List<TranscriptWord>, accurate: List<TranscriptWord>, gaps: List<SpeechGap>): List<DifferenceFinding> {
        val sentences = SentenceSplitter.split(accurate, gaps)
        return differences.filter { it.critical }.map { difference ->
            val categories = (difference.accurate.of(accurate) + difference.quick.of(quick)).mapNotNull { CriticalWordDetector.categoryOf(it.text) }
            DifferenceFinding(
                difference,
                listOf(CriticalCategory.VERNEINUNG, CriticalCategory.ZEIT).firstOrNull { it in categories } ?: CriticalCategory.ZAHL,
                // If the accurate text has nothing there, the sentence that goes on or ends there.
                sentences.firstOrNull { difference.accurate.from in it.firstWord..it.lastWord + (if (difference.accurate.isEmpty) 1 else 0) }?.text.orEmpty()
            )
        }
    }

    /**
     * The same after the user has said something about [text], the accurate one: what is settled is gone, and the rest
     * counts the words as they are shown now. A difference is settled if no word of it is left that only this text has.
     */
    fun openIn(text: CorrectedText, quick: List<TranscriptWord>): TextComparison {
        if (text.units.none { it.correction != null }) return this
        val settled = HashSet<Int>()
        val open = differences.mapNotNull { difference ->
            val range = difference.accurate
            if (range.isEmpty) {
                return@mapNotNull text.units.firstOrNull { it.opening?.difference === difference }?.let { difference.copy(accurate = WordRange(it.shown.from, it.shown.from)) }
            }
            val (untouched, corrected) = (range.from until range.to).partition { text.unitOf(it).correction == null }
            val said = if (corrected.isEmpty()) emptySet() else difference.quick.of(quick).map { Tokens.normalize(it.text) }.toSet()
            if (corrected.isNotEmpty() && untouched.all { Tokens.normalize(text.recognized[it].text) in said }) {
                settled += untouched
                null
            } else {
                difference.copy(accurate = WordRange(text.unitOf(range.from).shown.from, text.unitOf(range.to - 1).shown.to))
            }
        }
        val marks = marks.mapNotNull { (word, mark) ->
            val unit = text.unitOf(word)
            when {
                unit.correction != null -> null
                word !in settled -> unit.shown.from to mark
                text.recognized[word].confidence != ConfidenceLevel.SICHER -> unit.shown.from to WordMark.SUBTLE
                else -> null
            }
        }.toMap()
        return TextComparison(open, marks, links)
    }

    companion object {
        /** In a longer place only the words that matter themselves are marked clearly, not all of them. */
        private const val SHORT_PLACE_WORDS = 4

        fun of(quick: List<TranscriptWord>, accurate: List<TranscriptWord>): TextComparison {
            val quickTokens = SpokenForm.tokens(quick.map { it.text })
            val accurateTokens = SpokenForm.tokens(accurate.map { it.text })
            val quickMs = timesOf(quickTokens, quick)
            val accurateMs = timesOf(accurateTokens, accurate)
            val steps = WordAlignment.align(quickTokens, quickMs, accurateTokens, accurateMs)
            val differences = ArrayList<Difference>()
            val clear = HashSet<Int>()
            val links = ArrayList<TextLink>(steps.size)
            fun link(from: AlignmentStep, to: AlignmentStep, run: Int?) {
                links += TextLink(
                    rangeOf(quickTokens, from.quickFrom, to.quickTo, quick.size),
                    rangeOf(accurateTokens, from.accurateFrom, to.accurateTo, accurate.size),
                    quickTokens.subList(from.quickFrom, to.quickTo).joinToString("") { it.key },
                    accurateTokens.subList(from.accurateFrom, to.accurateTo).joinToString("") { it.key },
                    run
                )
            }
            var i = 0
            while (i < steps.size) {
                if (steps[i].same) {
                    link(steps[i], steps[i], run = null)
                    i++
                    continue
                }
                val start = i
                while (i < steps.size && !steps[i].same) i++
                val place = steps.subList(start, i)
                val a = quickTokens.subList(place.first().quickFrom, place.last().quickTo)
                val b = accurateTokens.subList(place.first().accurateFrom, place.last().accurateTo)
                // The same sounds, only divided into words in another way.
                if (a.joinToString("") { it.key } == b.joinToString("") { it.key } &&
                    abs(quickMs[place.first().quickFrom] - accurateMs[place.first().accurateFrom]) <= WordAlignment.MAX_SHIFT_MS
                ) {
                    link(place.first(), place.last(), run = null)
                    continue
                }
                place.forEach { link(it, it, run = start) }
                val critical = (a + b).any { it.critical }
                val difference = Difference(
                    rangeOf(quickTokens, place.first().quickFrom, place.last().quickTo, quick.size),
                    rangeOf(accurateTokens, place.first().accurateFrom, place.last().accurateTo, accurate.size),
                    critical
                )
                differences += difference
                if (critical) {
                    val range = difference.accurate
                    if (range.to - range.from <= SHORT_PLACE_WORDS) {
                        clear += range.from until range.to
                    } else {
                        place.filter { step -> step.criticalIn(quickTokens, accurateTokens) }.forEach { step ->
                            accurateTokens.subList(step.accurateFrom, step.accurateTo).forEach { clear += it.firstWord..it.lastWord }
                        }
                    }
                }
            }
            return TextComparison(differences, marks(accurate, accurateTokens, differences, clear), TextLinks(links, quick.map { it.text }, accurate.map { it.text }))
        }

        private fun marks(words: List<TranscriptWord>, tokens: List<SpokenToken>, differences: List<Difference>, clear: Set<Int>): Map<Int, WordMark> {
            val different = HashSet<Int>().apply { differences.forEach { addAll(it.accurate.from until it.accurate.to) } }
            // Sounds like "ähm" and lone punctuation say nothing that could be wrong.
            val spoken = HashSet<Int>().apply { tokens.forEach { addAll(it.firstWord..it.lastWord) } }
            return words.indices.filter { it in spoken }.mapNotNull { index ->
                val unsure = words[index].confidence != ConfidenceLevel.SICHER
                when {
                    index in clear || (unsure && index in different) -> index to WordMark.CLEAR
                    unsure || index in different -> index to WordMark.SUBTLE
                    else -> null
                }
            }.toMap()
        }

        /** The words of [from] until before [to]; if there are none, the place behind the word before them. */
        private fun rangeOf(tokens: List<SpokenToken>, from: Int, to: Int, words: Int): WordRange = if (from < to) {
            WordRange(tokens[from].firstWord, tokens[to - 1].lastWord + 1)
        } else {
            val place = tokens.getOrNull(from)?.firstWord ?: words
            WordRange(place, place)
        }

        private fun timesOf(tokens: List<SpokenToken>, words: List<TranscriptWord>): LongArray {
            // Without a time a word gets that of the one before it. Times never go back.
            var last = 0L
            return LongArray(tokens.size) { index ->
                last = maxOf(last, words[tokens[index].firstWord].startMs ?: last)
                last
            }
        }
    }
}

/** Tokens [quickFrom] until before [quickTo] stand for [accurateFrom] until before [accurateTo]. */
internal data class AlignmentStep(val same: Boolean, val quickFrom: Int, val quickTo: Int, val accurateFrom: Int, val accurateTo: Int) {
    fun criticalIn(quick: List<SpokenToken>, accurate: List<SpokenToken>): Boolean =
        (quickFrom until quickTo).any { quick[it].critical } || (accurateFrom until accurateTo).any { accurate[it].critical }
}

/**
 * Edit distance over words with two additions: words that are only written together or apart cost nothing, and only
 * words said at about the same time can stand for each other. The second keeps the matrix a narrow band, so a
 * recording of 15 minutes takes a fraction of a second.
 */
internal object WordAlignment {
    /** Two recognitions disagree about when a word was said by less than this. */
    const val MAX_SHIFT_MS = 3_000L

    /** How far apart the two texts may be at all while searching; more than [MAX_SHIFT_MS], so the way around is open. */
    private const val BAND_MS = 10_000L

    /** "aufjedenfall": so many words can be written as one. */
    private const val MAX_JOINED = 4

    private const val CHANGE = 100
    private const val UNREACHABLE = Int.MAX_VALUE / 2

    /** The closer in time, the better; only decides between ways that cost the same otherwise. */
    private const val MS_PER_POINT = 100L

    private const val SAME: Byte = 0
    private const val OTHER: Byte = 1
    private const val ONLY_QUICK: Byte = 2
    private const val ONLY_ACCURATE: Byte = 3

    /** Plus the number of words that are one word on the other side. */
    private const val QUICK_APART = 10
    private const val ACCURATE_APART = 20

    fun align(quick: List<SpokenToken>, quickMs: LongArray, accurate: List<SpokenToken>, accurateMs: LongArray): List<AlignmentStep> {
        val n = quick.size
        val m = accurate.size
        // Row i: i tokens of quick are used up. Its cells are the numbers of accurate tokens that can be used up by then.
        val first = IntArray(n + 1) { i -> if (i == 0) 0 else accurateMs.countBelow(quickMs[i - 1] - BAND_MS) }
        val last = IntArray(n + 1) { i -> if (i == n) m else accurateMs.countBelow(quickMs[i] + BAND_MS + 1) }
        val cost = Array(n + 1) { i -> IntArray(last[i] - first[i] + 1) { UNREACHABLE } }
        val way = Array(n + 1) { i -> ByteArray(last[i] - first[i] + 1) }
        val quickJoined = joined(quick)
        val accurateJoined = joined(accurate)

        fun costAt(i: Int, j: Int): Int = if (i < 0 || j < first[i] || j > last[i]) UNREACHABLE else cost[i][j - first[i]]

        for (i in 0..n) for (j in first[i]..last[i]) {
            var best = if (i == 0 && j == 0) 0 else UNREACHABLE
            var step = SAME
            fun consider(price: Int, kind: Byte) {
                if (price < best) {
                    best = price
                    step = kind
                }
            }
            if (i > 0 && j > 0) {
                val shift = abs(quickMs[i - 1] - accurateMs[j - 1])
                if (shift <= MAX_SHIFT_MS) {
                    val late = (shift / MS_PER_POINT).toInt()
                    val same = quick[i - 1].sameAs(accurate[j - 1])
                    consider(costAt(i - 1, j - 1) + late + (if (same) 0 else CHANGE), if (same) SAME else OTHER)
                    for (count in 2..MAX_JOINED) {
                        if (i >= count && quickJoined[count][i - 1] == accurate[j - 1].key) consider(costAt(i - count, j - 1) + late, (QUICK_APART + count).toByte())
                        if (j >= count && accurateJoined[count][j - 1] == quick[i - 1].key) consider(costAt(i - 1, j - count) + late, (ACCURATE_APART + count).toByte())
                    }
                }
            }
            if (i > 0) consider(costAt(i - 1, j) + CHANGE, ONLY_QUICK)
            if (j > first[i]) consider(costAt(i, j - 1) + CHANGE, ONLY_ACCURATE)
            cost[i][j - first[i]] = best
            way[i][j - first[i]] = step
        }

        val steps = ArrayList<AlignmentStep>(n + m)
        var i = n
        var j = m
        while (i > 0 || j > 0) {
            val kind = way[i][j - first[i]]
            val fromQuick = when {
                kind == ONLY_ACCURATE -> i
                kind in QUICK_APART + 2..QUICK_APART + MAX_JOINED -> i - (kind - QUICK_APART)
                else -> i - 1
            }
            val fromAccurate = when {
                kind == ONLY_QUICK -> j
                kind in ACCURATE_APART + 2..ACCURATE_APART + MAX_JOINED -> j - (kind - ACCURATE_APART)
                else -> j - 1
            }
            steps += AlignmentStep(kind != OTHER && kind != ONLY_QUICK && kind != ONLY_ACCURATE, fromQuick, i, fromAccurate, j)
            i = fromQuick
            j = fromAccurate
        }
        return steps.asReversed()
    }

    /** For each count the words that end at an index, written as one. */
    private fun joined(tokens: List<SpokenToken>): List<Array<String?>> = (0..MAX_JOINED).map { count ->
        Array(tokens.size) { end ->
            if (count < 2 || end + 1 < count) null else (end + 1 - count..end).joinToString("") { tokens[it].key }
        }
    }

    /** How many of these ascending times are below [limit]. */
    private fun LongArray.countBelow(limit: Long): Int {
        var low = 0
        var high = size
        while (low < high) {
            val middle = (low + high) / 2
            if (this[middle] < limit) low = middle + 1 else high = middle
        }
        return low
    }
}
