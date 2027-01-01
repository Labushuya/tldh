package dev.bitsbots.tldh.transcription

import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/** Made-up sounds as 16 kHz mono PCM16. Nothing here was ever recorded. */
internal object TestSounds {
    private const val RATE = 16_000

    /** Plays one sound after the other; each gets its length in milliseconds. */
    fun pcm(vararg sounds: Pair<Long, (Int) -> Double>): ByteArray {
        val samples = sounds.flatMap { (ms, sound) -> List((ms * RATE / 1000).toInt()) { sound(it) } }
        val bytes = ByteArray(samples.size * 2)
        samples.forEachIndexed { i, value ->
            val sample = (value.coerceIn(-1.0, 1.0) * 32_767).toInt()
            bytes[2 * i] = sample.toByte()
            bytes[2 * i + 1] = (sample shr 8).toByte()
        }
        return bytes
    }

    fun file(name: String, vararg sounds: Pair<Long, (Int) -> Double>): File =
        File.createTempFile(name, ".pcm").apply { deleteOnExit(); writeBytes(pcm(*sounds)) }

    /** A room without a voice: soft noise. */
    fun silence(): (Int) -> Double = noise(0.0005)

    /** Syllables of a voice whose pitch moves, five per second, with a short pause after every sixth. */
    fun voice(loudness: Double = 0.25): (Int) -> Double {
        var phase = 0.0
        return { i ->
            val t = i / RATE.toDouble()
            phase += (125 + 25 * sin(2 * PI * 0.7 * t)) / RATE
            val syllable = (t * 5).toInt()
            val within = t * 5 - syllable
            val open = if (syllable % 7 == 6 || within > 0.8) 0.0 else sin(PI * within / 0.8)
            loudness * open * tone(phase, 8) + 0.0005 * sin(i * 12.9898)
        }
    }

    /** Rumbling noise that swells and fades slowly. */
    fun wind(): (Int) -> Double {
        val noise = Random(1)
        var low = 0.0
        return { i ->
            low += 0.06 * (noise.nextDouble(-1.0, 1.0) - low)
            val t = i / RATE.toDouble()
            2.5 * low * (0.4 + 0.6 * abs(sin(2 * PI * 0.25 * t)))
        }
    }

    /** Chords that fade slowly, a new one every two seconds. */
    fun music(): (Int) -> Double = { i ->
        val t = i / RATE.toDouble()
        val chord = listOf(131.0, 165.0, 196.0, 262.0)
        0.12 * chord.sumOf { tone(it * t, 3) } * exp(-(t % 2) * 0.6)
    }

    /** As quick as syllables, but without a pitch. */
    fun clapping(): (Int) -> Double {
        val noise = Random(3)
        return { i -> noise.nextDouble(-1.0, 1.0) * 0.8 * exp(-((i * 5L) % RATE) / RATE.toDouble() * 3) }
    }

    /** Bursts of a high voice, as in "hahaha". */
    fun laughter(): (Int) -> Double = { i ->
        val t = i / RATE.toDouble()
        val within = (t * 4.5) % 1
        if (within > 0.6) 0.0 else 0.25 * sin(PI * within / 0.6) * tone(300 * t, 5)
    }

    private fun noise(loudness: Double): (Int) -> Double {
        val noise = Random(2)
        return { noise.nextDouble(-loudness, loudness) }
    }

    /** [cycles] of the lowest tone, with [overtones] above it. */
    private fun tone(cycles: Double, overtones: Int): Double = (1..overtones).sumOf { sin(2 * PI * it * cycles) / it }
}
