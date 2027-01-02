package dev.bitsbots.tldh.analysis

import dev.bitsbots.tldh.transcription.TimeSpan
import dev.bitsbots.tldh.transcription.TranscriptWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A correction made in one text of a voice note, seen in the other one: taken over where its place is certain, asked
 * about where it is not, and never lost. All examples are made up.
 */
class CorrectionCarryTest {
    private fun words(text: String) = text.split(" ").filter { it.isNotEmpty() }.mapIndexed { i, word ->
        TranscriptWord(word.removePrefix("?"), i * 400L, i * 400L + 300, if (word.startsWith("?")) 0.3f else 0.95f)
    }

    /** Both texts of a recording, with the corrections of the user laid over each. */
    private inner class Note(val quick: List<TranscriptWord>, val accurate: List<TranscriptWord>, val quickGaps: List<TimeSpan> = emptyList(), val accurateGaps: List<TimeSpan> = emptyList()) {
        constructor(quick: String, accurate: String) : this(words(quick), words(accurate))

        val comparison = TextComparison.of(quick, accurate)
        var corrections = emptyList<Correction>()

        fun text(version: TextVersion) = if (version == TextVersion.QUICK) {
            CorrectedText.of(quick, quickGaps, corrections = corrections, other = OtherText(accurate, comparison.links))
        } else {
            CorrectedText.of(accurate, accurateGaps, corrections = corrections, version = version, other = OtherText(quick, comparison.links, comparison.differences.filter { it.accurate.isEmpty }))
        }

        fun correct(version: TextVersion, words: String, said: String, occurrence: Int = 0) = apply {
            val text = text(version)
            val wanted = words.split(" ")
            val first = (0..text.words.size - wanted.size).filter { start -> wanted.indices.all { text.words[start + it].text == wanted[it] } }[occurrence]
            corrections = text.correct(corrections, text.placeOf(WordRange(first, first + wanted.size)), said)
        }

        fun fill(version: TextVersion, said: String) = apply {
            val text = text(version)
            corrections = text.correct(corrections, text.units.first { it.opening != null }.place, said)
        }

        fun string(version: TextVersion) = text(version).words.joinToString(" ") { it.text }

        /** "correction -> what stands there now" */
        fun asked(version: TextVersion) = text(version).let { text -> text.questions.map { "${it.correction.text} -> ${text.wordsIn(it.place).joinToString(" ") { word -> word.text }}" } }
    }

    private val quick = TextVersion.QUICK
    private val accurate = TextVersion.ACCURATE

    private fun assertCarried(expected: String, note: Note, to: TextVersion = accurate) {
        assertEquals(expected, note.string(to))
        assertEquals(emptyList<String>(), note.asked(to))
    }

    private fun assertAsked(question: String, note: Note, to: TextVersion = accurate) {
        assertEquals("The text stays as it is", (if (to == accurate) note.accurate else note.quick).joinToString(" ") { it.text }, note.string(to))
        assertEquals(listOf(question), note.asked(to))
    }

    // --- Certain ---

    @Test
    fun whereBothUnderstoodTheSameTheCorrectionIsInBoth() {
        assertCarried("Gruß an Jonas und Mia", Note("Gruß an Tonas und Mia", "Gruß an Tonas und Mia").correct(quick, "Tonas", "Jonas"))
        assertCarried("Ich komme um 16 Uhr .", Note("Ich komme um fünfzehn Uhr", "Ich komme um 15 Uhr .").correct(quick, "fünfzehn", "16"))
        assertCarried("Wir fahren los", Note("Wir fahren jetzt los", "Wir fahren jetzt los").correct(quick, "jetzt", ""))
    }

    @Test
    fun theUserIsRightAlsoIfTheSecondRecognitionUnderstoodAThirdThing() {
        val note = Note("Das macht 5 Euro zusammen", "Das macht 50 Euro zusammen").correct(quick, "5", "15")
        assertCarried("Das macht 15 Euro zusammen", note)
        val unit = note.text(accurate).unitAt(2)
        assertTrue(unit.changed)
        assertEquals("What was recognized here is still known", "50", unit.range.of(note.accurate).single().text)
    }

    /** An amount or a time is one step of the comparison, but the user may have picked only the number. */
    @Test
    fun aPartOfATimeOrAnAmountIsFoundIfTheRestIsTheSame() {
        assertCarried("Um 16 Uhr 30 dann", Note("Um 5 Uhr 30 dann", "Um 15 Uhr 30 dann").correct(quick, "5", "16"))
        assertAsked("16 -> 15 Uhr 30", Note("Um 5 Uhr 20 dann", "Um 15 Uhr 30 dann").correct(quick, "5", "16"))
    }

