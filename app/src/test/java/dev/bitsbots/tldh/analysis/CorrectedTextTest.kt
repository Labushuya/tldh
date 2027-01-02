package dev.bitsbots.tldh.analysis

import dev.bitsbots.tldh.transcription.ConfidenceLevel
import dev.bitsbots.tldh.transcription.TimeSpan
import dev.bitsbots.tldh.transcription.TranscriptWord
import dev.bitsbots.tldh.transcription.wordsBefore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** What the user says about a text, as a layer over the recognized words. All examples are made up. */
class CorrectedTextTest {
    private fun words(text: String) = text.split(" ").filter { it.isNotEmpty() }.mapIndexed { i, word ->
        // "?" in front of a word: the recognition was not sure.
        TranscriptWord(word.removePrefix("?"), i * 1_000L, i * 1_000L + 800, if (word.startsWith("?")) 0.3f else 0.95f)
    }

    private fun CorrectedText.string() = words.joinToString(" ") { it.text }

    private fun CorrectedText.at(vararg words: String): TextPlace {
        val first = this.words.indexOfFirst { it.text == words.first() }
        assertEquals(words.toList(), this.words.subList(first, first + words.size).map { it.text })
        return placeOf(WordRange(first, first + words.size))
    }

    /** One text and what the user has said about it so far. */
    private inner class Editor(val words: List<TranscriptWord>, val gaps: List<TimeSpan> = emptyList(), val possible: List<TimeSpan> = emptyList()) {
        var corrections = emptyList<Correction>()
        val text get() = CorrectedText.of(words, gaps, possible, corrections)

        fun correct(place: TextPlace, said: String) = apply { corrections = text.correct(corrections, place, said) }
        fun confirm(place: TextPlace) = apply { corrections = text.confirm(corrections, place) }
        fun reset(place: TextPlace) = apply { corrections = corrections - text.unitsIn(place).mapNotNull { it.correction }.toSet() }
    }

    private fun editor(text: String) = Editor(words(text))

    // --- Replacing, removing, adding ---

    @Test
    fun aWordIsReplacedAndKeepsItsTimeWhileTheOriginalStaysAsItWas() {
        val original = words("Ich habe eine ?Hose gekauft.")
        val editor = Editor(original)
        editor.correct(editor.text.at("Hose"), "  rote \n Dose ")
        val text = editor.text
        assertEquals("Ich habe eine rote Dose gekauft.", text.string())
        assertEquals(original, text.recognized)
        assertEquals("rote" to "Dose", text.words[3].text to text.words[4].text)
        assertEquals(3_000L to 3_800L, text.words[3].startMs to text.words[4].endMs)
        assertEquals(text.words[3].endMs, text.words[4].startMs)
        assertTrue("What the user says is sure", text.words.all { it.confidence == ConfidenceLevel.SICHER })
        val unit = text.unitAt(3)
        assertTrue(unit.changed)
        assertEquals("Both new words are one place", unit, text.unitAt(4))
        assertEquals("Hose", unit.range.of(text.recognized).single().text)
        assertEquals(TimeSpan(3_000, 3_800), unit.span)
    }

    @Test
    fun severalWordsBecomeOneAndOneIsTakenOut() {
        val editor = editor("Wir kommen nicht am auf gar Samstag")
        editor.correct(editor.text.at("am", "auf", "gar"), "am")
        editor.correct(editor.text.at("nicht"), "")
        val text = editor.text
        assertEquals("Wir kommen am Samstag", text.string())
        assertEquals(2, text.checkedByUser)
        val removed = text.units.single { it.changed && it.shown.isEmpty }
        assertEquals(WordRange(2, 3), removed.range)
        assertEquals("It can still be found and played", TimeSpan(2_000, 2_800), removed.span)
        assertEquals("Wir kommen nicht am Samstag", editor.reset(removed.place).text.string())
    }

