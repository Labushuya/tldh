package dev.bitsbots.tldh.analysis

import dev.bitsbots.tldh.transcription.SpeechGap
import dev.bitsbots.tldh.transcription.TimeSpan
import dev.bitsbots.tldh.transcription.TranscriptWord
import dev.bitsbots.tldh.transcription.wordsBefore

/**
 * What the user said about one place of the recording: what is really said there, or that the text is right. It is a
 * layer of its own; the recognized words never change. It belongs to the recording and not to one of its texts, so it
 * counts in both. Where it is in the text it was not made in, [CorrectedText] finds out, or asks.
 */
data class Correction(
    /** Its words in the first text; empty between two words. Null if it was made in the other text and the user has not placed it here. */
    val quick: WordRange?,
    /** The same for the text of "Genau". */
    val accurate: WordRange?,
    /** What is said there. Empty: nothing. */
    val text: String,
    /** When it is said, with the speech without words that belongs to it. */
    val span: TimeSpan?,
    /** "Stimmt so": [text] is what was recognized. */
    val confirmed: Boolean = false,
    /** The user does not want it in the text it has no certain place in. */
    val declined: Boolean = false
) {
    fun placeIn(version: TextVersion): WordRange? = if (version == TextVersion.QUICK) quick else accurate

    fun at(version: TextVersion, range: WordRange): Correction = if (version == TextVersion.QUICK) copy(quick = range) else copy(accurate = range)

    companion object {
        /** Longer than what anybody says in one place; keeps the stored state small. */
        const val MAX_CHARS = 1_000

        /** One line with single spaces. */
        fun clean(text: String): String = text.split(whitespace).filter { it.isNotEmpty() }.joinToString(" ").take(MAX_CHARS).trim()

        private val whitespace = Regex("""\s+""")
    }
}

/** A place of a text: words as they were recognized, and by its time also what lies between and next to them. */
data class TextPlace(val range: WordRange, val span: TimeSpan?) {
    /** Whether something said before word [position] belongs to it. At the edges only the time can tell. */
    fun covers(position: Int, time: TimeSpan?): Boolean = when {
        position > range.from && position < range.to -> true
        position != range.from && position != range.to -> false
        span == null || time == null -> range.isEmpty && span == time
        else -> minOf(span.endMs, time.endMs) - maxOf(span.startMs, time.startMs) >= (time.durationMs + 1) / 2
    }

    fun covers(other: TextPlace): Boolean =
        if (other.range.isEmpty) covers(other.range.from, other.span) else other.range.from < range.to && other.range.to > range.from
}

/** Where words are missing ([clear]) or may be missing. */
class Opening(
    /** In front of this word. */
    val position: Int,
    val span: TimeSpan?,
    val clear: Boolean,
    /** Speech without words, if that is the reason. */
    val gap: SpeechGap? = null,
    /** What only the other text has here, if that is the reason. */
    val difference: Difference? = null
)

/** The smallest part of a text that can be picked: a word, a place without words, or what the user has said about one. */
class TextUnit(
    /** As recognized; empty for what lies between two words. */
    val range: WordRange,
    val span: TimeSpan?,
    /** In [CorrectedText.words]; empty if nothing is shown. */
    val shown: WordRange,
    val correction: Correction? = null,
    /** The user wants something else here than what was recognized; false where they only said that it is right. */
    val changed: Boolean = false,
    val opening: Opening? = null
) {
    val place: TextPlace get() = TextPlace(range, span)

    /** Something a selection can grow by. Small marks and words the user has taken out go along with what is next to them. */
    val isStep: Boolean get() = !shown.isEmpty || opening?.clear == true
}

/** A correction from the other text that has no certain place in this one. [place] is where it may belong. */
class CorrectionQuestion(val correction: Correction, val place: TextPlace)

/** The other text of the same recording, as it was recognized. */
class OtherText(val words: List<TranscriptWord>, val links: TextLinks, val onlyThere: List<Difference> = emptyList())

/**
 * One text of a voice note with what the user said laid over it. [words] are what is shown, copied and summed up;
 * [recognized] stays as it was. Everything takes one pass over the words, so it is quick also for long notes.
 */
