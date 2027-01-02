package dev.bitsbots.tldh.transcription

import dev.bitsbots.tldh.transcription.TestSounds.clapping
import dev.bitsbots.tldh.transcription.TestSounds.laughter
import dev.bitsbots.tldh.transcription.TestSounds.music
import dev.bitsbots.tldh.transcription.TestSounds.silence
import dev.bitsbots.tldh.transcription.TestSounds.voice
import dev.bitsbots.tldh.transcription.TestSounds.wind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Speech without words is found, everything else is not taken for it. All sounds and words are made up. */
class SpeechGapsTest {
    /** Words without a pause between them, each 250 ms. */
    private fun words(vararg spans: LongRange) = spans.flatMap { span ->
        (span.first until span.last step 250).map { TranscriptWord("Wort", it, it + 250, 0.9f) }
    }

    /** With [speech], as with TinyASR; without it, as with Whisper. */
    private fun find(words: List<TranscriptWord>, speech: List<TimeSpan>?, vararg sounds: Pair<Long, (Int) -> Double>) =
        SpeechGaps.find(
            TestSounds.file("gaps", *sounds),
            16_000,
            RecognitionResult(words.joinToString(" ") { it.text }, words, elapsedMs = 1, speech = speech)
        )

    private fun assertGaps(expected: List<LongRange>, gaps: List<SpeechGap>) {
        assertEquals("$gaps", expected.size, gaps.size)
        expected.zip(gaps).forEach { (span, gap) ->
            assertEquals("start of $gap", span.first.toDouble(), gap.startMs.toDouble(), 300.0)
            assertEquals("end of $gap", span.last.toDouble(), gap.endMs.toDouble(), 300.0)
        }
    }

    /** Both with a voice detection that hears all of the speech and without any. */
    private fun assertGapsEitherWay(expected: List<LongRange>, words: List<TranscriptWord>, speech: List<TimeSpan>, vararg sounds: Pair<Long, (Int) -> Double>) {
        assertGaps(expected, find(words, speech, *sounds))
        assertGaps(expected, find(words, null, *sounds))
    }

    private val tenSeconds = listOf(TimeSpan(0, 10_000))

    @Test
    fun missingAtTheStart() = assertGapsEitherWay(listOf(0L..4_000), words(4_000L..10_000), tenSeconds, 10_000L to voice())

    @Test
    fun missingInTheMiddle() = assertGapsEitherWay(listOf(3_000L..7_000), words(0L..3_000, 7_000L..10_000), tenSeconds, 10_000L to voice())

    @Test
    fun missingAtTheEnd() = assertGapsEitherWay(listOf(6_000L..10_000), words(0L..6_000), tenSeconds, 10_000L to voice())

    @Test
    fun missingInSeveralPlaces() = assertGapsEitherWay(
        listOf(0L..2_500, 5_000L..8_000, 12_000L..16_000),
        words(2_500L..5_000, 8_000L..12_000),
        listOf(TimeSpan(0, 16_000)),
        16_000L to voice()
    )

    @Test
    fun nothingIsMissing() = assertGapsEitherWay(emptyList(), words(0L..10_000), tenSeconds, 10_000L to voice())

    @Test
    fun silenceIsNoGapAtTheStartInTheMiddleAndAtTheEnd() = assertGapsEitherWay(
        emptyList(),
        words(5_000L..8_000, 14_000L..17_000),
        listOf(TimeSpan(5_000, 8_000), TimeSpan(14_000, 17_000)),
        5_000L to silence(), 3_000L to voice(), 6_000L to silence(), 3_000L to voice(), 5_000L to silence()
    )

    @Test
    fun pausesAndDraggedWordEndsAreNoGap() = assertGapsEitherWay(
        emptyList(),
        words(0L..3_000, 5_200L..8_000),
        listOf(TimeSpan(0, 4_000), TimeSpan(5_200, 8_000)),
        4_000L to voice(), 1_200L to silence(), 2_800L to voice()
    )

