package dev.bitsbots.tldh.analysis

import dev.bitsbots.tldh.transcription.TranscriptWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** What counts as a difference between two texts of the same recording, and how it is marked. All examples are made up. */
class TextComparisonTest {
    private fun words(text: String, startMs: Long = 0, sure: Float = 0.95f) = text.split(" ").filter { it.isNotEmpty() }.mapIndexed { i, word ->
        // "?" in front of a word: the recognition was not sure.
        TranscriptWord(word.removePrefix("?"), startMs + i * 300L, startMs + i * 300L + 250, if (word.startsWith("?")) 0.5f else sure)
    }

    /** Words that are different, as in an edit distance: changed, left out and added ones count one each. */
    private fun errors(a: String, b: String): Int {
        val (first, second) = listOf(a, b).map { SpokenForm.tokens(words(it).map { word -> word.text }) }
        return WordAlignment.align(first, LongArray(first.size) { it * 300L }, second, LongArray(second.size) { it * 300L }).count { !it.same }
    }

    private fun assertErrors(expected: Int, a: String, b: String) {
        assertEquals("$a | $b", expected, errors(a, b))
        assertEquals("$b | $a", expected, errors(b, a))
        assertEquals("$a | $b", expected == 0, TextComparison.of(words(a), words(b)).differences.isEmpty())
    }

    private fun assertSame(vararg spellings: String) = spellings.forEach { a -> spellings.forEach { b -> assertErrors(0, a, b) } }

    private fun compare(quick: String, accurate: String) = TextComparison.of(words(quick), words(accurate))

    /** The differences as "quick|accurate", critical ones with an exclamation mark. */
    private fun shown(quick: String, accurate: String): List<String> {
        fun WordRange.text(text: String) = of(words(text)).joinToString(" ") { it.text }
        return compare(quick, accurate).differences.map { (if (it.critical) "!" else "") + it.quick.text(quick) + "|" + it.accurate.text(accurate) }
    }

    // --- Only a matter of writing ---

    /** The examples on which the rules were developed. */
    @Test
    fun theSmallExamplesComeOutAsExpected() {
        assertErrors(1, "Ich komme um 15 Uhr.", "Ich komme um 5 Uhr.")
        assertErrors(0, "Ich komme um 15 Uhr.", "Ich komme um 15:00.")
        assertErrors(0, "Ich komme um fünfzehn Uhr", "ich komme um 15 Uhr")
        assertErrors(0, "Wir sehen uns um 17 Uhr 30", "Wir sehen uns um 17:30")
        assertErrors(0, "um 8:15", "um 8 Uhr 15")
        assertErrors(1, "um 8 Uhr", "um 8")
        assertErrors(2, "um halb drei", "um 2:30")
        assertErrors(2, "Kommst du um halb elf?", "Kommst du um 10:30?")
        assertErrors(1, "Das kostet 15 Euro.", "Das kostet 50 Euro.")
        assertErrors(0, "Ich habe elf Kinder.", "Ich habe 11 Kinder.")
        assertErrors(0, "Es sind dreiundzwanzig Leute.", "Es sind 23 Leute.")
        assertErrors(0, "Das ist heiß.", "Das ist heiss.")
        assertErrors(0, "Die Haustür ist zu", "Die Haus-Tür ist zu")
        assertErrors(0, "Ich gehe runter laufen", "Ich gehe runterlaufen")
        assertErrors(1, "Ich bin da.", "Ich bin dir.")
        assertErrors(2, "Ich schwör's dir", "Ich schwöre es dir")
        assertErrors(0, "Ich habe grad Zeit.", "Ich habe gerade Zeit.")
        assertErrors(0, "Wie bitte?!", "wie bitte")
        assertErrors(0, "Er sagte: „Komm!“ — und ging …", "er sagte komm und ging")
        assertErrors(0, "Ich sage (dir gestern) Abend", "Ich sage dir gestern Abend")
        assertErrors(1, "Bis 1 Uhr oder bis 14 Uhr", "Bis 1 Uhr oder bis 4 Uhr")
        assertErrors(1, "Ein Kind", "1 Kind")
        assertErrors(1, "Tür", "Tor")
    }