class CorrectedText private constructor(
    val version: TextVersion,
    val recognized: List<TranscriptWord>,
    /** In the order of the recording. */
    val units: List<TextUnit>,
    val words: List<TranscriptWord>,
    /** What is left of the places without words. */
    val gaps: List<SpeechGap>,
    val possibleGaps: List<SpeechGap>,
    val questions: List<CorrectionQuestion>
) {
    private val unitOfWord = IntArray(recognized.size).also { array -> units.forEachIndexed { u, unit -> for (i in unit.range.from until unit.range.to) array[i] = u } }
    private val unitOfShown = IntArray(words.size).also { array -> units.forEachIndexed { u, unit -> for (i in unit.shown.from until unit.shown.to) array[i] = u } }

    /** How many places the user has corrected or confirmed in this text. */
    val checkedByUser: Int = units.count { it.correction != null }

    /** What a word as it was recognized has become. */
    fun unitOf(word: Int): TextUnit = units[unitOfWord[word]]

    fun unitAt(shownWord: Int): TextUnit = units[unitOfShown[shownWord]]

    /** The place of these shown words, with all of what was corrected in one go. */
    fun placeOf(shown: WordRange): TextPlace = placeOf(unitOfShown[shown.from]..unitOfShown[shown.to - 1])

    private fun placeOf(range: IntRange): TextPlace {
        val spans = range.mapNotNull { units[it].span }
        return TextPlace(
            WordRange(units[range.first].range.from, units[range.last].range.to),
            if (spans.isEmpty()) null else TimeSpan(spans.minOf { it.startMs }, spans.maxOf { it.endMs })
        )
    }

    /** Looks only at the place and what is next to it: this is asked while drawing, too. */
    private fun indicesIn(place: TextPlace): IntRange? {
        val (from, to) = place.range
        if (from < 0 || to < from || to > recognized.size) return null
        val near = (if (from > 0) unitOfWord[from - 1] else 0)..(if (to < recognized.size) unitOfWord[to] else units.lastIndex)
        val first = near.firstOrNull { place.covers(units[it].place) } ?: return null
        return first..near.last { place.covers(units[it].place) }
    }

    /** What is at [place]; empty if there is no such place in this text. */
    fun unitsIn(place: TextPlace): List<TextUnit> = indicesIn(place)?.let { units.subList(it.first, it.last + 1) }.orEmpty()

    fun wordsIn(place: TextPlace): List<TranscriptWord> = unitsIn(place).flatMap { it.shown.of(words) }

    /** With one word more [before] or after it. Null at the end of the text. */
    fun wider(place: TextPlace, before: Boolean): TextPlace? {
        val now = indicesIn(place) ?: return null
        val next = if (before) (now.first - 1 downTo 0).firstOrNull { units[it].isStep } else (now.last + 1..units.lastIndex).firstOrNull { units[it].isStep }
        return next?.let { placeOf(if (before) it..now.last else now.first..it) }
    }

    /** With one word less [before] or after it. Null if nothing would be left. */
    fun narrower(place: TextPlace, before: Boolean): TextPlace? {
        val now = indicesIn(place) ?: return null
        val cut = (if (before) now.firstOrNull { units[it].isStep } else now.lastOrNull { units[it].isStep }) ?: return null
        val rest = if (before) cut + 1..now.last else now.first until cut
        if (rest.isEmpty()) return null
        val edge = (if (before) rest.firstOrNull { units[it].isStep } else rest.lastOrNull { units[it].isStep }) ?: return placeOf(rest)
        return placeOf(if (before) edge..rest.last else rest.first..edge)
    }

    /** [corrections] after the user has said that [text] is what is said at [place]. What they said there before is replaced. */
    fun correct(corrections: List<Correction>, place: TextPlace, text: String): List<Correction> {
        val units = unitsIn(place)
        val said = Correction.clean(text)
        val confirmed = said == textOf(place.range.of(recognized))
        // The same place once more: it keeps where it is in the other text.
        val before = units.singleOrNull()?.correction
        val correction = before?.copy(text = said, confirmed = confirmed, declined = false)
            ?: Correction(quick = null, accurate = null, text = said, span = place.span, confirmed = confirmed)
        return without(corrections, place) + correction.at(version, place.range)
    }

    /** "Stimmt so" */
    fun confirm(corrections: List<Correction>, place: TextPlace): List<Correction> = correct(corrections, place, textOf(place.range.of(recognized)))

    /** The answer to "Deine Korrektur: …, übernehmen?". A correction that belongs nowhere else is gone with a no. */
    fun answer(corrections: List<Correction>, question: CorrectionQuestion, accept: Boolean): List<Correction> {
        val correction = question.correction
        return when {
            accept -> without(corrections - correction, question.place) + correction.at(version, question.place.range)
            correction.placeIn(version.other) == null -> corrections - correction
            else -> corrections.map { if (it == correction) it.copy(declined = true) else it }
        }
    }

    private fun without(corrections: List<Correction>, place: TextPlace): List<Correction> {
        val replaced = unitsIn(place).mapNotNull { it.correction }.toSet()
        return corrections.filterNot { it in replaced || it.placeIn(version)?.let { range -> place.covers(TextPlace(range, it.span)) } == true }
    }

    companion object {
        fun of(
            words: List<TranscriptWord>,
            gaps: List<SpeechGap> = emptyList(),
            possibleGaps: List<SpeechGap> = emptyList(),
            corrections: List<Correction> = emptyList(),
            version: TextVersion = TextVersion.QUICK,
            other: OtherText? = null
        ): CorrectedText {
            val placed = Placed(words.size)
            val questions = ArrayList<CorrectionQuestion>()
            // They never overlap unless a file says so; then the last word counts.
            corrections.asReversed().forEach { correction ->
                correction.placeIn(version)?.takeIf { it.from in 0..it.to && it.to <= words.size }?.let { placed.add(correction, it) }
            }
            corrections.filter { it.placeIn(version) == null && !it.declined }.forEach { correction ->
                val (range, certain) = carry(correction, words, version, other) ?: return@forEach
                if (certain && placed.add(correction, range)) return@forEach
                // The user has said the same here already.
                if (placed.at(TextPlace(range, correction.span)).none { SpokenForm.same(it.correction.text, correction.text) }) {
                    questions += CorrectionQuestion(correction, TextPlace(range, correction.span))
                }
            }

            val openings = gaps.map { Opening(it.wordsBefore(words), it, clear = true, gap = it) } +
                possibleGaps.map { Opening(it.wordsBefore(words), it, clear = false, gap = it) } +
                other?.onlyThere.orEmpty().map { difference ->
                    val there = if (version == TextVersion.ACCURATE) difference.quick else difference.accurate
                    val here = if (version == TextVersion.ACCURATE) difference.accurate else difference.quick
                    Opening(here.from, spanOf(there.of(other!!.words)), clear = false, difference = difference)
                }
            val left = openings.filterNot { placed.settles(it) }
            return build(version, words, placed, left, questions.sortedBy { it.place.range.from })
        }

        /**
         * Where [correction], made in the other text, belongs here, and whether that is certain. Null if it says
         * nothing about this text. Never guesses: what could be meant in another way is asked.
         */
        private fun carry(correction: Correction, words: List<TranscriptWord>, version: TextVersion, other: OtherText?): Pair<WordRange, Boolean>? {
            val home = correction.placeIn(version.other)?.takeIf { it.from >= 0 && it.to <= (other?.words?.size ?: -1) }
            if (home == null || other == null) return byTime(correction.span, words) to false
            val there = other.links.counterpart(version.other, home)
            val range = there.range
            val before = textOf(home.of(other.words))
            val here = textOf(range.of(words))
            return range to when {
                there.whole && SpokenForm.same(correction.text, here) -> true
                // "Nothing is missing" says nothing about the words another recognition has heard there.
                correction.confirmed && correction.text.isEmpty() -> return null
                // "Stimmt so" was said about other words than these.
                !there.certain || correction.confirmed -> false
                correction.text.isEmpty() -> SpokenForm.isEmpty(here) || SpokenForm.same(before, here)
                // Filled in where nothing was understood: here are words already, perhaps more of them.
                else -> SpokenForm.isEmpty(here) || !SpokenForm.isEmpty(before)
            }
        }

        private fun byTime(span: TimeSpan?, words: List<TranscriptWord>): WordRange {
            if (span == null) return WordRange(words.size, words.size)
            val from = words.indexOfFirst { (it.endMs ?: it.startMs ?: -1L) > span.startMs }.let { if (it < 0) words.size else it }
            val to = words.indexOfFirst { (it.startMs ?: -1L) >= span.endMs }.let { if (it < 0) words.size else it }
            return WordRange(from, maxOf(from, to))
        }

        private class Item(val range: WordRange, val span: TimeSpan?, val correction: Correction?, val opening: Opening?)

        private fun build(version: TextVersion, words: List<TranscriptWord>, placed: Placed, openings: List<Opening>, questions: List<CorrectionQuestion>): CorrectedText {
            val openingsAt = openings.groupBy { it.position }
            val items = ArrayList<Item>(words.size + openings.size)
            var word = 0
            while (word <= words.size) {
                items += (
                    placed.before(word).map { Item(it.place.range, it.place.span, it.correction, null) } +
                        openingsAt[word].orEmpty().map { Item(WordRange(word, word), it.span, null, it) }
                    ).sortedBy { it.span?.startMs ?: 0L }
                if (word == words.size) break
                val correction = placed.startingAt(word)
                if (correction == null) {
                    items += Item(WordRange(word, word + 1), spanOf(words.subList(word, word + 1)), null, null)
                    word++
                } else {
                    items += Item(correction.place.range, correction.place.span, correction.correction, null)
                    word = correction.place.range.to
                }
            }

            val shown = ArrayList<TranscriptWord>(words.size)
            val units = ArrayList<TextUnit>(items.size)
            items.forEachIndexed { index, item ->
                val from = shown.size
                val span = clip(item, items.getOrNull(index - 1), items.getOrNull(index + 1), units.lastOrNull()?.span, words)
                val recognized = item.range.of(words)
                val changed = item.correction?.run { !confirmed || !SpokenForm.same(text, textOf(recognized)) } == true
                when {
                    item.correction == null -> shown += recognized
                    changed -> shown += spread(item.correction.text, span)
                    else -> recognized.mapTo(shown) { it.copy(probability = 1f) }
                }
                units += TextUnit(item.range, span, WordRange(from, shown.size), item.correction, changed, item.opening)
            }
            return CorrectedText(
                version = version,
                recognized = words,
                units = units,
                words = shown,
                gaps = openings.filter { it.clear }.mapNotNull { it.gap },
                possibleGaps = openings.filter { !it.clear }.mapNotNull { it.gap },
                questions = questions
            )
        }

        /**
         * The time of [item] without that of its neighbours. Recognizers stretch a word over the pause after it, also if
         * somebody speaks there. And both recognitions time words a little differently, but times must never go back.
         */
        private fun clip(item: Item, before: Item?, after: Item?, previous: TimeSpan?, words: List<TranscriptWord>): TimeSpan? {
            val span = item.span ?: return null
            if (item.opening != null) return TimeSpan(span.startMs, maxOf(span.endMs, span.startMs + 1))
            val earliest = maxOf(
                if (item.correction != null) previous?.startMs ?: 0L else 0L,
                if (before?.range?.isEmpty == true && !item.range.isEmpty) before.span?.endMs ?: 0L else 0L
            )
            val latest = after?.takeIf { item.correction != null || it.range.isEmpty }?.span?.startMs ?: Long.MAX_VALUE
            fun inside(time: TimeSpan) = TimeSpan(maxOf(time.startMs, earliest), minOf(time.endMs, latest)).takeIf { it.durationMs >= 0 }
            return inside(span) ?: spanOf(item.range.of(words))?.let(::inside) ?: TimeSpan(earliest, earliest)
        }

        /** The words of a correction share the time of what they replace, longer ones more of it. */
        private fun spread(text: String, span: TimeSpan?): List<TranscriptWord> {
            val parts = text.split(' ').filter { it.isNotEmpty() }
            if (span == null) return parts.map { TranscriptWord(it, null, null, 1f) }
            val letters = parts.sumOf { it.length }
            var done = 0
            return parts.map { part ->
                val start = span.startMs + span.durationMs * done / letters
                done += part.length
                TranscriptWord(part, start, span.startMs + span.durationMs * done / letters, 1f)
            }
        }

        private fun spanOf(words: List<TranscriptWord>): TimeSpan? {
            val start = words.mapNotNull { it.startMs }.minOrNull() ?: return null
            return TimeSpan(start, maxOf(start, words.mapNotNull { it.endMs }.maxOrNull() ?: start))
        }

        private fun textOf(words: List<TranscriptWord>): String = words.joinToString(" ") { it.text }
    }

    private class PlacedCorrection(val correction: Correction, val place: TextPlace)

    /** Which words are taken by a correction already. */
    private class Placed(words: Int) {
        private val byWord = arrayOfNulls<PlacedCorrection>(words)
        private val between = HashMap<Int, MutableList<PlacedCorrection>>()

        fun startingAt(word: Int): PlacedCorrection? = byWord[word]
        fun before(word: Int): List<PlacedCorrection> = between[word].orEmpty()

        /** What of [place] is taken. */
        fun at(place: TextPlace): List<PlacedCorrection> {
            val range = place.range
            val next = (range.from - 1..range.to).mapNotNull { byWord.getOrNull(it) } + (range.from..range.to).flatMap { before(it) }
            return next.distinct().filter { it.place.covers(place) || place.covers(it.place) }
        }

        fun add(correction: Correction, range: WordRange): Boolean {
            val new = PlacedCorrection(correction, TextPlace(range, correction.span))
            if (at(new.place).isNotEmpty()) return false
            if (range.isEmpty) between.getOrPut(range.from) { ArrayList() } += new
            for (i in range.from until range.to) byWord[i] = new
            return true
        }

        /** A place where only a word or two may be missing is settled by anything the user has put there. */
        fun settles(opening: Opening): Boolean {
            val place = TextPlace(WordRange(opening.position, opening.position), opening.span)
            return at(place).any { it.place.covers(place) } || (!opening.clear && before(opening.position).isNotEmpty())
        }
    }
}
