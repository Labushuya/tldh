package dev.bitsbots.tldh.engine

import dev.bitsbots.tldh.job.JobStorageException
import dev.bitsbots.tldh.transcription.ModelDownloadException
import dev.bitsbots.tldh.transcription.RecognizerExitException
import dev.bitsbots.tldh.transcription.RecognizerTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.FileNotFoundException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class RunFailuresTest {
    private val androidFullDisk = IOException("write failed: ENOSPC (No space left on device)")

    @Test
    fun fullStorageIsNamedAlsoWhenItIsTheCause() {
        listOf(androidFullDisk, JobStorageException("Auftrag konnte nicht gespeichert werden.", androidFullDisk)).forEach {
            assertEquals("Zu wenig Speicherplatz", RunFailures.describe(it).headline)
            assertTrue(RunFailures.isTemporary(it))
        }
    }

    @Test
    fun otherStorageErrorsAreNotCalledFullStorage() {
        val error = JobStorageException("Auftragsordner konnte nicht angelegt werden.")
        assertEquals("Speichern nicht möglich", RunFailures.describe(error).headline)
        assertTrue(RunFailures.isTemporary(error))
    }

    @Test
    fun endedWhisperSaysWhatToDo() {
        assertTrue(RunFailures.describe(RecognizerExitException(137, "x")).message.contains("Arbeitsspeicher"))
        assertFalse(RunFailures.describe(RecognizerExitException(1, "x")).message.contains("Arbeitsspeicher"))
        assertTrue(RunFailures.describe(RecognizerTimeoutException("x")).message.contains("zu lange"))
    }

    @Test
    fun aFailedDownloadSaysWhatToDoWithoutTechnicalText() {
        assertEquals("Zu wenig Speicherplatz. Gib etwas Platz frei und versuche es dann erneut.", RunFailures.describeDownload(androidFullDisk))
        listOf(UnknownHostException("huggingface.co"), ConnectException("x"), SocketTimeoutException("x"), SocketException("Software caused connection abort")).forEach {
            assertEquals("Keine Verbindung. Prüfe dein Internet und versuche es noch einmal.", RunFailures.describeDownload(it))
        }
        assertEquals("Der Download wurde unterbrochen. Versuche es noch einmal.", RunFailures.describeDownload(IOException("Download unvollständig (1 von 2 Byte).")))
        assertEquals("Eigener Text", RunFailures.describeDownload(ModelDownloadException("Eigener Text")))
        assertEquals("Der Download hat nicht geklappt. Versuche es noch einmal.", RunFailures.describeDownload(IllegalStateException("/data/user/0")))
    }

    @Test
    fun unusableFilesAreNotTemporary() {
        assertFalse(RunFailures.isTemporary(IllegalStateException("Keine Audiospur gefunden.")))
        assertFalse(RunFailures.isTemporary(FileNotFoundException("content://gone")))
    }

    @Test
    fun technicalReasonIsOneCleanLine() {
        fun reason(error: Throwable) = RunFailures.describe(error).detail

        assertEquals("Erkennung beendet, Code 137", reason(RecognizerExitException(137, WHISPER_OUTPUT)))
        assertEquals("Erkennung beendet, Code 1", reason(IllegalStateException(WHISPER_OUTPUT, RecognizerExitException(1, WHISPER_OUTPUT))))
        assertEquals("Zeitlimit", reason(RecognizerTimeoutException("Zeitlimit")))
        assertEquals("Auftrag konnte nicht gespeichert werden.", reason(JobStorageException("Auftrag konnte nicht gespeichert werden.", androidFullDisk)))
        assertEquals("Speicher voll", reason(androidFullDisk))
    }

    @Test
    fun technicalReasonNeverQuotesAForeignMessage() {
        // Paths, and JSON errors that repeat their input, which can be the transcript.
        assertEquals("FileNotFoundException", RunFailures.describe(FileNotFoundException("/data/user/0/app/no_backup/jobs/1/audio.pcm: open failed")).detail)
        assertEquals("IllegalStateException", RunFailures.describe(IllegalStateException("Unterminated string in {\"transcript\":\"Ich komme nicht")).detail)
    }

    private companion object {
        const val WHISPER_OUTPUT = "main: processing '/data/user/0/app/no_backup/jobs/1/tldh-whisper-2.wav' | whisper_print_progress_callback: progress =  69%"
    }
}