    @Test
    fun punctuationNeverCounts() {
        val plain = "Ich sage dir gestern Abend im Haus Tür Licht offen"
        val signs = listOf(".", ",", "!", "?", ":", ";", "„", "“", "\"", "«", "»", "—", "–", "-", "…", "...")
        listOf(0, 4, 9).forEach { place ->
            signs.forEach { sign ->
                fun with(change: (String) -> String) = plain.split(" ").mapIndexed { i, word -> if (i == place) change(word) else word }.joinToString(" ")
                assertErrors(0, plain, with { it + sign })
                assertErrors(0, plain, with { sign + it })
                assertErrors(0, plain, with { "$it $sign" })
            }
        }
        assertErrors(0, plain, "Ich, sage! dir? gestern: „Abend“ im Haus (Tür) Licht – offen…")
        assertSame("Ich hab's gesehen", "Ich habs gesehen", "ich hab’s gesehen")
    }

    @Test
    fun hesitationsDoNotCount() = assertSame("Ähm, ich komme äh morgen", "ich komme, hm, morgen", "Ich komme morgen.")

    @Test
    fun wordsWrittenTogetherOrApartAreTheSame() {
        assertSame("auf jeden Fall kommen", "aufjedenfall kommen", "auf jedenfall kommen")
        assertSame("die E-Mail Adresse", "die Email-Adresse", "die E-Mail-Adresse")
        assertSame("Waschmaschinen Reparatur", "Waschmaschinenreparatur")
    }

    @Test
    fun numbersInWordsAndDigitsAreTheSame() {
        assertSame("zweihundertfünfzig Leute", "250 Leute", "zweihundert fünfzig Leute", "zwei hundert fünfzig Leute")
        assertSame("im Jahr zweitausendsiebenundzwanzig", "im Jahr 2027")
        assertSame("neunzehnhundertneunundneunzig war das", "1999 war das")
        assertSame("zwei und zwanzig Tage", "22 Tage", "zweiundzwanzig Tage", "zwoundzwanzig Tage".replace("zwoundzwanzig", "22"))
        assertSame("tausend Dank", "1.000 Dank", "1000 Dank")
        assertSame("um ein Uhr", "um 1 Uhr", "um 1:00", "um 01:00 Uhr")
        // Not every "ein" counts something, and nothing is swallowed by a number before it.
        assertErrors(1, "hundert und mehr", "hundert mehr")
        assertErrors(1, "drei Kinder", "zwei Kinder")
    }

    @Test
    fun decimalPointsAndThousands() {
        assertSame("3,5 Kilo", "3.5 Kilo", "3,50 Kilo")
        assertSame("Das sind 12.500 Meter", "Das sind 12500 Meter")
        assertSame("Es kostet 12,50 Euro.", "Es kostet 12.50 €.", "Es kostet 12 Euro 50.", "Es kostet zwölf Euro fünfzig", "Es kostet 12 Euro 50 Cent")
        assertSame("20 € bitte", "20€ bitte", "zwanzig Euro bitte")
        assertSame("50 % davon", "50% davon", "fünfzig Prozent davon")
        assertSame("Das macht 40.50.", "Das macht 40,50")
        assertErrors(1, "1.500 Meter", "1,5 Meter")
        assertErrors(1, "12,50 Euro", "12,80 Euro")
        assertErrors(1, "einen Euro", "neun Euro")
    }

    @Test
    fun ordinalNumbers() {
        assertSame("das 3. Mal", "das dritte Mal")
        assertSame("zum 21. Mal", "zum einundzwanzigsten Mal")
        assertSame("der 8. Platz", "der achte Platz")
        assertSame("Ich habe 3.", "Ich habe drei.", "Ich habe 3")
        assertErrors(1, "das dritte Mal", "das vierte Mal")
        assertErrors(1, "das dritte Mal", "das drei Mal")
        assertErrors(1, "die erste Frage", "die ersten Frage")
    }

