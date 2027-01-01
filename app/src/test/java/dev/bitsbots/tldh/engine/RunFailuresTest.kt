package dev.bitsbots.tldh.engine

import dev.bitsbots.tldh.job.JobStorageException
import dev.bitsbots.tldh.transcription.WhisperExitException
import dev.bitsbots.tldh.transcription.WhisperTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.FileNotFoundException
import java.io.IOException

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
        assertTrue(RunFailures.describe(WhisperExitException(137, "x")).message.contains("Arbeitsspeicher"))
        assertFalse(RunFailures.describe(WhisperExitException(1, "x")).message.contains("Arbeitsspeicher"))
        assertTrue(RunFailures.describe(WhisperTimeoutException("x")).message.contains("zu lange"))
    }

    @Test
    fun unusableFilesAreNotTemporary() {
        assertFalse(RunFailures.isTemporary(IllegalStateException("Keine Audiospur gefunden.")))
        assertFalse(RunFailures.isTemporary(FileNotFoundException("content://gone")))
    }

    @Test
    fun technicalReasonIsKeptButShortened() {
        assertEquals("kaputt", RunFailures.describe(IllegalStateException("kaputt")).detail)
        assertEquals(240, RunFailures.describe(IllegalStateException("x".repeat(5_000))).detail!!.length)
        assertEquals(null, RunFailures.describe(IllegalStateException()).detail)
    }
}
