package dev.bitsbots.tldh.engine

import android.media.MediaCodec
import dev.bitsbots.tldh.job.JobStorageException
import dev.bitsbots.tldh.transcription.WhisperExitException
import dev.bitsbots.tldh.transcription.WhisperTimeoutException

/** Why a voice note is not done yet, in the user's words. [detail] is the technical reason for bug reports. */
data class RunProblem(val headline: String, val message: String, val detail: String? = null)

/** Turns errors into a decision (is another attempt worth it?) and into text. No file or UI access. */
object RunFailures {
    val INTERRUPTED = RunProblem(
        "Sprachnachricht unterbrochen",
        "Die Erkennung wurde mehrmals unterbrochen, bevor sie fertig war. Soll tl;dh es noch einmal versuchen?"
    )
    val RESULT_NOT_SHOWN = RunProblem(
        "Ergebnis nicht angezeigt",
        "Die Sprachnachricht ist fertig erkannt, aber das Ergebnis ließ sich nicht anzeigen. Soll tl;dh es noch einmal versuchen?"
    )

    /**
     * Whether the same audio can still work although its working copy could not be made. False means
     * the file itself is the problem: rejected, unreadable or not decodable.
     */
    fun isTemporary(error: Throwable): Boolean = causes(error).any { cause ->
        cause is JobStorageException || cause is OutOfMemoryError || isStorageFull(cause) ||
            (cause is MediaCodec.CodecException && (cause.isTransient || cause.errorCode in DECODER_BUSY))
    }

    fun describe(error: Throwable): RunProblem {
        val causes = causes(error)
        val whisperExit = causes.firstNotNullOfOrNull { it as? WhisperExitException }
        val (headline, message) = when {
            causes.any { isStorageFull(it) } ->
                "Zu wenig Speicherplatz" to "Auf dem Handy ist nicht genug Speicher frei, um die Sprachnachricht zu verarbeiten. Gib etwas Platz frei und versuche es dann erneut."
            causes.any { it is JobStorageException } ->
                "Speichern nicht möglich" to "tl;dh konnte seine Arbeitsdaten nicht auf dem Handy ablegen. Prüfe den freien Speicherplatz und versuche es dann erneut."
            causes.any { it is OutOfMemoryError } || whisperExit?.exitCode == EXIT_SIGKILL ->
                "Erkennung abgebrochen" to "Die Erkennung wurde beendet, wahrscheinlich war der Arbeitsspeicher knapp. Schließe andere Apps und versuche es dann erneut."
            causes.any { it is WhisperTimeoutException } ->
                "Erkennung abgebrochen" to "Die Erkennung hat zu lange gedauert und wurde beendet. Lass tl;dh beim nächsten Versuch am besten geöffnet."
            whisperExit != null ->
                "Erkennung abgebrochen" to "Die Spracherkennung wurde unerwartet beendet. Versuche es noch einmal."
            else ->
                "Das hat nicht geklappt" to "Beim Verarbeiten ist ein Fehler aufgetreten. Versuche es noch einmal."
        }
        return RunProblem(headline, message, error.message?.takeIf { it.isNotBlank() }?.take(MAX_DETAIL_CHARS))
    }

    /** Android and the JVM report a full disk only as text: ENOSPC/EDQUOT or their descriptions. */
    private fun isStorageFull(error: Throwable): Boolean {
        val text = error.message ?: return false
        return STORAGE_FULL.any { text.contains(it, ignoreCase = true) }
    }

    private fun causes(error: Throwable): List<Throwable> = generateSequence(error) { it.cause }.take(MAX_CAUSES).toList()

    private val STORAGE_FULL = listOf("ENOSPC", "EDQUOT", "No space left", "Not enough space", "quota exceeded")
    private val DECODER_BUSY = setOf(MediaCodec.CodecException.ERROR_INSUFFICIENT_RESOURCE, MediaCodec.CodecException.ERROR_RECLAIMED)

    /** 128 + SIGKILL: Android ended the process, usually because memory ran out. */
    private const val EXIT_SIGKILL = 137
    private const val MAX_CAUSES = 8
    private const val MAX_DETAIL_CHARS = 240
}
