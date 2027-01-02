package dev.bitsbots.tldh.analysis

/** The two texts a voice note can have. With a single recognition there is only [QUICK], whichever one it was. */
enum class TextVersion {
    /** What was recognized first, normally by "Schnell". */
    QUICK,

    /** What "Genau" made of the same recording afterwards. */
    ACCURATE;

    val other: TextVersion get() = if (this == QUICK) ACCURATE else QUICK
}

/** Words of both texts that stand for each other. An empty side still says where the words would be. */
internal data class TextLink(
    val quick: WordRange,
    val accurate: WordRange,
    val quickKey: String,
    val accurateKey: String,
    /** The same number for neighbouring differences; null if both texts say the same here. */
    val run: Int?
) {
    fun side(version: TextVersion): WordRange = if (version == TextVersion.QUICK) quick else accurate
    fun key(version: TextVersion): String = if (version == TextVersion.QUICK) quickKey else accurateKey
}

/** Where a place of one text is in the other. */
data class Counterpart(
    val range: WordRange,
    /** The place is exactly this one. Otherwise it is only the best guess, and the user has to say so. */
    val certain: Boolean,
    /** [range] stands for the whole place and nothing but it, even if nobody can say which word belongs to which. */
    val whole: Boolean
)

/** Which words of the two texts stand for each other, to find a place of one text in the other. */
class TextLinks internal constructor(links: List<TextLink>, private val quick: List<String>, private val accurate: List<String>) {
    private val links = joinedByWord(links)
    private val runs: Map<Int, List<TextLink>> = this.links.filter { it.run != null }.groupBy { it.run!! }

    /**
     * Where the words [range] of the text [from] are in the other one. Certain only if there is no other way to read
     * the alignment: the words around it match, and no word is left over whose place could be another one.
     */
    fun counterpart(from: TextVersion, range: WordRange): Counterpart {
        val to = from.other
        // Also finds what only the other text has between the first and the last word of the place.
        val first = links.indexOfFirst { it.side(from).run { this.from < range.to && this.to > range.from } }
        val last = links.indexOfLast { it.side(from).run { this.from < range.to && this.to > range.from } }
        val covered = if (first < 0) emptyList() else links.subList(first, last + 1)
        if (covered.all { it.side(from).isEmpty }) return between(from, range)

        var start = covered.minOf { it.side(to).from }
        var end = covered.maxOf { it.side(to).to }
        var certain = true
        var whole = true
        val (head, tail) = covered.first { !it.side(from).isEmpty } to covered.last { !it.side(from).isEmpty }
        val cutBefore = range.from - head.side(from).from
        val cutAfter = tail.side(from).to - range.to
        if ((cutBefore > 0 && !head.canBeCut(from, range)) || (cutAfter > 0 && !tail.canBeCut(from, range))) {
            certain = false
            whole = false
        } else {
            start += cutBefore.coerceAtLeast(0)
            end -= cutAfter.coerceAtLeast(0)
        }
        covered.mapNotNull { it.run }.distinct().map { runs.getValue(it) }.forEach { run ->
            val here = run.sumOf { it.side(from).size }
            val there = run.sumOf { it.side(to).size }
            // As many steps on both sides: the order says which belongs to which. And where nothing is, there is one place only.
            if (run.inPairs || there == 0) return@forEach
            start = minOf(start, run.minOf { it.side(to).from })
            end = maxOf(end, run.maxOf { it.side(to).to })
            val complete = run.all { link -> link.side(from).run { isEmpty || (this.from >= range.from && this.to <= range.to) } }
            if (!complete) whole = false
            if (!complete || there > here) certain = false
        }
        // "ja ja" and "ja ja ja": nobody can say which one is the new one.
        if (head.run == null && repeats(head, links.getOrNull(links.indexOf(head) - 1), to)) certain = false
        if (tail.run == null && repeats(tail, links.getOrNull(links.indexOf(tail) + 1), to)) certain = false
        return Counterpart(WordRange(start, maxOf(start, end)), certain, whole)
    }

    /** A place without a word that counts: between two words, or only sounds like "ähm". */
    private fun between(from: TextVersion, range: WordRange): Counterpart {
        val to = from.other
        val before = links.indexOfLast { it.side(from).run { !isEmpty && this.to <= range.from } }
        val after = links.indexOfFirst { it.side(from).run { !isEmpty && this.from >= range.to } }.let { if (it < 0) links.size else it }
        val onlyThere = links.subList(before + 1, after)
        if (onlyThere.isNotEmpty()) {
            return Counterpart(WordRange(onlyThere.minOf { it.side(to).from }, onlyThere.maxOf { it.side(to).to }), certain = false, whole = true)
        }
        val previous = links.getOrNull(before)
        val next = links.getOrNull(after)
        val low = previous?.side(to)?.to ?: 0
        val high = next?.side(to)?.from ?: wordsOf(to).size
        val inTheMiddleOfARun = previous?.run != null && previous.run == next?.run && !runs.getValue(previous.run).inPairs
        val place = if (!range.isEmpty) {
            WordRange(minOf(low, high), high)
        } else {
            (if (next != null && next.side(from).from == range.from) high else low).let { WordRange(it, it) }
        }
        return Counterpart(place, certain = !inTheMiddleOfARun, whole = true)
    }

    private val List<TextLink>.inPairs: Boolean get() = none { it.quick.isEmpty || it.accurate.isEmpty }

    private fun wordsOf(version: TextVersion) = if (version == TextVersion.QUICK) quick else accurate

    /**
     * "15 Uhr" and "fünfzehn Uhr" are one step of two words each; the first belongs to the first. The same with "5 Uhr",
     * as long as the words outside of [range] are the same.
     */
    private fun TextLink.canBeCut(from: TextVersion, range: WordRange): Boolean {
        val (here, there) = side(from) to side(from.other)
        if (here.size != there.size) return false
        return run == null || (0 until here.size).filter { here.from + it !in range }.all {
            Tokens.normalize(wordsOf(from)[here.from + it]) == Tokens.normalize(wordsOf(from.other)[there.from + it])
        }
    }

    private fun repeats(link: TextLink, neighbour: TextLink?, to: TextVersion): Boolean =
        neighbour?.run != null && runs.getValue(neighbour.run).let { run -> !run.inPairs && run.any { !it.side(to).isEmpty && it.key(to) == link.key(to) } }

    private companion object {
        /** A word such as "und/oder" is spoken as more than one; its steps belong together. */
        fun joinedByWord(links: List<TextLink>): List<TextLink> {
            val result = ArrayList<TextLink>(links.size)
            links.forEach { link ->
                val last = result.lastOrNull()
                if (last != null && (link.quick.sharesWordWith(last.quick) || link.accurate.sharesWordWith(last.accurate))) {
                    result[result.lastIndex] = TextLink(
                        last.quick.with(link.quick),
                        last.accurate.with(link.accurate),
                        last.quickKey + link.quickKey,
                        last.accurateKey + link.accurateKey,
                        last.run ?: link.run
                    )
                } else {
                    result += link
                }
            }
            return result
        }

        private fun WordRange.sharesWordWith(before: WordRange) = !isEmpty && !before.isEmpty && from < before.to

        private fun WordRange.with(next: WordRange) = when {
            isEmpty -> next
            next.isEmpty -> this
            else -> WordRange(minOf(from, next.from), maxOf(to, next.to))
        }
    }
}