    @Test
    fun windMusicClappingAndLaughterAreNoGapIfTheVoiceDetectionHearsNoSpeech() = listOf(wind(), music(), clapping(), laughter()).forEach { sound ->
        assertGaps(
            emptyList(),
            find(words(0L..4_000), listOf(TimeSpan(0, 4_000)), 4_000L to voice(), 8_000L to sound)
        )
    }

    @Test
    fun windMusicAndClappingAreNoGapWithoutAVoiceDetectionEither() = listOf(wind(), music(), clapping()).forEach { sound ->
        assertGaps(emptyList(), find(words(0L..4_000), null, 4_000L to voice(), 8_000L to sound))
    }

    /** The synthetic voice of the smoke test: clearly loud, but the detection heard only parts of it. */
    @Test
    fun speechThatTheVoiceDetectionHardlyHearsIsFoundByItsLoudness() = assertGaps(
        listOf(3_000L..7_000),
        find(words(0L..3_000, 7_000L..10_000), listOf(TimeSpan(0, 3_000), TimeSpan(4_000, 4_600), TimeSpan(7_000, 10_000)), 10_000L to voice())
    )

    /** Somebody in the background: the recognized words are much louder. */
    @Test
    fun quietSpeechIsFoundByTheVoiceDetection() = assertGaps(
        listOf(3_000L..7_000),
        find(words(0L..3_000, 7_000L..10_000), tenSeconds, 3_000L to voice(), 4_000L to voice(0.01), 3_000L to voice())
    )

    @Test
    fun aGapIsOnlyThePartWithSpeechAndNotTheSilenceAroundIt() = assertGapsEitherWay(
        listOf(8_000L..11_000),
        words(0L..3_000, 16_000L..18_000),
        listOf(TimeSpan(0, 3_000), TimeSpan(8_000, 11_000), TimeSpan(16_000, 18_000)),
        3_000L to voice(), 5_000L to silence(), 3_000L to voice(), 5_000L to silence(), 2_000L to voice()
    )

    @Test
    fun farApartSoundsDoNotAddUpToAGap() = assertGapsEitherWay(
        emptyList(),
        words(0L..3_000),
        listOf(TimeSpan(0, 3_000), TimeSpan(6_000, 6_800), TimeSpan(9_800, 10_600), TimeSpan(13_600, 14_400)),
        3_000L to voice(), 3_000L to silence(), 800L to voice(), 3_000L to silence(), 800L to voice(), 3_000L to silence(), 800L to voice(), 2_000L to silence()
    )

    /** Whisper gives the word before a gap the whole time until the next one. */
    @Test
    fun aWordStretchedOverMissingSpeechDoesNotHideIt() {
        val stretched = words(0L..3_000) + TranscriptWord("ja", 3_000, 9_000, 0.9f) + words(9_000L..10_000)
        assertGaps(listOf(4_100L..9_000), find(stretched, null, 10_000L to voice()))
    }

    @Test
    fun gapsNeverReachIntoWords() {
        val gap = find(words(0L..3_000, 7_000L..10_000), tenSeconds, 10_000L to voice()).single()
        assertTrue("$gap", gap.startMs >= 3_000 && gap.endMs <= 7_000)
    }

    @Test
    fun speechWithoutASingleWordIsOneGapAndSilenceIsNone() {
        assertGapsEitherWay(listOf(0L..6_000), emptyList(), listOf(TimeSpan(0, 6_000)), 6_000L to voice())
        assertGapsEitherWay(emptyList(), emptyList(), emptyList(), 6_000L to silence())
        assertGapsEitherWay(emptyList(), emptyList(), emptyList(), 10L to silence())
    }

