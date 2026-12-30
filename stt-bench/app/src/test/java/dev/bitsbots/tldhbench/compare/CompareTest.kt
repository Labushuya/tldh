package dev.bitsbots.tldhbench.compare

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CompareTest {
    private fun words(text: String): List<CompareWord> =
        text.split(" ").mapIndexed { i, word -> CompareWord(word, i * 500L, i * 500L + 400L, 0.9f) }

    private fun diff(a: String, b: String) = TranscriptDiff.compare(words(a), words(b))

    @Test
    fun readsTinyAsrLines() {
        val line = """{"type":"words","position":5.20,"words":[{"text":"Ich","start":2.72,"end":2.88,"p":0.9514},{"text":"„nicht\"","start":2.88,"end":3.24,"p":0.31}]}"""
        val parsed = TinyAsrOutput.words(line)
        assertEquals(listOf("Ich", "„nicht\""), parsed.map { it.text })
        assertEquals(2_720L, parsed[0].startMs)
        assertEquals(3_240L, parsed[1].endMs)
        assertFalse(parsed[0].unsure)
        assertTrue(parsed[1].unsure)
        assertEquals(5.2, TinyAsrOutput.position(line)!!, 0.001)
        assertFalse(TinyAsrOutput.isDone(line))
    }

    @Test
    fun ignoresOtherTinyAsrOutput() {
        val done = """{"type":"done","load_ms":177,"decode_ms":3269,"audio_ms":157936,"threads":4}"""
        assertTrue(TinyAsrOutput.isDone(done))
        assertTrue(TinyAsrOutput.words(done).isEmpty())
        assertNull(TinyAsrOutput.position(done))
        assertTrue(TinyAsrOutput.words("warning: something").isEmpty())
        assertTrue(TinyAsrOutput.words("{broken").isEmpty())
    }

    @Test
    fun joinsWhisperTokensLikeTldh() {
        val json = """{"transcription":[{"text":" Bis Samstag.","tokens":[
            {"text":"[_BEG_]","p":0.9,"offsets":{"from":0,"to":0}},
            {"text":" Bis","p":0.98,"offsets":{"from":0,"to":300}},
            {"text":" Sam","p":0.95,"offsets":{"from":300,"to":500}},
            {"text":"stag","p":0.42,"offsets":{"from":500,"to":800}},
            {"text":".","p":0.05,"offsets":{"from":800,"to":810}}]}]}"""
        val parsed = WhisperJsonOutput.words(json)
        assertEquals(listOf("Bis", "Samstag."), parsed.map { it.text })
        assertEquals(0.42f, parsed[1].probability!!, 0.001f)
        assertEquals(300L, parsed[1].startMs)
        assertEquals(810L, parsed[1].endMs)
    }

    @Test
    fun caseAndPunctuationAreNoDifference() {
        val result = diff("Ich komme, morgen nicht.", "ich komme morgen Nicht")
        assertTrue(result.differences.isEmpty())
        assertEquals(1.0, result.agreement, 0.0)
    }

    @Test
    fun spellingsThatSoundTheSameAreNoDifference() {
        assertTrue(diff("Wir treffen uns um zehn", "Wir treffen uns um 10").differences.isEmpty())
        assertTrue(diff("Treffen um 15 Uhr 30 morgen", "Treffen um 15:30 Uhr morgen").differences.isEmpty())
        assertTrue(diff("das Vereins Fest wird schön", "das Vereinsfest wird schön").differences.isEmpty())
        assertTrue(diff("die Straße ist gesperrt", "die Strasse ist gesperrt").differences.isEmpty())
        assertTrue(diff("ich weiß dass", "ich weiss daß").differences.isEmpty())
    }

    @Test
    fun realDifferencesKeepTheirPlaceAndContext() {
        val result = diff("ich kann am Samstag nicht zum Training kommen", "ich kann am Dienstag zum Training kommen")
        assertEquals(1, result.differences.size)
        val difference = result.differences.single()
        assertEquals("Samstag nicht", CompareReport.side(difference.left))
        assertEquals("Dienstag", CompareReport.side(difference.right))
        assertEquals("ich kann am", difference.before)
        assertEquals("zum Training kommen", difference.after)
        // Words 3 and 4 at 1.5 s to 2.4 s, with room to hear them in context.
        assertEquals(900L, difference.startMs)
        assertEquals(3_000L, difference.endMs)
    }

    @Test
    fun differentNumbersStayDifferent() {
        assertEquals(1, diff("um 15 Uhr 30", "um 15:20 Uhr").differences.size)
        assertEquals(1, diff("es kostet 50 Euro", "es kostet 15 Euro").differences.size)
    }

    @Test
    fun missingWordsAndEmptyTranscriptsAreHandled() {
        val missing = diff("das ist nicht gut", "das ist gut").differences.single()
        assertEquals("nicht", CompareReport.side(missing.left))
        assertEquals("(nichts)", CompareReport.side(missing.right))
        val empty = TranscriptDiff.compare(emptyList(), words("nur eine Seite"))
        assertEquals(1, empty.differences.size)
        assertEquals(0.0, empty.agreement, 0.0)
        assertTrue(TranscriptDiff.compare(emptyList(), emptyList()).differences.isEmpty())
    }

    @Test
    fun threadsFollowTheFastCores() {
        val magicV2 = listOf(2_016_000L, 2_016_000L, 2_016_000L, 2_803_200L, 2_803_200L, 2_803_200L, 2_803_200L, 3_187_200L)
        assertEquals(5, EngineThreads.forCores(magicV2))
        assertEquals(4, EngineThreads.forCores(emptyList()))
        assertEquals(2, EngineThreads.forCores(listOf(3_000_000L, 1_000_000L)))
    }

    @Test
    fun reportKeepsTheWordsPrivateUnlessAsked() {
        val left = words("ich komme am Samstag")
        val right = words("ich komme am Dienstag")
        val result = CompareResult(
            CompareLanguage.GERMAN, 285_000L, EngineRun("TinyASR", left, 9_500L, 5), 12_000L,
            EngineRun("Whisper small", right, 95_000L, 5), TranscriptDiff.compare(left, right), "HONOR Magic V2", "0.7.0"
        )
        val verdicts = mapOf(0 to Verdict.LEFT)
        val numbers = CompareReport.text(result, verdicts, withText = false)
        assertTrue(numbers, "TinyASR: 9,5 s · 30,0× Echtzeit · 5 Threads · 4 Wörter" in numbers)
        assertTrue(numbers, "Whisper small: 95,0 s · 3,0× Echtzeit" in numbers)
        assertTrue(numbers, "Übereinstimmung: 75 % · Unterschiede: 1" in numbers)
        assertTrue(numbers, "Bewertet: 1 · TinyASR 1 · Whisper 0" in numbers)
        assertFalse(numbers, "Samstag" in numbers || "Dienstag" in numbers)
        val full = CompareReport.text(result, verdicts, withText = true)
        assertTrue(full, "[TinyASR: Samstag | Whisper: Dienstag]" in full && "→ TinyASR" in full)
    }
}