    @Test
    fun dates() {
        assertSame("am 3. Mai", "am 3.5.", "am 03.05.", "am dritten Mai", "am 3 Mai", "am dritten fünften")
        assertSame("am 3. Mai 2027 um 15 Uhr", "am 3.5.2027 um 15:00", "am 3.5.27 um fünfzehn Uhr", "am dritten Mai zweitausendsiebenundzwanzig um 15.00 Uhr")
        assertErrors(1, "am 3. Mai", "am 4. Mai")
        assertErrors(1, "am 3. Mai", "am 3. März")
        assertErrors(1, "um 15 Uhr 3. Mai", "um 15 Uhr 4. Mai")
    }

    @Test
    fun timesOfDay() {
        assertSame("um 15 Uhr 30", "um 15:30", "um 15:30 Uhr", "um 15.30 Uhr", "um fünfzehn Uhr dreißig", "um 15 Uhr 30.")
        assertSame("Es ist 12.10 Uhr", "Es ist 12:10.")
        assertErrors(1, "um 15:30", "um 15:13")
        assertErrors(1, "um halb acht", "um acht")
    }

    // --- The same word, spoken in another way ---

    @Test
    fun everyListedVariantIsTheSameWordInBothDirections() {
        WordVariants.groups.forEach { group -> assertSame(*group.map { "Also $it dann" }.toTypedArray()) }
        assertSame("Ich hab grad Zeit.", "Ich habe gerade Zeit.", "ich hab grade Zeit")
        assertSame("Bis 3 hab ich Zeit", "Bis drei habe ich Zeit")
    }

    @Test
    fun theListHoldsNoWordTwiceAndNothingThatIsCritical() {
        val all = WordVariants.groups.flatten()
        assertEquals(all.distinct(), all)
        assertEquals(emptyList<String>(), all.filter { CriticalWordDetector.categoryOf(it) != null || GermanNumbers.valueOf(it) != null || GermanNumbers.ordinalOf(it) != null })
    }

    @Test
    fun whatCouldMeanSomethingElseStaysADifference() {
        listOf(
            // Negations, numbers, times and amounts.
            "nicht" to "nich", "nichts" to "nix", "nein" to "ne", "kein" to "ein", "heute" to "heut", "zwei" to "drei", "15 Uhr" to "5 Uhr", "20 Euro" to "12 Euro",
            // Other words.
            "eine" to "ne", "einen" to "nen", "etwas" to "was", "einmal" to "mal", "meine" to "mein", "kriege" to "krieg", "lange" to "lang",
            // Another person, tense or mood.
            "habe" to "hatte", "habe" to "haben", "hab" to "hat", "hätte" to "hatte", "wäre" to "war", "würde" to "wurde", "werde" to "werden", "sehe" to "sieh",
            "kann" to "kannst", "könnte" to "könnt", "müsste" to "müsst", "wollte" to "wollt", "ist" to "bist",
            // A statement and a request.
            "komme" to "komm", "mache" to "mach", "sage" to "sag"
        ).forEach { (a, b) -> assertErrors(1, "Also $a dann", "Also $b dann") }
        assertErrors(1, "Es sind 20 Grad", "Es sind 20 gerade")
        assertErrors(1, "Es sind zwanzig Grad", "Es sind dreißig Grad")
    }

    @Test
    fun variantsDoNotHideWhatIsNextToThem() {
        assertEquals(listOf("!|nicht"), shown("Ich hab Zeit", "Ich habe nicht Zeit"))
        assertEquals(listOf("!5 Uhr|15 Uhr"), shown("Ich hab um 5 Uhr Zeit", "Ich habe um 15 Uhr Zeit"))
        assertSame("hab ich", "habich")
        assertErrors(1, "Es sind wanzig Grad", "Es sind 20 Grad")
    }

    /** Only the comparison knows about variants: words the accurate recognition was not sure of stay marked. */
    @Test
    fun aVariantIsNotMarkedUnlessTheRecognitionWasUnsure() {
        assertEquals(emptyMap<String, WordMark>(), marks("Ich hab grad Zeit", "Ich habe gerade Zeit"))
        assertEquals(mapOf("habe" to WordMark.SUBTLE), marks("Ich hab Zeit", "Ich ?habe Zeit"))
    }

    // --- Real differences ---