    @Test
    fun ifTheSecondRecognitionAgreesWithTheUserNothingIsAsked() {
        assertCarried("Ich komme um 15 Uhr", Note("Ich komme um 5 Uhr", "Ich komme um 15 Uhr").correct(quick, "5 Uhr", "15 Uhr"))
        // Also where nobody could say which word belongs to which.
        assertCarried("Das war ganz schön knapp heute", Note("Das war schon heute", "Das war ganz schön knapp heute").correct(quick, "schon", "ganz schön knapp"))
    }

    @Test
    fun oneOfSeveralDifferentWordsInARowIsFoundByItsOrder() {
        assertCarried("Wir nehmen seine Dose mit", Note("Wir nehmen eine Hose mit", "Wir nehmen seine Rose mit").correct(quick, "Hose", "Dose"))
    }

    @Test
    fun whatTheSecondRecognitionLeftOutIsPutIn() {
        val note = Note("Ich komme morgen nicht mit", "Ich komme morgen mit").correct(quick, "nicht", "gar nicht")
        assertCarried("Ich komme morgen gar nicht mit", note)
        assertEquals("The mark for it is gone", 0, note.text(accurate).units.count { it.opening != null })
    }

    @Test
    fun aFilledGapIsFilledInBoth() {
        val gap = TimeSpan(900, 6_000)
        fun spoken(vararg words: Pair<String, Long>) = words.map { (word, at) -> TranscriptWord(word, at, at + 300, 0.95f) }
        val quickWords = spoken("Also" to 0, "wir" to 500, "gehen" to 6_100, "dann" to 6_600)
        val accurateWords = spoken("Also" to 50, "wir" to 560, "gehen" to 6_050, "dann" to 6_620)
        val note = Note(quickWords, accurateWords, listOf(gap), listOf(TimeSpan(880, 6_030))).fill(quick, "zwei Kinder")
        assertCarried("Also wir zwei Kinder gehen dann", note)
        assertEquals(emptyList<TimeSpan>(), note.text(accurate).gaps)
        assertEquals("Both play the gap", note.text(quick).unitAt(2).span!!.durationMs / 100, note.text(accurate).unitAt(2).span!!.durationMs / 100)
    }

    @Test
    fun soundsThatNobodyNeedsDoNotGetInTheWay() {
        assertCarried("Ich äh komme später", Note("Ich komme ähm morgen", "Ich äh komme morgen").correct(quick, "morgen", "später"))
        assertCarried("Ich komme morgen", Note("Ich komme ähm morgen", "Ich komme morgen").correct(quick, "ähm", ""))
    }

    @Test
    fun aConfirmedWordIsConfirmedWhereTheOtherOneHeardTheSame() {
        val note = Note(words("Wir treffen uns um ?fünf Uhr"), words("Wir treffen uns um ?5 Uhr"))
        note.corrections = note.text(quick).run { confirm(note.corrections, placeOf(WordRange(4, 5))) }
        assertCarried("Wir treffen uns um 5 Uhr", note)
        val unit = note.text(accurate).unitAt(4)
        assertEquals("In the spelling of this text", false to true, unit.changed to (unit.correction != null))
        assertEquals(1f, note.text(accurate).words[4].probability)
    }

    // --- Not certain: the user decides ---

    @Test
    fun nothingIsGuessedWhereWordsCouldBelongTogetherInAnotherWay() {
        // "an die Hose" or "keine Dose": which of the two is "die"?
        assertAsked("Dose -> keine Dose", Note("Ich hatte an die Hose gedacht", "Ich hatte keine Dose gedacht").correct(quick, "Hose", "Dose"))
        // More words than the user has replaced.
        assertAsked("Haus -> habe ein Haus", Note("Ich Maus gekauft", "Ich habe ein Haus gekauft").correct(quick, "Maus", "Haus"))
    }

    @Test
    fun aRepeatedWordIsAskedAbout() {
        assertEquals(1, Note("Ja ja gut", "Ja ja ja gut").correct(quick, "ja", "na").asked(accurate).size)
        assertCarried("Ja na gut", Note("Ja ja gut", "Ja ja gut").correct(quick, "ja", "na"))
    }

