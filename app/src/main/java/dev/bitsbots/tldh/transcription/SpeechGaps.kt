package dev.bitsbots.tldh.transcription

import java.io.BufferedInputStream
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.log10
import kotlin.math.sqrt

/** A stretch of the recording. */
data class TimeSpan(val startMs: Long, val endMs: Long) {
    val durationMs: Long get() = endMs - startMs
}

/** A stretch in which somebody speaks, but the recognition wrote no words. */
typealias SpeechGap = TimeSpan

/**
 * How many words come before this gap; that is its place in the transcript. A gap begins where the word before it
 * ends, and that can be where this word begins: some words have no length.
 */
fun SpeechGap.wordsBefore(words: List<TranscriptWord>): Int =
    words.indexOfFirst { (it.startMs ?: -1L) > startMs }.takeIf { it >= 0 } ?: words.size

/**
 * Finds speech the recognition left out, for every recognizer the same way: from the audio, the times of
 * the words and, if the recognizer has one, its own voice detection.
 *
 * Between two words (and before the first, after the last) it adds up what sounds like speech. Parts
 * further apart than [JOIN_MS] are looked at one by one. A part is a gap if it holds at least
 * [MIN_SPEECH_MS] ([find]'s minSpeechMs)
 * - of speech according to the recognizer's voice detection, or
 * - of sound about as loud as the recognized words that is voiced and changes as quickly as speech. Wind
 *   and noise are not voiced, music holds its level. Where there is a voice detection, it must have heard
 *   at least some speech there, too.
 *
 * The limit of 1.5 s lets pauses, breathing and dragged word ends pass. [findPossible] also takes shorter parts,
 * which are more often nothing. docs/architecture.md has numbers.
 */
object SpeechGaps {
    const val MIN_SPEECH_MS = 1_500L

    /** From here on something *may* be missing, see [findPossible]. */
    const val MIN_POSSIBLE_MS = 900L
    private const val JOIN_MS = 2_000L

    /** Kept on both sides of a gap, so the first and last sound are heard when it is played. */
    private const val MARGIN_MS = 200L

    /** Speech the voice detection must have heard for the loudness to count. */
    private const val MIN_CONFIRMED_MS = 500L

    /** Recognizers stretch a word over the pause after it; longer than this no word is spoken. */
    private const val WORD_MAX_MS = 800L
    private const val WORD_MAX_MS_PER_LETTER = 150L

    private const val SAMPLE_RATE = 16_000
    private const val FRAME = 512
    private const val FRAME_MS = 32L

    /** Loud: at most this far (dB) below the recognized words, and above the background. */
    private const val BELOW_SPEECH = 12f
    private const val ABOVE_BACKGROUND = 6f
    private const val QUIETEST = -50f

    /** Share of the loud frames that must be voiced, and of the steps between frames that change by [STEP] dB. */
    private const val MIN_VOICED = 0.45f
    private const val MIN_STEPS = 0.30f
    private const val STEP = 3f

    /** From this summed up length, or this share of the recording, the summary can miss something important. */
    private const val MUCH_MS = 10_000L
    private const val MUCH_SHARE = 0.10

    /** True if so much is missing that the result should say so first. */
    fun isMuch(gaps: List<SpeechGap>, audioMs: Long): Boolean {
        val missing = gaps.sumOf { it.durationMs }
        return missing >= MUCH_MS || (missing > 0 && missing >= audioMs * MUCH_SHARE)
    }

    /**
     * Places so short that they are only hinted at: the same rule with [MIN_POSSIBLE_MS], without what overlaps one of
     * the [clear] gaps. Blocking: call from Dispatchers.IO.
     */
    fun findPossible(pcmFile: File, sampleRate: Int, result: RecognitionResult, clear: List<SpeechGap>): List<SpeechGap> =
        find(pcmFile, sampleRate, result, MIN_POSSIBLE_MS).filterNot { place -> clear.any { it.startMs < place.endMs && place.startMs < it.endMs } }

    /** What [result] leaves out of the recording in [pcmFile]. Blocking: call from Dispatchers.IO. */
    fun find(pcmFile: File, sampleRate: Int, result: RecognitionResult, minSpeechMs: Long = MIN_SPEECH_MS): List<SpeechGap> {
        require(sampleRate == SAMPLE_RATE) { "16 kHz expected." }
        val spoken = result.words.mapNotNull { word -> spanOf(word) }.sortedBy { it.startMs }
        // Text without times: nobody can tell where something is missing.
        if (spoken.isEmpty() && result.transcript.isNotBlank()) return emptyList()
        val levels = levels(pcmFile)
        if (levels.isEmpty()) return emptyList()
        val audioMs = levels.size * FRAME_MS
        val limit = loudFrom(levels, spoken)
        val heard = result.speech?.let { spans -> BooleanArray(levels.size).also { flags -> spans.forEach { mark(flags, it) } } }

        val gaps = mutableListOf<SpeechGap>()
        RandomAccessFile(pcmFile, "r").use { pcm ->
            var from = 0L
            (spoken + TimeSpan(audioMs, audioMs)).forEach { word ->
                if (word.startMs - from >= minSpeechMs) {
                    val frames = frameFrom(from) until (word.startMs / FRAME_MS).toInt().coerceAtMost(levels.size)
                    parts(frames) { levels[it] >= limit || heard?.get(it) == true }
                        .filter { isSpeech(pcm, it, levels, limit, heard, minSpeechMs) }
                        .mapTo(gaps) { part ->
                            SpeechGap(
                                maxOf(from, part.first * FRAME_MS - MARGIN_MS),
                                minOf(word.startMs, (part.last + 1) * FRAME_MS + MARGIN_MS)
                            )
                        }
                }
                from = maxOf(from, word.endMs)
            }
        }
        return gaps
    }

