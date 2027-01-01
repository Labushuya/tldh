package dev.bitsbots.tldh.audio

import android.media.AudioTrack
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowAudioTrack
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit

/** What reaches the speaker is exactly the part of the recording that was asked for. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SnippetPlayerTest {
    /** 40 s in which no two places are alike. */
    private val recording = ByteArray(40 * BYTES_PER_SECOND) { (it / 2 * 31 shr (it % 2 * 8)).toByte() }
    private val pcm = File.createTempFile("snippet", ".pcm").apply { deleteOnExit(); writeBytes(recording) }
    private val heard = ByteArrayOutputStream()
    private val listener = ShadowAudioTrack.OnAudioDataWrittenListener { _, bytes, _ -> heard.write(bytes) }
    private val player = SnippetPlayer()

    @Before
    fun listen() = ShadowAudioTrack.addAudioDataListener(listener)

    @After
    fun stopListening() {
        player.stop()
        ShadowAudioTrack.removeAudioDataListener(listener)
    }

    private fun play(startMs: Long, endMs: Long, paddingMs: Long): Job {
        var started = false
        val job = CoroutineScope(Dispatchers.Main.immediate).launch { player.play(pcm, 16_000, startMs, endMs, paddingMs) { started = true } }
        val limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!started && !job.isCompleted && System.nanoTime() < limit) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertTrue(started || job.isCompleted)
        return job
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)

    private fun part(fromMs: Int, toMs: Int) = recording.copyOfRange(fromMs * BYTES_PER_SECOND / 1000, toMs * BYTES_PER_SECOND / 1000)

    @Test
    fun aGapIsPlayedFromItsFirstToItsLastSound() {
        val job = play(2_000, 9_000, paddingMs = 0)
        assertArrayEquals(part(2_000, 9_000), heard.toByteArray())
        pass(6_900)
        assertTrue("ended too early", job.isActive)
        pass(500)
        assertTrue("still playing", job.isCompleted)
    }

    /** Takes half a second at a time, like a real track whose buffer is full. */
    @Implements(AudioTrack::class)
    class SlowAudioTrack : ShadowAudioTrack() {
        @Implementation
        override fun native_write_byte(audioData: ByteArray, offsetInBytes: Int, sizeInBytes: Int, format: Int, isBlocking: Boolean): Int =
            super.native_write_byte(audioData, offsetInBytes, minOf(sizeInBytes, BYTES_PER_SECOND / 2), format, isBlocking)
    }

    @Test
    @Config(shadows = [SlowAudioTrack::class])
    fun aLongGapIsPlayedCompletelyToo() {
        val job = play(5_000, 36_000, paddingMs = 0)
        pass(30_900)
        assertTrue("ended too early", job.isActive)
        pass(500)
        assertTrue("still playing", job.isCompleted)
        assertArrayEquals(part(5_000, 36_000), heard.toByteArray())
    }

    @Test
    fun aWordIsPlayedWithWhatIsSaidAroundIt() {
        play(1_000, 1_300, paddingMs = 600)
        assertArrayEquals(part(400, 1_900), heard.toByteArray())
    }

    @Test
    fun startAndEndOfTheRecordingAreTheLimits() {
        play(200, 500, paddingMs = 600)
        play(39_500, 41_000, paddingMs = 600)
        assertArrayEquals(part(0, 1_100) + part(38_900, 40_000), heard.toByteArray())
    }

    @Test
    fun nothingIsPlayedWithoutTheRecording() {
        pcm.delete()
        assertTrue(play(0, 1_000, paddingMs = 0).isCompleted)
        assertEquals(0, heard.size())
    }

    private companion object {
        const val BYTES_PER_SECOND = 32_000
    }
}