    @Test
    fun aGapTheSecondRecognitionUnderstoodItselfIsAskedAbout() {
        val quickWords = listOf("Wir" to 0L, "gehen" to 5_000L).map { (word, at) -> TranscriptWord(word, at, at + 300, 0.95f) }
        val accurateWords = listOf("Wir" to 0L, "und" to 1_000L, "die" to 2_000L, "Kinder" to 3_000L, "gehen" to 5_000L).map { (word, at) -> TranscriptWord(word, at, at + 300, 0.95f) }
        val gap = listOf(TimeSpan(300, 5_000))
        assertAsked("Kinder -> und die Kinder", Note(quickWords, accurateWords, gap).fill(quick, "Kinder"))
        assertCarried("Wir und die Kinder gehen", Note(quickWords, accurateWords, gap).fill(quick, "und die Kinder"))
        // "Nothing is missing" is about the gap, and here is none.
        val nothing = Note(quickWords, accurateWords, gap).fill(quick, "")
        assertCarried("Wir und die Kinder gehen", nothing)
        assertEquals(1, nothing.corrections.size)
    }

    @Test
    fun stimmtSoIsNoAnswerToWordsTheUserHasNotSeen() {
        val note = Note("Ich komme um 5 Uhr", "Ich komme um 15 Uhr")
        note.corrections = note.text(quick).run { confirm(note.corrections, placeOf(WordRange(3, 4))) }
        assertAsked("5 -> 15", note)
    }

    @Test
    fun removingAWordSaysNothingAboutAnotherOne() {
        assertAsked(" -> kein", Note("Ich habe nicht Geld", "Ich habe kein Geld").correct(quick, "nicht", ""))
    }

    @Test
    fun yesPutsItInNoKeepsItInTheOtherText() {
        val note = Note("Ich Maus gekauft", "Ich habe ein Haus gekauft").correct(quick, "Maus", "Haus")
        val before = note.corrections
        note.text(accurate).run { note.corrections = answer(note.corrections, questions.single(), accept = true) }
        assertCarried("Ich Haus gekauft", note)
        assertEquals("Ich Haus gekauft", note.string(quick))
        note.corrections = before
        note.text(accurate).run { note.corrections = answer(note.corrections, questions.single(), accept = false) }
        assertCarried("Ich habe ein Haus gekauft", note)
        assertEquals("Ich Haus gekauft", note.string(quick))
        // A change of mind in the text it was made in asks again.
        note.correct(quick, "Haus", "Auto")
        assertAsked("Auto -> habe ein Haus", note)
    }

    @Test
    fun whoHasCorrectedTheSamePlaceHereIsNotAskedAgain() {
        val note = Note("Ich Maus gekauft", "Ich habe ein Haus gekauft").correct(quick, "Maus", "ein Boot").correct(accurate, "habe ein Haus", "ein Boot")
        assertCarried("Ich ein Boot gekauft", note)
        // With other words the question stays.
        val other = Note("Ich Maus gekauft", "Ich habe ein Haus gekauft").correct(quick, "Maus", "ein Boot").correct(accurate, "habe ein Haus", "ein Auto")
        assertEquals("Ich ein Auto gekauft", other.string(accurate))
        assertEquals(listOf("ein Boot -> ein Auto"), other.asked(accurate))
    }

    /** Should the check be lost (damaged file), only the time is left. */
    @Test
    fun withoutTheWordsItWasMadeInOnlyTheTimeSaysWhereItMayBelong() {
        val correction = Correction(null, null, "Dose", TimeSpan(1_250, 1_450))
        val question = CorrectedText.of(words("Ich habe eine Hose gekauft"), corrections = listOf(correction)).questions.single()
        assertEquals(WordRange(3, 4), question.place.range)
        assertEquals("With a no it is gone", emptyList<Correction>(), CorrectedText.of(words("Ich habe eine Hose")).answer(listOf(correction), question, accept = false))
    }

    // --- Both ways, and changes later on ---

    @Test
    fun aCorrectionInTheAccurateTextIsInTheQuickOneToo() {
        assertCarried("Gruß an Jonas und Mia", Note("Gruß an Thomas und Mia", "Gruß an Tonas und Mia").correct(accurate, "Tonas", "Jonas"), to = quick)
        assertAsked("keine Dose -> an die Hose", Note("Ich hatte an die Hose gedacht", "Ich hatte meine Dose gedacht").correct(accurate, "meine", "keine").let { note ->
            note.corrections = emptyList()
            note.correct(accurate, "Dose", "keine Dose")
        }, to = quick)
    }

    @Test
    fun changingOrResettingItInOneTextDoesSoInBoth() {
        val note = Note("Das macht 5 Euro zusammen", "Das macht 50 Euro zusammen").correct(quick, "5", "15")
        note.correct(accurate, "15", "16")
        assertEquals(1, note.corrections.size)
        assertEquals("Das macht 16 Euro zusammen" to "Das macht 16 Euro zusammen", note.string(quick) to note.string(accurate))
        note.text(accurate).run { note.corrections = note.corrections - unitAt(2).correction!! }
        assertEquals("Das macht 5 Euro zusammen" to "Das macht 50 Euro zusammen", note.string(quick) to note.string(accurate))
    }

