package dev.bitsbots.tldh.engine

import android.media.MediaCodec
import dev.bitsbots.tldh.device.RunVerdict
import dev.bitsbots.tldh.job.JobStorageException
import dev.bitsbots.tldh.transcription.DamagedModelException
import dev.bitsbots.tldh.transcription.ModelDownloadException
import dev.bitsbots.tldh.transcription.PhoneNotReadyException
import dev.bitsbots.tldh.transcription.RecognitionModel
import dev.bitsbots.tldh.transcription.RecognizerExitException
import dev.bitsbots.tldh.transcription.RecognizerOutputException
import dev.bitsbots.tldh.transcription.RecognizerTimeoutException
import dev.bitsbots.tldh.transcription.TestOutcome
import dev.bitsbots.tldh.transcription.isMemoryShort
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** Why a voice note is not done yet, in the user's words. [detail] is the technical reason for bug reports, one short line. */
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

    val NOT_READABLE = RunProblem(
        "Gerade nicht lesbar",
        "Deine offene Sprachnachricht ist noch da, aber tl;dh kann sie im Moment nicht vom Speicher des Handys lesen. Soll tl;dh es noch einmal versuchen?"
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
        val exit = causes.firstNotNullOfOrNull { it as? RecognizerExitException }
        val damaged = causes.firstNotNullOfOrNull { it as? DamagedModelException }
        causes.firstNotNullOfOrNull { it as? PhoneNotReadyException }?.let { return notReady(it) }
        val (headline, message) = when {
            damaged != null ->
                "Erkennung beschädigt" to "Die Dateien von „${damaged.model.qualityLabel}“ haben sich auf dem Handy verändert, deshalb konnte tl;dh nichts erkennen. Lade sie neu, dann geht es mit deiner Sprachnachricht weiter."
            causes.any { isStorageFull(it) } ->
                "Zu wenig Speicherplatz" to "Auf dem Handy ist nicht genug Speicher frei, um die Sprachnachricht zu verarbeiten. Gib etwas Platz frei und versuche es dann erneut."
            causes.any { it is JobStorageException } ->
                "Speichern nicht möglich" to "tl;dh konnte seine Arbeitsdaten nicht auf dem Handy ablegen. Prüfe den freien Speicherplatz und versuche es dann erneut."
            isMemoryShort(error) ->
                "Erkennung abgebrochen" to "Die Erkennung wurde beendet, wahrscheinlich war der Arbeitsspeicher knapp. Schließe andere Apps und versuche es dann erneut."
            causes.any { it is RecognizerTimeoutException } ->
                "Erkennung abgebrochen" to "Die Erkennung hat zu lange gedauert und wurde beendet. Lass tl;dh beim nächsten Versuch am besten geöffnet."
            exit != null || causes.any { it is RecognizerOutputException } ->
                "Erkennung abgebrochen" to "Die Spracherkennung wurde unerwartet beendet. Versuche es noch einmal."
            else ->
                "Das hat nicht geklappt" to "Beim Verarbeiten ist ein Fehler aufgetreten. Versuche es noch einmal."
        }
        return RunProblem(headline, message, technicalReason(error, causes))
    }

    /** Nothing went wrong here, so there is no technical reason either. */
    private fun notReady(reason: PhoneNotReadyException): RunProblem {
        val mode = "„${reason.model.qualityLabel}“"
        return when {
            reason.verdict == RunVerdict.WAIT_UNTIL_COOLER -> RunProblem(
                "Dein Handy ist noch zu warm",
                "tl;dh hat eine Viertelstunde gewartet, aber dein Handy ist nicht abgekühlt. Lass es eine Weile liegen, nicht in der Sonne und ohne Ladekabel, und versuche es dann erneut. Deine Sprachnachricht wartet so lange."
            )
            reason.verdict == RunVerdict.POWER_SAVE_MODE -> RunProblem(
                "Energiesparmodus ist an",
                "$mode braucht viel Energie und startet im Energiesparmodus nur, wenn du es ausdrücklich willst. Deine Sprachnachricht wartet so lange."
            )
            reason.model.needs.small -> RunProblem(
                "Gerade ist wenig Arbeitsspeicher frei",
                "Dein Handy hat im Moment kaum noch Platz für weitere Aufgaben. Schließe ein paar Apps und versuche es dann erneut. Deine Sprachnachricht wartet so lange."
            )
            else -> RunProblem(
                "Gerade ist wenig Arbeitsspeicher frei",
                "$mode startet jetzt nicht, damit dein Handy und deine anderen Apps flüssig bleiben. Schließe ein paar Apps und versuche es dann erneut. Deine Sprachnachricht wartet so lange."
            )
        }
    }

    /** A new recognition failed its test while a voice note waits for it. */
    fun testFailed(model: RecognitionModel, outcome: TestOutcome) = RunProblem(
        "Test nicht bestanden",
        "${testVerdict(model, outcome)} Nimm am besten eine andere. Deine Sprachnachricht wartet so lange."
    )

    /** One sentence on a failed test. */
    fun testVerdict(model: RecognitionModel, outcome: TestOutcome): String {
        val mode = "„${model.qualityLabel}“"
        return when (outcome) {
            TestOutcome.PASSED -> "$mode funktioniert auf diesem Handy."
            TestOutcome.WRONG -> "$mode hat auf diesem Handy einen einfachen Testsatz nicht verstanden."
            TestOutcome.CRASHED -> "$mode ist auf diesem Handy bei einem einfachen Testsatz abgebrochen."
            TestOutcome.TOO_SLOW -> "$mode ist für dieses Handy zu langsam."
        }
    }

    /** What went wrong with a model download, as one line for the setup, the settings and the start screen. */
    fun describeDownload(error: Throwable): String {
        val causes = causes(error)
        return when {
            causes.any { isStorageFull(it) } -> "Zu wenig Speicherplatz. Gib etwas Platz frei und versuche es dann erneut."
            error is ModelDownloadException -> error.message.orEmpty()
            causes.any { it is UnknownHostException || it is SocketException || it is SocketTimeoutException } ->
                "Keine Verbindung. Prüfe dein Internet und versuche es noch einmal."
            causes.any { it is IOException } -> "Der Download wurde unterbrochen. Versuche es noch einmal."
            else -> "Der Download hat nicht geklappt. Versuche es noch einmal."
        }
    }

    /**
     * Only tl;dh's own fixed texts and error codes. Messages of other errors can hold paths or pieces
     * of the transcript (a JSON error quotes its input), so those errors are named by their type.
     */
    private fun technicalReason(error: Throwable, causes: List<Throwable>): String? =
        causes.firstNotNullOfOrNull { cause ->
            when {
                cause is RecognizerExitException -> "Erkennung beendet, Code ${cause.exitCode}"
                cause is RecognizerTimeoutException || cause is RecognizerOutputException || cause is JobStorageException || cause is DamagedModelException -> cause.message
                cause is MediaCodec.CodecException -> "Audiodecoder, Code ${cause.errorCode}"
                isStorageFull(cause) -> "Speicher voll"
                else -> null
            }
        } ?: error.javaClass.simpleName.takeIf { it.isNotBlank() }

    /** Android and the JVM report a full disk only as text: ENOSPC/EDQUOT or their descriptions. */
    private fun isStorageFull(error: Throwable): Boolean {
        val text = error.message ?: return false
        return STORAGE_FULL.any { text.contains(it, ignoreCase = true) }
    }

    private fun causes(error: Throwable): List<Throwable> = generateSequence(error) { it.cause }.take(MAX_CAUSES).toList()

    private val STORAGE_FULL = listOf("ENOSPC", "EDQUOT", "No space left", "Not enough space", "quota exceeded")
    private val DECODER_BUSY = setOf(MediaCodec.CodecException.ERROR_INSUFFICIENT_RESOURCE, MediaCodec.CodecException.ERROR_RECLAIMED)
    private const val MAX_CAUSES = 8
}