    @Test
    fun speechThatWasNotUnderstoodIsFilledIn() {
        val gap = TimeSpan(1_800, 9_000)
        val editor = Editor(listOf(TranscriptWord("Ich", 0, 800, 0.95f), TranscriptWord("komme", 1_000, 1_800, 0.95f), TranscriptWord("nicht.", 9_000, 9_500, 0.95f)), gaps = listOf(gap))
        val place = editor.text.units.single { it.opening != null }.place
        assertEquals(TextPlace(WordRange(2, 2), gap), place)
        editor.correct(place, "morgen Abend leider")
        val text = editor.text
        assertEquals("Ich komme morgen Abend leider nicht.", text.string())
        assertEquals("No longer missing", emptyList<TimeSpan>(), text.gaps)
        assertEquals(gap, text.unitAt(2).span)
        assertEquals(1_800L, text.words[2].startMs)
        assertEquals(9_000L, text.words[4].endMs)
        assertEquals(listOf(gap), editor.reset(text.unitAt(2).place).text.gaps)
    }

    @Test
    fun wordsAreAddedWhereOnlySomethingMayBeMissing() {
        val editor = Editor(words("Ich komme morgen"), possible = listOf(TimeSpan(1_850, 1_950)))
        val mark = editor.text.units.single { it.opening != null }
        assertFalse(mark.opening!!.clear)
        editor.correct(mark.place, "nicht")
        assertEquals("Ich komme nicht morgen", editor.text.string())
        assertEquals(emptyList<TimeSpan>(), editor.text.possibleGaps)
    }

    @Test
    fun twoPlacesWithoutTextNextToEachOtherAreFilledOneByOne() {
        val (first, second) = TimeSpan(1_000, 3_000) to TimeSpan(5_200, 8_000)
        val editor = Editor(listOf(TranscriptWord("Also", 0, 1_000, 0.95f), TranscriptWord("gut.", 8_000, 8_500, 0.95f)), gaps = listOf(first, second))
        editor.correct(editor.text.units.first { it.opening?.gap == second }.place, "dann")
        assertEquals("Also dann gut.", editor.text.string())
        assertEquals(listOf(first), editor.text.gaps)
        assertEquals("The open one still stands before the new word", 1, first.wordsBefore(editor.text.words))
        editor.correct(editor.text.units.first { it.opening?.gap == first }.place, "machen wir das")
        assertEquals("Also machen wir das dann gut.", editor.text.string())
        assertEquals(emptyList<TimeSpan>(), editor.text.gaps)
    }

    @Test
    fun aCorrectionCanBeChangedAgainAndNeverPilesUp() {
        val editor = editor("Gruß an Tonas und Mia")
        editor.correct(editor.text.at("Tonas"), "Jonas")
        editor.correct(editor.text.at("Jonas"), "Jona")
        assertEquals("Gruß an Jona und Mia", editor.text.string())
        assertEquals(1, editor.corrections.size)
        // A larger place swallows what was corrected inside it.
        editor.correct(editor.text.at("an", "Jona", "und"), "an Jona sowie")
        assertEquals("Gruß an Jona sowie Mia", editor.text.string())
        assertEquals(1, editor.corrections.size)
        editor.reset(editor.text.at("an", "Jona", "sowie"))
        assertEquals("Gruß an Tonas und Mia", editor.text.string())
    }

    @Test
    fun allWordsCanBeTakenOutAndComeBack() {
        val editor = editor("Hallo Welt")
        editor.correct(editor.text.at("Hallo", "Welt"), "")
        assertEquals(emptyList<TranscriptWord>(), editor.text.words)
        editor.reset(editor.text.units.single().place)
        assertEquals("Hallo Welt", editor.text.string())
    }

    // --- Picking a place ---

    @Test
    fun aPlaceGrowsAndShrinksWordByWordAtBothEnds() {
        val text = editor("eins zwei drei vier fünf").text
        fun shown(place: TextPlace?) = place?.let { text.wordsIn(it).joinToString(" ") { word -> word.text } }
        val start = text.at("drei")
        val before = text.wider(start, before = true)!!
        assertEquals("zwei drei", shown(before))
        assertEquals(TimeSpan(1_000, 2_800), before.span)
        val both = text.wider(before, before = false)!!
        assertEquals("zwei drei vier", shown(both))
        assertEquals("zwei drei", shown(text.narrower(both, before = false)))
        assertEquals("drei vier", shown(text.narrower(both, before = true)))
        assertEquals(start, text.narrower(before, before = true))
        assertNull("One word cannot get smaller", text.narrower(start, before = true))
        val all = text.wider(text.wider(both, true)!!, false)!!
        assertEquals("eins zwei drei vier fünf", shown(all))
        assertNull(text.wider(all, before = true))
        assertNull(text.wider(all, before = false))
    }

