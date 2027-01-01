package dev.bitsbots.tldh.analysis

import dev.bitsbots.tldh.transcription.ConfidenceLevel
import dev.bitsbots.tldh.transcription.SpeechGap
import dev.bitsbots.tldh.transcription.TinyAsrOutput
import dev.bitsbots.tldh.transcription.TranscriptWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptAnalyzerTest {
    /** Builds words with probability 0.95, except those listed in [uncertain]. */
    private fun words(text: String, uncertain: Map<String, Float> = emptyMap()): List<TranscriptWord> =
        text.split(" ").mapIndexed { i, w -> TranscriptWord(w, i * 300L, i * 300L + 280L, uncertain[w] ?: 0.95f) }

    private val voiceNote =
        "Hey du, na? Ich wollte nur kurz fragen wegen Samstag. Hast du am Samstag um 17 Uhr Zeit? " +
            "Kannst du bitte die Getränke mitbringen, so für 20 Euro? Ich komme morgen nicht zum Training. Liebe Grüße!"

    @Test fun splitsSentencesButKeepsOrdinalDates() {
        val sentences = SentenceSplitter.split(words("Wir treffen uns am 3. Mai. Passt das?"))
        assertEquals(listOf("Wir treffen uns am 3. Mai.", "Passt das?"), sentences.map { it.text })
    }

    @Test fun categorizesCriticalWords() {
        assertEquals(CriticalCategory.VERNEINUNG, CriticalWordDetector.categoryOf("nicht,"))
        assertEquals(CriticalCategory.VERNEINUNG, CriticalWordDetector.categoryOf("Keine"))
        assertEquals(CriticalCategory.ZEIT, CriticalWordDetector.categoryOf("Samstag?"))
        assertEquals(CriticalCategory.ZEIT, CriticalWordDetector.categoryOf("17:30"))
        assertEquals(CriticalCategory.ZAHL, CriticalWordDetector.categoryOf("20"))
        assertEquals(CriticalCategory.ZAHL, CriticalWordDetector.categoryOf("fünfundzwanzig"))
        assertEquals(CriticalCategory.ZAHL, CriticalWordDetector.categoryOf("Euro."))
        assertEquals(CriticalCategory.BEDINGUNG, CriticalWordDetector.categoryOf("falls"))
        assertEquals(CriticalCategory.MODAL, CriticalWordDetector.categoryOf("musst"))
        assertNull(CriticalWordDetector.categoryOf("Getränke"))
        assertNull(CriticalWordDetector.categoryOf("eine"))
    }

    @Test fun extractsQuestionsTasksAndDates() {
        val analysis = TranscriptAnalyzer.analyze(words(voiceNote))
        // The greeting "Hey du, na?" is not a question to answer.
        assertEquals(listOf("Hast du am Samstag um 17 Uhr Zeit?"), analysis.questions)
        assertEquals(listOf("Kannst du bitte die Getränke mitbringen, so für 20 Euro?"), analysis.tasks)
        assertEquals(listOf("am Samstag um 17 Uhr", "20 Euro", "morgen"), analysis.datesAndNumbers)
    }

    @Test fun tldrPrefersInformativeSentencesOverGreetings() {
        val tldr = TranscriptAnalyzer.analyze(words(voiceNote)).tldr
        assertFalse(tldr.startsWith("Hey"))
        assertFalse(tldr.contains("Liebe Grüße"))
        assertTrue(tldr.contains("Samstag um 17 Uhr") || tldr.contains("Getränke"))
        assertTrue(tldr.length <= 260)
    }

    @Test fun checksListOnlyUncertainCriticalWordsMostUncertainFirst() {
        val analysis = TranscriptAnalyzer.analyze(words(voiceNote, uncertain = mapOf("nicht" to 0.55f, "17" to 0.30f, "Getränke" to 0.20f)))
        // "Getränke" is uncertain but not meaning-critical, so it is not a check.
        assertEquals(listOf("17", "nicht"), analysis.checks.map { it.word.text })
        assertEquals(CriticalCategory.ZAHL, analysis.checks[0].category)
        assertEquals("Ich komme morgen nicht zum Training.", analysis.checks[1].sentence)
    }

    @Test fun noChecksWhenEverythingIsSure() {
        assertTrue(TranscriptAnalyzer.analyze(words(voiceNote)).checks.isEmpty())
    }

    // --- Times and numbers must stand out when they are unsure ---

    @Test fun durationsAreCriticalToo() {
        listOf("halbe", "halben", "anderthalb", "eineinhalb", "zweieinhalb", "dreiviertel", "zwo").forEach {
            assertEquals(it, CriticalCategory.ZAHL, CriticalWordDetector.categoryOf(it))
        }
        listOf("Stunde.", "Stunden", "Minuten,", "Viertelstunde", "Tage", "Wochen", "Monat", "Jahren").forEach {
            assertEquals(it, CriticalCategory.DAUER, CriticalWordDetector.categoryOf(it))
        }
        // "Guten Tag" is not a duration.
        assertNull(CriticalWordDetector.categoryOf("Tag"))
        assertNull(CriticalWordDetector.categoryOf("Ehrenstunden"))
    }

    /** "um halb acht" misheard as "eine halbe Stunde": every word that tells the two apart is checked. */
    @Test fun aTimeOfDayMisheardAsADurationIsChecked() {
        val analysis = TranscriptAnalyzer.analyze(
            words("Wir treffen uns in einer halben Stunde am Bahnhof.", uncertain = mapOf("halben" to 0.45f, "Stunde" to 0.35f))
        )
        assertEquals(listOf("Stunde" to CriticalCategory.DAUER, "halben" to CriticalCategory.ZAHL), analysis.checks.map { it.word.text to it.category })
        assertEquals(listOf("halben Stunde"), analysis.datesAndNumbers)
        assertEquals(mapOf("halben Stunde" to ConfidenceLevel.SEHR_UNSICHER), analysis.unsurePhrases)
    }

    @Test fun timesNumbersAndNegationsComeBeforeConditionsAndModals() {
        val analysis = TranscriptAnalyzer.analyze(
            words(
                "Wenn du kannst dann komm um 17:30 Uhr und bring nicht 20 Euro mit.",
                uncertain = mapOf("Wenn" to 0.1f, "kannst" to 0.1f, "17:30" to 0.6f, "nicht" to 0.5f, "20" to 0.2f)
            )
        )
        assertEquals(listOf("20", "17:30", "nicht", "Wenn", "kannst"), analysis.checks.map { it.word.text })
    }

    @Test fun aPhraseIsAsSureAsItsLeastSureWord() {
        val text = "Hast du am Samstag um 17 Uhr Zeit? Bring 20 Euro mit. Oder am Montag."
        val analysis = TranscriptAnalyzer.analyze(words(text, uncertain = mapOf("17" to 0.6f, "Montag." to 0.3f)))
        assertEquals(listOf("am Samstag um 17 Uhr", "20 Euro", "am Montag"), analysis.datesAndNumbers)
        assertEquals(mapOf("am Samstag um 17 Uhr" to ConfidenceLevel.UNSICHER, "am Montag" to ConfidenceLevel.SEHR_UNSICHER), analysis.unsurePhrases)
    }

    @Test fun aPhraseSaidTwiceIsUnsureIfOneOfThemIs() {
        val sure = words("Um 17 Uhr. Ja.")
        val unsure = words("Um 17 Uhr. Ja.", uncertain = mapOf("17" to 0.3f))
        listOf(sure + unsure, unsure + sure).forEach {
            assertEquals(mapOf("Um 17 Uhr" to ConfidenceLevel.SEHR_UNSICHER), TranscriptAnalyzer.analyze(it).unsurePhrases)
        }
    }

    @Test fun repliesAndNotesDoNotPassOnAnUnsureTimeAsCertain() {
        val text = "Hast du am Samstag um 17 Uhr Zeit?"
        val sure = TranscriptAnalyzer.analyze(words(text))
        val unsure = TranscriptAnalyzer.analyze(words(text, uncertain = mapOf("17" to 0.5f)))
        fun firstReply(analysis: TranscriptAnalysis) = ReplySuggester.suggest(analysis).byTone.getValue(ReplyTone.KURZ).first()
        assertEquals("Passt, am Samstag um 17 Uhr bin ich dabei.", firstReply(sure))
        assertEquals("Passt, dann bin ich dabei.", firstReply(unsure))
        assertTrue(NoteFormatter.format(sure, "x").contains("• am Samstag um 17 Uhr"))
        assertFalse(NoteFormatter.format(sure, "x").contains("unsicher"))
        assertTrue(NoteFormatter.format(unsure, "x").contains("• am Samstag um 17 Uhr (unsicher erkannt)"))
    }

    /** Format and probabilities of a real TinyASR run on a computer voice reading an invented text. */
    @Test fun tinyAsrTimesStandOut() {
        val output = TinyAsrOutput()
        output.accept(
            """{"type":"words","position":8.68,"words":[{"text":"Der","start":5.44,"end":5.60,"p":0.9999},{"text":"Zug","start":5.60,"end":5.92,"p":0.8716},""" +
                """{"text":"fährt","start":5.92,"end":6.32,"p":0.4653},{"text":"um","start":6.32,"end":6.48,"p":0.8119},{"text":"17:30","start":6.48,"end":7.48,"p":0.0037},""" +
                """{"text":"Uhr","start":7.48,"end":7.72,"p":0.6781},{"text":"ab.","start":7.72,"end":7.76,"p":0.9988}]}"""
        )
        output.accept("""{"type":"done"}""")
        val analysis = TranscriptAnalyzer.analyze(output.result())
        assertEquals(listOf("17:30", "Uhr"), analysis.checks.map { it.word.text })
        assertEquals(6_480L, analysis.checks.first().word.startMs)
        assertEquals(mapOf("um 17:30 Uhr" to ConfidenceLevel.SEHR_UNSICHER), analysis.unsurePhrases)
    }

    /** A gap of two seconds before the word at [index]; the words after it come later. */
    private fun withGap(words: List<TranscriptWord>, index: Int): Pair<List<TranscriptWord>, List<SpeechGap>> {
        val at = words[index].startMs!!
        val moved = words.mapIndexed { i, w -> if (i < index) w else w.copy(startMs = w.startMs!! + 2_000, endMs = w.endMs!! + 2_000) }
        return moved to listOf(SpeechGap(at, at + 1_900))
    }

    @Test fun nothingIsJoinedAcrossMissingSpeech() {
        val (words, gaps) = withGap(words("Ich komme am Samstag um 17 Uhr nicht. Passt das?"), 5)
        assertEquals(
            listOf("Ich komme am Samstag um …", "… 17 Uhr nicht.", "Passt das?"),
            SentenceSplitter.split(words, gaps).map { it.text }
        )
        val analysis = TranscriptAnalyzer.analyze(words, gaps)
        assertEquals(listOf("am Samstag", "17 Uhr"), analysis.datesAndNumbers)
        assertFalse(analysis.tldr, analysis.tldr.contains("um 17"))
        assertEquals(listOf("Passt das?"), analysis.questions)
    }

    @Test fun aGapBetweenSentencesChangesNoSentence() {
        val (words, gaps) = withGap(words("Ich komme nicht. Passt das?"), 3)
        assertEquals(listOf("Ich komme nicht.", "Passt das?"), SentenceSplitter.split(words, gaps).map { it.text })
    }

    @Test fun aCopiedNoteNamesWhatIsMissing() {
        val (words, gaps) = withGap(words("Ich komme am Samstag um 17 Uhr nicht."), 5)
        assertTrue(NoteFormatter.format(TranscriptAnalyzer.analyze(words, gaps), "x", gaps).endsWith("Nicht verstanden:\n• 0:01–0:04"))
        assertFalse(NoteFormatter.format(TranscriptAnalyzer.analyze(words), "x").contains("Nicht verstanden"))
    }

    @Test fun plainTextFallbackStillSummarizes() {
        val analysis = TranscriptAnalyzer.analyze("Hast du morgen Zeit? Ich brauche Hilfe beim Umzug.")
        assertEquals(listOf("Hast du morgen Zeit?"), analysis.questions)
        assertTrue(analysis.tldr.isNotBlank())
    }

    @Test fun emptyTranscript() {
        val analysis = TranscriptAnalyzer.analyze(emptyList<TranscriptWord>())
        assertEquals("", analysis.tldr)
        assertTrue(analysis.questions.isEmpty() && analysis.checks.isEmpty())
    }
}
