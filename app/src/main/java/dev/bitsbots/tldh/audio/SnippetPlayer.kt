package dev.bitsbots.tldh.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile

/**
 * Plays a slice of the session's prepared 16 kHz mono PCM16 file, so an uncertain word or a place without
 * text can be checked by ear without listening to the whole voice note. Call it on the main thread.
 */
class SnippetPlayer {
    private var track: AudioTrack? = null

    /**
     * Returns when the slice has been played; [onStarted] runs as soon as it is heard. Cancelling only
     * ends the waiting: call [stop] to end the sound.
     */
    suspend fun play(pcmFile: File, sampleRate: Int, startMs: Long, endMs: Long, paddingMs: Long, onStarted: () -> Unit) {
        val bytes = withContext(Dispatchers.IO) { readSlice(pcmFile, sampleRate, startMs - paddingMs, endMs + paddingMs) }
        if (bytes.isEmpty()) return
        stop()
        val durationMs = bytes.size * 1000L / (sampleRate * 2)
        // Android has only a few MB for sounds handed over at once, so longer ones are fed while they play.
        val fed = durationMs > MAX_AT_ONCE_MS
        val bufferBytes = if (fed) {
            maxOf(sampleRate * 2, AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT))
        } else {
            bytes.size
        }
        val newTrack = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setTransferMode(if (fed) AudioTrack.MODE_STREAM else AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(bufferBytes)
            .build()
        track = newTrack
        var written = write(newTrack, bytes, 0)
        newTrack.play()
        onStarted()
        val started = SystemClock.elapsedRealtime()
        while (fed && written < bytes.size) {
            delay(FEED_EVERY_MS)
            written += write(newTrack, bytes, written)
        }
        // Lets a fed track play what it still holds.
        if (fed) newTrack.stop()
        delay(started + durationMs + END_MS - SystemClock.elapsedRealtime())
        stop()
    }

    /** As much as the track takes right now. */
    private fun write(track: AudioTrack, bytes: ByteArray, from: Int): Int {
        val count = track.write(bytes, from, bytes.size - from, AudioTrack.WRITE_NON_BLOCKING)
        check(count >= 0) { "Playback failed: $count" }
        return count
    }

    fun stop() {
        track?.let { runCatching { it.stop() }; it.release() }
        track = null
    }

    private fun readSlice(pcmFile: File, sampleRate: Int, fromMs: Long, toMs: Long): ByteArray {
        if (!pcmFile.isFile) return ByteArray(0)
        val bytesPerMs = sampleRate * 2 / 1000.0
        RandomAccessFile(pcmFile, "r").use { file ->
            val start = ((fromMs.coerceAtLeast(0L) * bytesPerMs).toLong() and 1L.inv()).coerceAtMost(file.length())
            val end = ((toMs * bytesPerMs).toLong() and 1L.inv()).coerceIn(start, file.length())
            val buffer = ByteArray((end - start).toInt())
            file.seek(start)
            file.readFully(buffer)
            return buffer
        }
    }

    private companion object {
        const val MAX_AT_ONCE_MS = 10_000L
        const val FEED_EVERY_MS = 100L

        /** Until the last sound has left the speaker. */
        const val END_MS = 200L
    }
}