    @Test
    fun aGapIsAStepOfItsOwnAndASmallMarkGoesAlongWithItsWord() {
        val editor = Editor(words("eins zwei drei vier"), gaps = listOf(TimeSpan(800, 1_000)), possible = listOf(TimeSpan(2_800, 2_990)))
        val text = editor.text
        val zwei = text.at("zwei")
        val withGap = text.wider(zwei, before = true)!!
        assertEquals("Only the gap is new", listOf("zwei"), text.wordsIn(withGap).map { it.text })
        assertEquals(TimeSpan(800, 1_800), withGap.span)
        assertEquals("eins zwei", text.wordsIn(text.wider(withGap, before = true)!!).joinToString(" ") { it.text })
        assertEquals(zwei, text.narrower(withGap, before = true))
        // Across the small mark and back again is the same as before.
        val drei = text.at("drei")
        val across = text.wider(drei, before = false)!!
        assertEquals(listOf("drei", "vier"), text.wordsIn(across).map { it.text })
        assertEquals(drei, text.narrower(across, before = false))
        // Whoever starts at the gap can take words on both sides and give them back.
        val gap = text.units.first { it.opening?.clear == true }.place
        val around = text.wider(text.wider(gap, true)!!, false)!!
        assertEquals("eins zwei", text.wordsIn(around).joinToString(" ") { it.text })
        assertEquals(gap, text.narrower(text.narrower(around, false)!!, true))
        editor.correct(around, "eins und zwei")
        assertEquals("eins und zwei drei vier", editor.text.string())
        assertEquals(emptyList<TimeSpan>(), editor.text.gaps)
        assertEquals("The other one stays", 1, editor.text.possibleGaps.size)
    }

    @Test
    fun correctingTheWordNextToAGapLeavesTheGapAlone() {
        // The recognizer has stretched the word over the speech after it.
        val stretched = listOf(TranscriptWord("Ich", 0, 9_000, 0.95f), TranscriptWord("gehe", 9_500, 9_900, 0.95f))
        val gap = TimeSpan(900, 9_000)
        val editor = Editor(stretched, gaps = listOf(gap))
        editor.correct(editor.text.at("Ich"), "Wir")
        assertEquals("Wir gehe", editor.text.string())
        assertEquals(listOf(gap), editor.text.gaps)
        assertEquals("Nobody wants to hear the gap with it", 900L, editor.text.unitAt(0).span!!.endMs)
    }

    // --- "Stimmt so" ---

    @Test
    fun aConfirmedWordIsNoLongerUnsureAndLooksLikeBefore() {
        val editor = editor("Ich komme ?nicht um ?fünf Uhr.")
        val before = TranscriptAnalyzer.analyze(editor.text.words)
        assertEquals(listOf("nicht", "fünf"), before.checks.map { it.word.text })
        editor.confirm(editor.text.at("nicht"))
        val text = editor.text
        assertEquals("Ich komme nicht um fünf Uhr.", text.string())
        assertFalse(text.unitAt(2).changed)
        assertNotNull(text.unitAt(2).correction)
        assertEquals("Only the other one is left", listOf("fünf"), TranscriptAnalyzer.analyze(text.words).checks.map { it.word.text })
        editor.reset(text.at("nicht"))
        assertEquals(before.checks, TranscriptAnalyzer.analyze(editor.text.words).checks)
    }

    @Test
    fun typingWhatIsThereAlreadyIsTheSameAsConfirming() {
        val editor = editor("um ?fünf Uhr")
        assertTrue(editor.correct(editor.text.at("fünf"), " fünf ").corrections.single().confirmed)
    }

    @Test
    fun nothingIsMissingSettlesAPlaceWithoutText() {
        val editor = Editor(words("Ja genau"), gaps = listOf(TimeSpan(800, 1_000)), possible = listOf(TimeSpan(1_850, 1_990)))
        editor.text.units.filter { it.opening != null }.forEach { editor.confirm(it.place) }
        val text = editor.text
        assertEquals("Ja genau", text.string())
        assertEquals(emptyList<TimeSpan>(), text.gaps + text.possibleGaps)
        assertEquals(0, text.units.count { it.changed })
    }

    // --- Times never go back ---

