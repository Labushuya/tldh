package dev.bitsbots.tldh.transcription

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TinyAsrOutputTest {
    private val done = """{"type":"done"}"""

    private fun parse(vararg lines: String) = TinyAsrOutput().apply { lines.forEach { accept(it) } }

    @Test
    fun readsWordsWithTimesProbabilitiesAndUmlauts() {
        val output = TinyAsrOutput()
        val piece = output.accept(
            """{"type":"words","position":18.68,"words":[{"text":"Fährst","start":5.92,"end":6.32,"p":0.4653},{"text":"du","start":6.32,"end":6.40,"p":0.9990},""" +
                """{"text":"über","start":6.40,"end":6.72,"p":0.3999},{"text":"Gießen?","start":6.72,"end":7.48,"p":0.7000},{"text":"»Ja«","start":7.50,"end":7.60,"p":1.0000}]}"""
        )!!
        assertEquals("Fährst du über Gießen? »Ja«", piece.text)
        assertEquals(18_680L, piece.positionMs)
        output.accept(done)

        val words = output.result()
        assertEquals(TranscriptWord("Fährst", 5_920, 6_320, 0.4653f), words[0])
        assertEquals(
            listOf(ConfidenceLevel.UNSICHER, ConfidenceLevel.SICHER, ConfidenceLevel.SEHR_UNSICHER, ConfidenceLevel.SICHER, ConfidenceLevel.SICHER),
            words.map { it.confidence }
        )
    }

    @Test
    fun piecesAreJoinedInOrderAndSilenceIsOnlyProgress() {
        val output = TinyAsrOutput()
        output.accept("""{"type":"words","position":2.00,"words":[{"text":"Hallo","start":0.10,"end":0.50,"p":0.9}]}""")
        val silence = output.accept("""{"type":"words","position":12.00,"words":[]}""")!!
        assertEquals("", silence.text)
        assertEquals(12_000L, silence.positionMs)
        output.accept("""{"type":"words","position":14.00,"words":[{"text":"Jonas.","start":12.10,"end":12.50,"p":0.9}]}""")
        assertNull(output.accept(done))
        assertEquals(listOf("Hallo", "Jonas."), output.result().map { it.text })
    }

    @Test
    fun wordsOfTheSecondTryGoWhereTheyWereLeftOut() {
        fun piece(position: Int, vararg words: Pair<String, Int>) = """{"type":"words","position":$position.00,"words":[${list(*words)}]}"""
        fun found(vararg words: Pair<String, Int>) = """{"type":"found","words":[${list(*words)}]}"""
        val output = TinyAsrOutput()
        listOf(piece(20, "Hallo" to 3, "Jonas." to 4), piece(40, "Bis" to 30, "morgen." to 31)).forEach { output.accept(it) }
        // Not the newest text, so the live text leaves it out.
        listOf(found("Hey," to 0, "na?" to 1), found("Kommst" to 20, "du?" to 21), found("Ciao!" to 35), done).forEach { assertNull(output.accept(it)) }
        assertEquals("Hey, na? Hallo Jonas. Kommst du? Bis morgen. Ciao!", output.result().joinToString(" ") { it.text })
    }

    private fun list(vararg words: Pair<String, Int>) =
        words.joinToString(",") { (text, second) -> """{"text":"$text","start":$second.00,"end":$second.50,"p":0.9}""" }

    @Test
    fun readsWhereTheVoiceDetectionHearsSpeech() {
        assertNull(parse(done).speech())
        assertEquals(emptyList<TimeSpan>(), parse("""{"type":"speech","sections":[]}""", done).speech())
        assertEquals(listOf(TimeSpan(320, 2_750), TimeSpan(61_000, 62_100)), parse("""{"type":"speech","sections":[[0.32,2.75],[61.00,62.10]]}""", done).speech())
        assertThrows(RecognizerOutputException::class.java) { parse("""{"type":"speech","sections":[[0.32]]}""", done).result() }
    }

    @Test
    fun noSpeechIsAnEmptyResult() {
        assertEquals(emptyList<TranscriptWord>(), parse(done).result())
    }

    @Test
    fun noOutputAtAllIsAnError() {
        assertThrows(RecognizerOutputException::class.java) { parse().result() }
        assertThrows(RecognizerOutputException::class.java) { parse("", "  ").result() }
    }

    @Test
    fun aCutOffOutputIsNeverTakenForTheWholeTranscript() {
        val first = """{"type":"words","position":2.00,"words":[{"text":"Ich","start":0.10,"end":0.50,"p":0.9}]}"""
        val cut = """{"type":"words","position":4.00,"words":[{"text":"komme","start":2.10,"end":2.50,"p":0.9},{"text":"nic"""
        // Ended before the last line.
        assertThrows(RecognizerOutputException::class.java) { parse(first).result() }
        assertThrows(RecognizerOutputException::class.java) { parse(first, cut).result() }
        // Words are missing in the middle.
        assertThrows(RecognizerOutputException::class.java) { parse(first, cut, done).result() }
        assertThrows(RecognizerOutputException::class.java) { parse("""{"type":"words","position":1.0}""", done).result() }
    }

    @Test
    fun aWordWithoutAProbabilityCountsAsUnsure() {
        val words = parse(
            """{"type":"words","position":2.00,"words":[{"text":"acht","start":0.10,"end":0.50},{"text":"Uhr","start":0.50,"end":0.70,"p":null},{"text":"zehn","start":0.70,"end":0.90,"p":"NaN"}]}""",
            done
        ).result()
        assertTrue(words.toString(), words.size == 3 && words.all { it.confidence == ConfidenceLevel.SEHR_UNSICHER })
    }

    @Test
    fun aWordWithoutTimesStaysReadable() {
        val word = parse("""{"type":"words","position":2.00,"words":[{"text":" acht ","p":0.9},{"text":"  ","p":0.9}]}""", done).result().single()
        assertEquals(TranscriptWord("acht", null, null, 0.9f), word)
    }
}