    private fun spanOf(word: TranscriptWord): TimeSpan? {
        val start = word.startMs ?: return null
        val longest = WORD_MAX_MS + WORD_MAX_MS_PER_LETTER * word.text.count { it.isLetterOrDigit() }
        return TimeSpan(start, (word.endMs ?: start).coerceIn(start, start + longest))
    }

    private fun frameFrom(ms: Long): Int = ceil(ms / FRAME_MS.toDouble()).toInt()

    private fun mark(flags: BooleanArray, span: TimeSpan) {
        for (i in frameFrom(span.startMs).coerceAtLeast(0) until frameFrom(span.endMs).coerceAtMost(flags.size)) flags[i] = true
    }

    /** The active frames, from the first to the last one of each part; quiet up to [JOIN_MS] belongs to a part. */
    private fun parts(frames: IntRange, active: (Int) -> Boolean): List<IntRange> {
        val parts = mutableListOf<IntRange>()
        frames.filter(active).forEach { frame ->
            val last = parts.lastOrNull()
            if (last != null && (frame - last.last) * FRAME_MS <= JOIN_MS) parts[parts.lastIndex] = last.first..frame else parts += frame..frame
        }
        return parts
    }

    private fun isSpeech(pcm: RandomAccessFile, part: IntRange, levels: FloatArray, limit: Float, heard: BooleanArray?, minSpeechMs: Long): Boolean {
        val heardMs = heard?.let { flags -> part.count { flags[it] } * FRAME_MS }
        if (heardMs != null && heardMs >= minSpeechMs) return true
        val loud = part.filter { levels[it] >= limit }
        if (loud.size * FRAME_MS < minSpeechMs || (heardMs != null && heardMs < MIN_CONFIRMED_MS)) return false
        val steps = (part.first until part.last).count { abs(levels[it + 1] - levels[it]) > STEP }
        return steps >= MIN_STEPS * (part.last - part.first) && loud.count { Voicing.isVoiced(pcm, it * FRAME) } >= MIN_VOICED * loud.size
    }

    /** Loudness in dB of full scale per [FRAME]. */
    private fun levels(pcmFile: File): FloatArray {
        val levels = FloatArray((pcmFile.length() / 2 / FRAME).toInt())
        val bytes = ByteArray(FRAME * 2)
        BufferedInputStream(pcmFile.inputStream(), 64 * 1024).use { input ->
            for (i in levels.indices) {
                var filled = 0
                while (filled < bytes.size) {
                    val read = input.read(bytes, filled, bytes.size - filled)
                    if (read < 0) return levels.copyOf(i)
                    filled += read
                }
                var sum = 0.0
                for (k in 0 until FRAME) sum += sample(bytes, k).let { it * it }
                levels[i] = (10 * log10(sum / FRAME + 1e-12)).toFloat()
            }
        }
        return levels
    }

    private fun loudFrom(levels: FloatArray, spoken: List<TimeSpan>): Float {
        val inWords = BooleanArray(levels.size).also { flags -> spoken.forEach { mark(flags, it) } }
        val speech = levels.filterIndexed { i, _ -> inWords[i] }.sorted()
        val all = levels.sorted()
        // Without any word, the louder part of the recording is the best guess.
        val reference = if (speech.isNotEmpty()) speech[speech.size / 2] else all[all.size * 9 / 10]
        return maxOf(reference - BELOW_SPEECH, all[all.size / 10] + ABOVE_BACKGROUND, QUIETEST)
    }

    internal fun sample(bytes: ByteArray, index: Int): Double =
        ((bytes[2 * index + 1].toInt() shl 8) or (bytes[2 * index].toInt() and 0xFF)) / 32768.0
}

/** Whether a sound has a pitch in the range of voices: it then resembles itself a few milliseconds later. */
private object Voicing {
    private const val WINDOW = 256

    /** 400 down to 75 Hz at 8 kHz. */
    private val periods = 20 until 107
    private const val MIN_SIMILARITY = 0.5

    fun isVoiced(pcm: RandomAccessFile, firstSample: Int): Boolean {
        val count = WINDOW + periods.last
        val bytes = ByteArray(4 * count + 4)
        val position = firstSample * 2L
        if (position + bytes.size > pcm.length()) return false
        pcm.seek(position)
        pcm.readFully(bytes)
        // Differences instead of the signal take out the rumble of wind; every second one is enough.
        val x = DoubleArray(count) { SpeechGaps.sample(bytes, 2 * it + 2) - SpeechGaps.sample(bytes, 2 * it) }
        val own = (0 until WINDOW).sumOf { x[it] * x[it] }
        return periods.any { period ->
            var product = 0.0
            var energy = 0.0
            for (i in 0 until WINDOW) {
                product += x[i] * x[i + period]
                energy += x[i + period] * x[i + period]
            }
            product > MIN_SIMILARITY * sqrt(own * energy)
        }
    }
}