    /** Words, [missingMs] of speech without any, words again: what is found as missing and as possibly missing. */
    private fun degrees(missingMs: Long, speech: Boolean): Pair<List<SpeechGap>, List<SpeechGap>> {
        val end = 6_000 + missingMs
        val pcm = TestSounds.file("gaps", end to voice())
        val words = words(0L..3_000, 3_000 + missingMs..end)
        val result = RecognitionResult(words.joinToString(" ") { it.text }, words, elapsedMs = 1, speech = listOf(TimeSpan(0, end)).takeIf { speech })
        val clear = SpeechGaps.find(pcm, 16_000, result)
        return clear to SpeechGaps.findPossible(pcm, 16_000, result, clear)
    }

    @Test
    fun aShortPlaceIsOnlyHintedAtAndALongOneIsNotNamedTwice() = listOf(true, false).forEach { speech ->
        degrees(500, speech).let { (clear, possible) -> assertEquals("$clear $possible", 0 to 0, clear.size to possible.size) }
        // Without a voice detection only the loud part of the syllables counts, so it takes a little longer.
        val short = if (speech) 1_250L else 1_900L
        degrees(short, speech).let { (clear, possible) ->
            assertGaps(emptyList(), clear)
            assertGaps(listOf(3_000L..3_000 + short), possible)
        }
        degrees(4_000, speech).let { (clear, possible) ->
            assertGaps(listOf(3_000L..7_000), clear)
            assertGaps(emptyList(), possible)
        }
    }

    @Test
    fun silenceWindAndMusicAreNoPossibleGapEither() = listOf(silence(), wind(), music(), clapping()).forEach { sound ->
        val pcm = TestSounds.file("gaps", 4_000L to voice(), 1_300L to sound, 3_000L to voice())
        val words = words(0L..4_000, 5_300L..8_300)
        listOf(null, listOf(TimeSpan(0, 4_000), TimeSpan(5_300, 8_300))).forEach { speech ->
            val result = RecognitionResult(words.joinToString(" ") { it.text }, words, elapsedMs = 1, speech = speech)
            assertGaps(emptyList(), SpeechGaps.findPossible(pcm, 16_000, result, emptyList()))
        }
    }

    @Test
    fun textWithoutWordTimesIsLeftAlone() {
        val pcm = TestSounds.file("gaps", 6_000L to voice())
        assertGaps(emptyList(), SpeechGaps.find(pcm, 16_000, RecognitionResult("Hallo Welt", emptyList(), 1)))
        assertGaps(emptyList(), SpeechGaps.find(pcm, 16_000, RecognitionResult("Hallo", listOf(TranscriptWord("Hallo", null, null, 0.9f)), 1)))
    }

    @Test
    fun placeInTheTranscriptIsTheNumberOfWordsBefore() {
        val words = words(1_000L..2_000, 6_000L..7_000)
        assertEquals(listOf(0, 4, 8), listOf(0L, 2_000L, 7_000L).map { SpeechGap(it, it + 1_000).wordsBefore(words) })
        // In the middle of a stretched word, it comes after it.
        assertEquals(1, SpeechGap(1_200, 2_000).wordsBefore(words))
        // A word without length ends where it begins, and there the gap begins.
        val point = words(1_000L..2_000) + TranscriptWord("ja", 2_000, 2_000, 0.9f) + words(6_000L..7_000)
        assertEquals(5, SpeechGap(2_000, 6_000).wordsBefore(point))
    }

    @Test
    fun muchIsTenSecondsOrATenthOfTheRecording() {
        assertFalse(SpeechGaps.isMuch(emptyList(), 0))
        assertFalse(SpeechGaps.isMuch(listOf(SpeechGap(0, 9_000)), 300_000))
        assertTrue(SpeechGaps.isMuch(listOf(SpeechGap(0, 5_000), SpeechGap(20_000, 25_000)), 300_000))
        assertFalse(SpeechGaps.isMuch(listOf(SpeechGap(0, 2_900)), 30_000))
        assertTrue(SpeechGaps.isMuch(listOf(SpeechGap(0, 3_000)), 30_000))
    }
}