    @Test
    fun neighbouringWordsAreOneDifference() {
        assertEquals(listOf("da|dir", "mir gehen|wir sehen"), shown("Ich bin da und mir gehen uns dann", "Ich bin dir und wir sehen uns dann"))
        assertEquals(emptyList<String>(), shown("hin undher gehen", "hinund her gehen"))
    }

    @Test
    fun wordsOnlyOneOfThemHasKeepTheirPlace() {
        val accurate = "Ich komme heute ganz sicher"
        assertEquals(listOf("|ganz sicher"), shown("Ich komme heute", accurate))
        assertEquals(WordRange(3, 3), compare("Ich komme heute", accurate).differences.single().quick)
        assertEquals(WordRange(0, 0), compare("sicher Ich komme", "Ich komme").differences.single().accurate)
        assertEquals(WordRange(2, 2), compare("Ich komme heute", "Ich komme").differences.single().accurate)
        assertEquals(WordRange(0, 2), compare("", "Ich komme").differences.single().accurate)
        assertEquals(emptyList<Difference>(), compare("", "").differences)
    }

    @Test
    fun numbersTimesAmountsAndNegationsAreCritical() {
        assertEquals(listOf("!5 Uhr|15 Uhr."), shown("Wir treffen uns um 5 Uhr", "Wir treffen uns um 15 Uhr."))
        assertEquals(listOf("!|nicht"), shown("Ich kann kommen", "Ich kann nicht kommen"))
        assertEquals(listOf("!kein|ein"), shown("Ich habe kein Auto", "Ich habe ein Auto"))
        assertEquals(listOf("!50 Euro|15 Euro"), shown("Es sind 50 Euro insgesamt", "Es sind 15 Euro insgesamt"))
        assertEquals(listOf("!Dienstag|Donnerstag"), shown("bis Dienstag dann", "bis Donnerstag dann"))
        assertEquals(listOf("Hose|Dose"), shown("Ich habe eine Hose gekauft", "Ich habe eine Dose gekauft"))
    }

    @Test
    fun aDifferenceCanBePlayedFromItsFirstToItsLastMoment() {
        val quick = listOf(TranscriptWord("eins", 1_000, 1_400, 1f), TranscriptWord("da", 2_000, 2_600, 1f))
        val accurate = listOf(TranscriptWord("eins", 1_000, 1_400, 1f), TranscriptWord("dir", 1_900, 2_200, 1f))
        val span = TextComparison.of(quick, accurate).differences.single().span(quick, accurate)!!
        assertEquals(1_900L to 2_600L, span.startMs to span.endMs)
        val untimed = accurate.map { it.copy(startMs = null, endMs = null) }
        assertNull(TextComparison.of(untimed, untimed.take(1)).differences.single().span(untimed, untimed))
    }

    // --- Aligned by time, too ---

    @Test
    fun ofRepeatedWordsTheOneAtThatTimeIsTheAdditionalOne() {
        fun ja(vararg starts: Long) = starts.map { TranscriptWord("ja", it, it + 200, 0.9f) }
        assertEquals(WordRange(1, 2), TextComparison.of(ja(0, 2_000), ja(0, 1_000, 2_000)).differences.single().accurate)
        assertEquals(WordRange(0, 1), TextComparison.of(ja(1_000, 2_000), ja(0, 1_000, 2_000)).differences.single().accurate)
    }

    @Test
    fun theSameWordsAtAnotherTimeAreNotTheSamePlace() {
        val quick = words("wir sehen uns", startMs = 0)
        val accurate = words("wir sehen uns", startMs = 20_000)
        val comparison = TextComparison.of(quick, accurate)
        assertEquals(WordRange(0, 3) to WordRange(0, 3), comparison.differences.single().let { it.quick to it.accurate })
    }

    /** "Schnell" left out a minute: what comes after it still fits together. */
    @Test
    fun aLongOmissionDoesNotDisturbTheRest() {
        val start = words("Hallo du wie geht es dir")
        val middle = (0 until 150).map { TranscriptWord("wort$it", 5_000L + it * 400, 5_300L + it * 400, 0.9f) }
        val end = words("Bis Samstag dann", startMs = 70_000)
        val difference = TextComparison.of(start + end, start + middle + end).differences.single()
        assertEquals(WordRange(6, 156), difference.accurate)
        assertEquals(WordRange(6, 6), difference.quick)
    }