    /** The rest of the app finds the place of a gap by time. That must stay right, whatever the user has corrected. */
    @Test
    fun gapsStayInTheirPlaceAfterManyRandomCorrections() {
        repeat(300) { seed ->
            val random = Random(seed)
            val recognized = ArrayList<TranscriptWord>()
            val gaps = ArrayList<TimeSpan>()
            val possible = ArrayList<TimeSpan>()
            var now = 0L
            repeat(30) { i ->
                val length = random.nextLong(0, 600)
                // Some words are stretched over what comes after them.
                recognized += TranscriptWord("wort$i", now, now + length + if (random.nextInt(8) == 0) 3_000 else 0, random.nextFloat())
                now += length
                repeat(if (random.nextInt(5) == 0) random.nextInt(1, 3) else 0) {
                    val gap = TimeSpan(now, now + random.nextLong(200, 4_000))
                    (if (gap.durationMs > 1_500) gaps else possible) += gap
                    now = gap.endMs + random.nextLong(0, 500)
                }
                now += random.nextLong(1, 200)
            }
            val editor = Editor(recognized, gaps, possible)
            repeat(12) {
                val text = editor.text
                var place = text.units.random(random).place
                repeat(random.nextInt(3)) { place = text.wider(place, random.nextBoolean()) ?: place }
                when (random.nextInt(5)) {
                    0 -> editor.reset(place)
                    1 -> editor.confirm(place)
                    2 -> editor.correct(place, "")
                    else -> editor.correct(place, (0..random.nextInt(4)).joinToString(" ") { "neu$it" })
                }
            }
            val text = editor.text
            assertEquals(recognized, text.recognized)
            val times = text.words.map { it.startMs!! }
            assertEquals("seed $seed", times.sorted(), times)
            text.units.filter { it.opening != null }.forEach { unit ->
                assertEquals("seed $seed, ${unit.span}", unit.shown.from, unit.span!!.wordsBefore(text.words))
            }
            assertEquals("seed $seed", recognized.size, text.units.sumOf { it.range.size })
            assertEquals("seed $seed", text.words.size, text.units.sumOf { it.shown.size })
            assertEquals("Every correction has its place, seed $seed", editor.corrections.size, text.checkedByUser)
        }
    }

    @Test
    fun correctionsThatCannotBeRightCostNothing() {
        val recognized = words("eins zwei drei")
        val damaged = listOf(
            Correction(WordRange(7, 9), null, "weg", null),
            Correction(WordRange(-2, 1), null, "weg", null),
            Correction(WordRange(0, 2), null, "alt", null),
            Correction(WordRange(1, 2), null, "neu", TimeSpan(99_000, 99_500)),
            Correction(null, null, "irgendwo", TimeSpan(2_000, 2_500))
        )
        val text = CorrectedText.of(recognized, corrections = damaged)
        assertEquals("The last word counts where two overlap", "eins neu drei", text.string())
        assertEquals("What has no place is asked about, at its time", WordRange(2, 3), text.questions.single().place.range)
        val times = text.words.map { it.startMs!! }
        assertEquals(times.sorted(), times)
    }

    @Test
    fun wordsWithoutTimesCanBeCorrectedToo() {
        val editor = Editor(listOf("Hallo", "Tonas", "du").map { TranscriptWord(it, null, null, 0.9f) })
        editor.correct(editor.text.at("Tonas"), "Jonas")
        assertEquals("Hallo Jonas du", editor.text.string())
        assertNull(editor.text.unitAt(1).span)
    }

    /** Fifteen minutes and a correction every fourth word. */
    @Test
    fun manyCorrectionsInALongTextTakeNoTime() {
        val recognized = (0 until 2_100).map { TranscriptWord("wort${it % 300}", it * 400L, it * 400L + 300, 0.9f) }
        val corrections = (0 until 2_100 step 4).map { Correction(WordRange(it, it + 1), null, "neu $it", TimeSpan(it * 400L, it * 400L + 300)) }
        // The first runs are slower everywhere; what counts is the magnitude.
        val best = (1..5).minOf {
            val started = System.nanoTime()
            val text = CorrectedText.of(recognized, corrections = corrections)
            assertEquals(525, text.checkedByUser)
            assertEquals(2_625, text.words.size)
            (System.nanoTime() - started) / 1_000_000
        }
        assertTrue("took $best ms", best < 250)
    }
}
