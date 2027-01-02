package dev.bitsbots.tldh.ui

import dev.bitsbots.tldh.analysis.CorrectedText
import dev.bitsbots.tldh.analysis.WordRange
import dev.bitsbots.tldh.transcription.SpeechGap
import dev.bitsbots.tldh.transcription.TranscriptWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UiTextTest {
    @Test
    fun nothingIsFinishedWhileACheckFollows() {
        listOf(UiText.remainingText(3, checkFollows = true), UiText.progressTitle(99, 2, checkFollows = true), UiText.progressTitle(100, null, checkFollows = true), UiText.checking(100))
            .forEach { assertFalse(it, "fertig" in it) }
        assertEquals("99 % · gleich lesbar", UiText.progressTitle(99, 2, checkFollows = true))
        assertEquals("99 % · gleich fertig", UiText.progressTitle(99, 2))
    }

    @Test
    fun whatTheOtherOneUnderstoodIsQuotedWithoutPunctuation() {
        fun words(text: String) = text.split(" ").map { TranscriptWord(it, null, null, 1f) }
        assertEquals("„15 Uhr“", UiText.understood(words("15 Uhr.")))
        assertEquals("Hier könnte etwas fehlen", UiText.understood(emptyList()))
        assertEquals("„Schnell“ hat „5 Uhr“ verstanden.", UiText.otherUnderstood(words("5 Uhr?")))
        assertEquals("„Schnell“ hat hier nichts verstanden.", UiText.otherUnderstood(emptyList()))
        assertTrue(UiText.otherUnderstood(List(200) { TranscriptWord("wort", null, null, 1f) }).length < 130)
        assertEquals(
            listOf("Keine Unterschiede", "12 Unterschiede", "1 wichtiger Unterschied", "12 Unterschiede, davon 2 wichtig"),
            listOf(0 to 0, 12 to 0, 1 to 1, 12 to 2).map { (count, critical) -> UiText.differencesFound(count, critical) }
        )
        assertEquals(listOf("Keine Unterschiede", "1 Unterschied", "12 Unterschiede"), listOf(0, 1, 12).map { UiText.differences(it) })
    }

    @Test
    fun recognizesWhatsAppVoiceNotes() {
        assertEquals("WhatsApp", UiText.sourceLabel(AudioOrigin.SHARE, "PTT-20260704-WA0000.opus"))
        assertEquals("WhatsApp", UiText.sourceLabel(AudioOrigin.FILE, "AUD-20261031-WA0012.m4a"))
        assertEquals("Geteilt", UiText.sourceLabel(AudioOrigin.SHARE, "voice.ogg"))
        assertEquals("Memo vom Montag", UiText.sourceLabel(AudioOrigin.FILE, "Memo vom Montag.mp3"))
        assertEquals("Datei", UiText.sourceLabel(AudioOrigin.FILE, null))
    }

    @Test
    fun aGapIsNamedWithWholeSecondsThatContainIt() {
        assertEquals("0:42–1:03", UiText.timeRange(SpeechGap(42_000, 63_000)))
        assertEquals("0:42–1:04", UiText.timeRange(SpeechGap(42_900, 63_001)))
        assertEquals("0:00–0:03", UiText.timeRange(SpeechGap(0, 2_600)))
        assertEquals(listOf("2 s", "21 s", "2:05 min"), listOf(1_700L, 21_000L, 125_000L).map { UiText.gapLength(it) })
    }

    @Test
    fun missingHintNamesTheSumAndClaimsNoTextWhereThereIsNone() {
        val gaps = listOf(SpeechGap(0, 9_000), SpeechGap(60_000, 73_000))
        assertEquals("Nicht alles verstanden: Etwa 22 s fehlen. Die Zusammenfassung kann unvollständig sein.", UiText.missingHint(gaps, hasText = true))
        assertEquals("Hier wird gesprochen, aber nichts davon wurde verstanden.", UiText.missingHint(gaps, hasText = false))
    }

    @Test
    fun copiedTranscriptNamesGapsInTheirPlace() {
        val words = listOf("Hallo", "Jonas.", "Bis", "morgen.").mapIndexed { i, text -> TranscriptWord(text, 5_000L + i * 5_000L, 5_500L + i * 5_000L, 0.9f) }
        fun copied(vararg gaps: SpeechGap) = UiText.transcriptWithGaps("Hallo Jonas. Bis morgen.", words, gaps.toList())
        assertEquals("Hallo Jonas. Bis morgen.", copied())
        assertEquals("[0:00–0:04 nicht verstanden] Hallo Jonas. Bis morgen.", copied(SpeechGap(0, 4_000)))
        assertEquals("Hallo Jonas. [0:11–0:14 nicht verstanden] Bis morgen.", copied(SpeechGap(11_000, 14_000)))
        assertEquals(
            "Hallo Jonas. Bis morgen. [0:21–0:23 nicht verstanden] [0:26–0:30 nicht verstanden]",
            copied(SpeechGap(21_000, 23_000), SpeechGap(26_000, 30_000))
        )
    }

    @Test
    fun shortensLongFileNames() {
        val label = UiText.sourceLabel(AudioOrigin.FILE, "Besprechung mit dem ganzen Team über das Budget.m4a")
        assertTrue(label.endsWith("…"))
        assertTrue(label.length <= 26)
    }

    @Test
    fun formatsDurationsAndTimes() {
        assertEquals("1:42 min", UiText.duration(102_000))
        assertNull(UiText.duration(null))
        assertEquals("WhatsApp · 1:42 min", UiText.subtitle(AudioOrigin.SHARE, "PTT-20260704-WA0000.opus", 102_000))
        assertEquals("0:09", UiText.timestamp(9_400))
        assertEquals("in 21 s transkribiert", UiText.transcribedIn(21_200))
        assertEquals("in 1:05 min transkribiert", UiText.transcribedIn(65_000))
        assertEquals("in 1 s transkribiert", UiText.transcribedIn(300))
        assertEquals("in 21 s genau geprüft", UiText.checkedIn(21_200))
    }

    @Test
    fun estimatesRemainingTimeOnlyWhenMeaningful() {
        assertNull(UiText.estimateRemainingSeconds(progress = 2, elapsedMs = 4_000))
        assertNull(UiText.estimateRemainingSeconds(progress = 50, elapsedMs = 800))
        assertEquals(20, UiText.estimateRemainingSeconds(progress = 50, elapsedMs = 20_000))
        assertEquals("Noch etwa 20 Sekunden.", UiText.remainingText(19))
        assertEquals("Gleich fertig.", UiText.remainingText(3))
        assertEquals("Noch etwa 3 Minuten.", UiText.remainingText(170))
    }

    @Test
    fun remainingTimeDoesNotJumpUpAndDown() {
        assertEquals(6, UiText.steadyRemaining(shown = null, estimate = 6))
        assertEquals(4, UiText.steadyRemaining(shown = 6, estimate = 4))
        assertEquals("A short rise is left out", 4, UiText.steadyRemaining(shown = 4, estimate = 12))
        assertEquals("A lasting slowdown is shown", 90, UiText.steadyRemaining(shown = 40, estimate = 90))
        assertNull(UiText.steadyRemaining(shown = 4, estimate = null))
    }

    @Test
    fun notificationTitleHasThePercentageFirstAndThenTheRemainingTime() {
        assertEquals("0 % transkribiert", UiText.progressTitle(progress = 0, seconds = null))
        assertEquals("20 % · noch etwa 3 min", UiText.progressTitle(progress = 20, seconds = 170))
        assertEquals("50 % · noch etwa 1 min", UiText.progressTitle(progress = 50, seconds = 60))
        assertEquals("69 % · noch etwa 20 s", UiText.progressTitle(progress = 69, seconds = 19))
        assertEquals("94 % · gleich fertig", UiText.progressTitle(progress = 94, seconds = 3))
        assertEquals("100 % · gleich fertig", UiText.progressTitle(progress = 100, seconds = null))
    }

    @Test
    fun livePreviewKeepsTheNewestWords() {
        val text = (1..80).joinToString(" ") { "wort$it" }
        val preview = UiText.livePreview(text, maxChars = 60)
        assertTrue(preview.startsWith("… "))
        assertTrue(preview.endsWith("wort80"))
    }

    @Test
    fun findsWholeWordsIgnoringPunctuation() {
        val sentence = "Ich komme morgen nicht, sag das bitte Jonas."
        assertEquals(17 until 22, UiText.findWord(sentence, "nicht,"))
        assertNull(UiText.findWord("Das ist nichtig.", "nicht"))
        assertEquals(38 until 43, UiText.findWord(sentence, "Jonas."))
    }

    @Test
    fun marksUncertainWordsInsideTheTldr() {
        val tldr = "Hast du am Samstag um 17 Uhr Zeit? Kannst du bitte die Getränke mitbringen?"
        val marks = UiText.marksIn(
            tldr,
            listOf(
                Triple("Hast du am Samstag um 17 Uhr Zeit?", "17", true),
                Triple("Ich komme morgen nicht zum Training.", "nicht", false)
            )
        )
        assertEquals(listOf(MarkSpan(22, 24, true)), marks)
    }

    @Test
    fun speedIsToldInPlainWords() {
        fun time(ms: Long) = UiText.speed(ms).removePrefix("Dieses Handy braucht für 1 Minute Audio etwa ")
        assertEquals("Dieses Handy braucht für 1 Minute Audio etwa 15 Sekunden.", UiText.speed(15_200))
        assertEquals("1 Sekunde.", time(200))
        assertEquals("2 Sekunden.", time(1_700))
        assertEquals("25 Sekunden.", time(23_000))
        assertEquals("1 Minute.", time(59_000))
        assertEquals("1:20 Minuten.", time(81_000))
        assertEquals("2:05 Minuten.", time(126_000))
    }

    @Test
    fun aChangeIsSaidInOneShortSentence() {
        val text = CorrectedText.of(
            listOf("Ich", "komme", "nicht.").mapIndexed { i, word -> TranscriptWord(word, i * 1_000L, i * 1_000L + 500, 0.9f) },
            gaps = listOf(SpeechGap(1_500, 2_000))
        )
        val gap = text.units.single { it.opening != null }.place
        val word = text.placeOf(WordRange(2, 3))
        assertEquals("„nicht“ ist jetzt „doch“.", UiText.changed(text, word, "doch."))
        assertEquals("„nicht“ ist entfernt.", UiText.changed(text, word, ""))
        assertEquals("„morgen“ ist ergänzt.", UiText.changed(text, gap, "morgen"))
        assertEquals("Als richtig gemerkt.", UiText.changed(text, word, "nicht."))
        assertEquals("Only the full stop", "Geändert.", UiText.changed(text, word, "nicht"))
        assertEquals("Gemerkt: Hier fehlt nichts.", UiText.changed(text, gap, ""))
        assertEquals("Hier steht wieder „nicht“.", UiText.reset(text, word))
        assertEquals("Zurückgesetzt.", UiText.reset(text, gap))
    }

    @Test
    fun aQuestionNamesTheCorrectionAndWhatStandsThereNow() {
        assertEquals("Deine Korrektur: „Haus“, übernehmen?", UiText.question("Haus.", confirmed = false))
        assertEquals("Von dir bestätigt: „5 Uhr“, übernehmen?", UiText.question("5 Uhr", confirmed = true))
        assertEquals("Du hast hier etwas entfernt. Übernehmen?", UiText.question("", confirmed = false))
        assertEquals("Hier steht jetzt nichts.", UiText.questionPlace(emptyList()))
        assertEquals("1 Korrektur offen" to "3 Korrekturen offen", UiText.openQuestions(1) to UiText.openQuestions(3))
    }
}