    // --- Marks ---

    private fun marks(quick: String, accurate: String) = compare(quick, accurate).marks.mapKeys { words(accurate)[it.key].text }

    @Test
    fun clearOnlyIfUnsureAndUnderstoodDifferently() {
        assertEquals(mapOf("Dose" to WordMark.CLEAR), marks("Ich habe eine Hose", "Ich habe eine ?Dose"))
        assertEquals(mapOf("Dose" to WordMark.SUBTLE), marks("Ich habe eine Hose", "Ich habe eine Dose"))
        assertEquals(mapOf("Dose" to WordMark.SUBTLE), marks("Ich habe eine Dose", "Ich habe eine ?Dose"))
        assertEquals(emptyMap<String, WordMark>(), marks("Ich habe eine Dose", "Ich habe eine Dose!"))
        // Left out by "Schnell" counts as understood differently.
        assertEquals(mapOf("sehr" to WordMark.CLEAR), marks("Ich bin müde", "Ich bin ?sehr müde"))
        assertEquals("Hesitations say nothing", emptyMap<String, WordMark>(), marks("Ich bin müde", "Ich bin ?ähm müde"))
    }

    @Test
    fun numbersTimesAmountsAndNegationsAreAlwaysClear() {
        assertEquals(mapOf("15" to WordMark.CLEAR, "Uhr." to WordMark.CLEAR), marks("Ich komme um 5 Uhr", "Ich komme um 15 Uhr."))
        assertEquals(mapOf("nicht" to WordMark.CLEAR), marks("Ich kann kommen", "Ich kann nicht kommen"))
        assertEquals("The other one has it", mapOf("ein" to WordMark.CLEAR), marks("Ich habe kein Auto", "Ich habe ein Auto"))
        // In a long place only the words that matter.
        val long = marks("Ich gehe", "Ich gehe heute Abend vielleicht noch mit Anna raus")
        assertEquals(listOf("heute", "Abend"), long.filterValues { it == WordMark.CLEAR }.keys.toList())
        assertEquals(listOf("vielleicht", "noch", "mit", "Anna", "raus"), long.filterValues { it == WordMark.SUBTLE }.keys.toList())
    }

    @Test
    fun theDifferenceOfAWordIsFound() {
        val comparison = compare("Ich bin da und komme um 5 Uhr", "Ich bin dir und komme um 15 Uhr")
        assertEquals(comparison.differences[0], comparison.at(2))
        assertEquals(comparison.differences[1], comparison.at(7))
        assertNull(comparison.at(0))
    }

    // --- Long recordings ---

    private fun longText(random: Random, words: Int) = (0 until words).map { TranscriptWord("wort${random.nextInt(400)}", it * 400L, it * 400L + 300, 0.9f) }

    @Test
    fun fifteenMinutesAreComparedInAMoment() {
        val random = Random(1)
        val accurate = longText(random, 2_250)
        val quick = accurate.mapIndexedNotNull { i, word ->
            when {
                i % 20 == 5 -> null
                i % 12 == 7 -> word.copy(text = "anders$i")
                else -> word.copy(startMs = word.startMs!! + random.nextLong(-300, 300))
            }
        }
        TextComparison.of(quick, accurate)
        val started = System.nanoTime()
        val comparison = TextComparison.of(quick, accurate)
        val ms = (System.nanoTime() - started) / 1_000_000
        assertTrue("took $ms ms", ms < 1_500)
        assertEquals(accurate.indices.count { it % 20 == 5 || it % 12 == 7 }, comparison.differences.sumOf { it.accurate.to - it.accurate.from })
    }

    @Test
    fun withoutWordTimesItStillWorks() {
        val accurate = longText(Random(2), 1_500).map { it.copy(startMs = null, endMs = null) }
        val quick = accurate.filterIndexed { i, _ -> i % 50 != 3 }
        assertEquals(30, TextComparison.of(quick, accurate).differences.size)
    }
}