    @Test
    fun aLargerPlaceReplacesWhatWasCarriedOverInsideIt() {
        val note = Note("Gruß an Tonas und Mia", "Gruß an Tonas und Mia").correct(quick, "Tonas", "Jonas")
        note.correct(accurate, "an Jonas und", "an Jonas sowie")
        assertEquals("Gruß an Jonas sowie Mia" to "Gruß an Jonas sowie Mia", note.string(quick) to note.string(accurate))
        assertEquals(1, note.corrections.size)
    }

    // --- What is still different ---

    private fun open(note: Note) = note.comparison.openIn(note.text(accurate), note.quick).let { open ->
        val words = note.text(accurate).words
        open.differences.map { it.accurate.of(words).joinToString(" ") { word -> word.text } } to open.marks.keys.sorted().map { words[it].text }
    }

    @Test
    fun aCorrectedDifferenceIsNoneAnyMore() {
        val note = Note("Wir sind da um 5 Uhr mit Hund", "Wir sind dort um 15 Uhr mit Mund")
        assertEquals(listOf("dort", "15 Uhr", "Mund") to listOf("dort", "15", "Uhr", "Mund"), open(note))
        note.correct(accurate, "15 Uhr", "halb fünf Uhr")
        assertEquals("The rest counts the words as they are shown now", listOf("dort", "Mund") to listOf("dort", "Mund"), open(note))
        note.correct(quick, "Hund", "Hund")
        assertEquals("Asked about, so still open", listOf("dort", "Mund"), open(note).first)
    }

    @Test
    fun aPartlyCorrectedDifferenceIsSettledUnlessSomethingElseIsLeft() {
        val settled = Note("Das macht 50 Euro", "Das macht 15 Euro").correct(accurate, "15", "20")
        assertEquals("Both said Euro", emptyList<String>() to emptyList<String>(), open(settled))
        val left = Note("Bring 50 Euro mit", "Bring nicht 15 Euro mit").correct(accurate, "15", "50")
        assertEquals("The negation has not been checked", listOf("nicht 50 Euro"), open(left).first)
    }

    @Test
    fun whatOnlyTheQuickTextHasIsSettledByFillingItIn() {
        val note = Note("Ich komme nicht mit", "Ich komme mit").fill(accurate, "nicht")
        assertEquals("Ich komme nicht mit", note.string(accurate))
        assertEquals(emptyList<String>() to emptyList<String>(), open(note))
        assertCarried("Ich komme nicht mit", note, to = quick)
    }

    @Test
    fun withoutCorrectionsTheComparisonStaysTheSame() {
        val note = Note("Ich bin da", "Ich bin dort")
        assertTrue(note.comparison === note.comparison.openIn(note.text(accurate), note.quick))
    }

    // --- What the other one understood ---

    @Test
    fun theCounterpartOfAPlaceIsExactlyItOrNone() {
        val note = Note("Wir nehmen an die Hose mit ins Haus", "Wir nehmen keine Dose mit ins Haus")
        fun there(from: Int, to: Int): String? = note.comparison.links.counterpart(accurate, WordRange(from, to)).takeIf { it.whole }?.range?.of(note.quick)?.joinToString(" ") { it.text }
        assertEquals("an die Hose", there(2, 4))
        assertEquals("nehmen an die Hose mit", there(1, 5))
        assertEquals("mit", there(4, 5))
        assertNull("Half of it stands for nothing", there(3, 4))
    }

    /** About fifteen minutes, with a difference every ten words and a correction every eight. */
    @Test
    fun longTextsWithManyCorrectionsAreQuick() {
        val accurateWords = (0 until 2_100).map { TranscriptWord("wort${it % 300}", it * 400L, it * 400L + 300, 0.9f) }
        val quickWords = accurateWords.mapIndexedNotNull { i, word -> if (i % 30 == 9) null else if (i % 10 == 9) word.copy(text = "anders") else word }
        val note = Note(quickWords, accurateWords)
        note.corrections = (0 until quickWords.size step 8).map { Correction(WordRange(it, it + 1), null, "neu", TimeSpan(quickWords[it].startMs!!, quickWords[it].endMs!!)) }
        val best = (1..4).minOf {
            val started = System.nanoTime()
            val text = note.text(accurate)
            assertEquals(note.corrections.size, text.checkedByUser + text.questions.size)
            assertTrue("${text.questions.size} questions", text.questions.size < note.corrections.size / 10)
            note.comparison.openIn(text, note.quick)
            (System.nanoTime() - started) / 1_000_000
        }
        assertTrue("took $best ms", best < 400)
    }
}
