package dev.bitsbots.tldh.ui

import dev.bitsbots.tldh.analysis.CorrectedText
import dev.bitsbots.tldh.analysis.TextPlace
import dev.bitsbots.tldh.analysis.TextUnit
import dev.bitsbots.tldh.analysis.TextVersion
import dev.bitsbots.tldh.job.CheckStop
import dev.bitsbots.tldh.transcription.SpeechGap
import dev.bitsbots.tldh.transcription.TranscriptWord
import dev.bitsbots.tldh.transcription.wordsBefore
import java.util.Locale

/** Where the audio came from: shared into tl;dh (WhatsApp) or picked with "Audiodatei öffnen". */
enum class AudioOrigin { SHARE, FILE }

/** A marked word inside a piece of text, as character offsets [start, end). */
data class MarkSpan(val start: Int, val end: Int, val strong: Boolean)

/** Pure text formatting for the screens, kept free of Android types so it is unit-testable. */
object UiText {
    private const val MAX_IGNORED_RISE_SECONDS = 10
    private val whatsAppName = Regex("""^(PTT|AUD)-\d{8}-WA\d+""", RegexOption.IGNORE_CASE)

    fun title(origin: AudioOrigin): String = when (origin) {
        AudioOrigin.SHARE -> "Sprachnachricht"
        AudioOrigin.FILE -> "Audiodatei"
    }

    fun sourceLabel(origin: AudioOrigin, displayName: String?): String {
        val name = displayName?.trim().orEmpty()
        if (whatsAppName.containsMatchIn(name) || name.contains("whatsapp", ignoreCase = true)) return "WhatsApp"
        if (origin == AudioOrigin.SHARE || name.isEmpty()) return if (origin == AudioOrigin.SHARE) "Geteilt" else "Datei"
        val base = name.substringBeforeLast('.', name)
        return if (base.length > 26) base.take(25).trimEnd() + "…" else base
    }

    fun subtitle(origin: AudioOrigin, displayName: String?, durationMs: Long?): String =
        listOfNotNull(sourceLabel(origin, displayName), duration(durationMs)).joinToString(" · ")

    /** "1:42 min", or null when the duration is unknown. */
    fun duration(ms: Long?): String? {
        if (ms == null || ms <= 0L) return null
        val seconds = (ms + 500L) / 1000L
        return "%d:%02d min".format(Locale.GERMANY, seconds / 60, seconds % 60)
    }

    /** "0:09" for snippet buttons and timestamps. */
    fun timestamp(ms: Long): String {
        val seconds = (ms.coerceAtLeast(0L)) / 1000L
        return "%d:%02d".format(Locale.GERMANY, seconds / 60, seconds % 60)
    }

    /** "0:42–1:03", whole seconds that contain all of the gap. */
    fun timeRange(gap: SpeechGap): String = "${timestamp(gap.startMs)}–${timestamp(gap.endMs + 999)}"

    /** "21 s" or "2:05 min" */
    fun gapLength(ms: Long): String {
        val seconds = ((ms + 500) / 1000).coerceAtLeast(1)
        return if (seconds < 60) "$seconds s" else "%d:%02d min".format(Locale.GERMANY, seconds / 60, seconds % 60)
    }

    /** Says first that the text has holes, when a lot of it is missing. */
    fun missingHint(gaps: List<SpeechGap>, hasText: Boolean): String =
        if (hasText) {
            "Nicht alles verstanden: Etwa ${gapLength(gaps.sumOf { it.durationMs })} fehlen. Die Zusammenfassung kann unvollständig sein."
        } else {
            "Hier wird gesprochen, aber nichts davon wurde verstanden."
        }

    /** The transcript for copying, with every place named where speech has no text. */
    fun transcriptWithGaps(transcript: String, words: List<TranscriptWord>, gaps: List<SpeechGap>): String {
        if (gaps.isEmpty()) return transcript
        val before = gaps.groupBy { it.wordsBefore(words) }
        return (0..words.size).flatMap { index ->
            before[index].orEmpty().map { "[${timeRange(it)} nicht verstanden]" } + listOfNotNull(words.getOrNull(index)?.text)
        }.joinToString(" ")
    }

    /** "in 21 s transkribiert" / "in 1:05 min transkribiert". */
    fun transcribedIn(ms: Long?): String? = tookTime(ms)?.let { "in $it transkribiert" }

    /** The same for the second pass. */
    fun checkedIn(ms: Long?): String? = tookTime(ms)?.let { "in $it genau geprüft" }

    private fun tookTime(ms: Long?): String? {
        if (ms == null || ms <= 0L) return null
        val seconds = ((ms + 500L) / 1000L).coerceAtLeast(1L)
        return if (seconds < 60) "$seconds s" else "%d:%02d min".format(Locale.GERMANY, seconds / 60, seconds % 60)
    }

    /** "„15 Uhr“", or what the accurate text may be missing. */
    fun understood(words: List<TranscriptWord>): String = if (words.isEmpty()) "Hier könnte etwas fehlen" else "„${quoted(words)}“"

    /** What the other recognition made of a place: that of "Schnell" unless the text of "Schnell" is the one on the screen. */
    fun otherUnderstood(words: List<TranscriptWord>, other: TextVersion = TextVersion.QUICK): String {
        val name = if (other == TextVersion.QUICK) "„Schnell“" else "„Genau“"
        return if (words.isEmpty()) "$name hat hier nichts verstanden." else "$name hat „${quoted(words)}“ verstanden."
    }

    private fun quoted(words: List<TranscriptWord>): String = quoted(words.joinToString(" ") { it.text })

    /** Short enough for a line or two, without the punctuation of the sentence it stands in. */
    fun quoted(text: String, maxChars: Int = 80): String {
        val clean = text.trim().trimEnd(',', '.', '!', '?', ';', ':', '…').trim('„', '“', '"')
        return if (clean.length <= maxChars) clean else clean.take(maxChars).trimEnd() + " …"
    }

    // --- What the user says about a place ---

    const val CONFIRMED = "Als richtig gemerkt."
    const val NOTHING_MISSING = "Gemerkt: Hier fehlt nichts."
    const val ACCEPTED = "Deine Korrektur ist übernommen."
    const val DECLINED = "Nicht übernommen. In der anderen Fassung bleibt sie."
    const val NOT_STORED = "Konnte nicht gespeichert werden. Vermutlich ist der Speicher voll."

    /** Right after the user has said that [said] is what is said at [place]. */
    fun changed(text: CorrectedText, place: TextPlace, said: String): String {
        val before = text.wordsIn(place).joinToString(" ") { it.text }
        return when {
            said == before -> if (said.isEmpty()) NOTHING_MISSING else CONFIRMED
            said.isEmpty() -> "„${quoted(before)}“ ist entfernt."
            before.isEmpty() -> "„${quoted(said)}“ ist ergänzt."
            // Only the punctuation, which is not quoted.
            quoted(before) == quoted(said) -> "Geändert."
            else -> "„${quoted(before)}“ ist jetzt „${quoted(said)}“."
        }
    }

    fun reset(text: CorrectedText, place: TextPlace): String =
        place.range.of(text.recognized).let { if (it.isEmpty()) "Zurückgesetzt." else "Hier steht wieder „${quoted(it)}“." }

    /** What a place of the user's is, and what was there before. */
    fun byUser(unit: TextUnit, recognized: List<TranscriptWord>): String {
        val before = unit.range.of(recognized)
        return when {
            !unit.changed -> "Von dir bestätigt."
            before.isEmpty() -> "Von dir ergänzt. Vorher fehlte hier Text."
            unit.shown.isEmpty -> "Von dir entfernt. Erkannt wurde „${quoted(before)}“."
            else -> "Von dir geändert. Erkannt wurde „${quoted(before)}“."
        }
    }

    /** A correction from the other text whose place here is not certain. */
    fun question(said: String, confirmed: Boolean): String = when {
        said.isEmpty() -> "Du hast hier etwas entfernt. Übernehmen?"
        confirmed -> "Von dir bestätigt: „${quoted(said)}“, übernehmen?"
        else -> "Deine Korrektur: „${quoted(said)}“, übernehmen?"
    }

    /** What is in the text where that correction may belong. */
    fun questionPlace(words: List<TranscriptWord>): String = if (words.isEmpty()) "Hier steht jetzt nichts." else "Hier steht jetzt „${quoted(words)}“."

    /** In the line at the top, while the user still has to decide. */
    fun openQuestions(count: Int): String = if (count == 1) "1 Korrektur offen" else "$count Korrekturen offen"

    /** "Wird genauer geprüft · 45 %" */
    fun checking(progress: Int): String = "Wird genauer geprüft · $progress %"

    fun differences(count: Int): String = when (count) {
        0 -> "Keine Unterschiede"
        1 -> "1 Unterschied"
        else -> "$count Unterschiede"
    }

    /** For somebody who still has the quick text on the screen: whether it is worth switching. */
    fun differencesFound(count: Int, critical: Int): String = when {
        critical == 0 -> differences(count)
        count == 1 -> "1 wichtiger Unterschied"
        else -> "${differences(count)}, davon $critical wichtig"
    }

    /** Why "Genau" did not check a text, or not to the end. */
    fun checkStopped(reason: CheckStop): String = when (reason) {
        CheckStop.MEMORY -> "Nicht genauer geprüft: Es war zu wenig Arbeitsspeicher frei."
        CheckStop.POWER_SAVE -> "Nicht genauer geprüft: Der Energiesparmodus war an."
        CheckStop.HEAT -> "Nicht genauer geprüft: Dein Handy war zu warm."
        CheckStop.INTERRUPTED -> "Die genaue Prüfung wurde zweimal unterbrochen."
        CheckStop.CANCELLED -> "Genaue Prüfung abgebrochen."
        CheckStop.DAMAGED -> "„Genau“ war beschädigt und ist gelöscht. Lade es in den Einstellungen neu."
        CheckStop.FAILED -> "Die genaue Prüfung hat nicht geklappt."
    }

    /** Why the settings do not offer some recognitions. */
    fun onlyForLargePhones(modes: List<String>): String =
        "${modes.joinToString(" und ") { "„$it“" }} gibt es nur für Handys mit mindestens 6 GB Arbeitsspeicher."

    /** How fast a recognition is here, as a sentence. */
    fun speed(msPerMinute: Long): String {
        val seconds = ((msPerMinute + 500L) / 1000L).coerceAtLeast(1L)
        // From 20 s on in steps of 5: the time is not more exact than that.
        val rounded = if (seconds < 20) seconds else (seconds + 2) / 5 * 5
        return "Dieses Handy braucht für 1 Minute Audio etwa " + when {
            rounded == 1L -> "1 Sekunde."
            rounded < 60 -> "$rounded Sekunden."
            rounded == 60L -> "1 Minute."
            else -> "%d:%02d Minuten.".format(Locale.GERMANY, rounded / 60, rounded % 60)
        }
    }

    /** Remaining seconds, extrapolated from the share already done; null while too early to say. */
    fun estimateRemainingSeconds(progress: Int, elapsedMs: Long): Int? {
        if (progress < 5 || progress >= 100 || elapsedMs < 1_500L) return null
        val remainingMs = elapsedMs * (100 - progress) / progress
        return ((remainingMs + 999L) / 1000L).toInt()
    }

    /**
     * The remaining time to show next. The speed differs from piece to piece; a small rise of the
     * estimate is left out, so the time does not jump up and down while it runs out.
     */
    fun steadyRemaining(shown: Int?, estimate: Int?): Int? =
        if (shown != null && estimate != null && estimate - shown in 1..MAX_IGNORED_RISE_SECONDS) shown else estimate

    /** @param checkFollows the text can be read then, but it is not the end of the work. */
    fun remainingText(seconds: Int?, checkFollows: Boolean = false): String = when {
        seconds == null -> "Läuft komplett auf deinem Handy."
        seconds <= 5 -> if (checkFollows) "Gleich kannst du lesen." else "Gleich fertig."
        seconds < 60 -> "Noch etwa ${roundTo5(seconds)} Sekunden."
        seconds < 90 -> "Noch etwa eine Minute."
        else -> "Noch etwa ${(seconds + 30) / 60} Minuten."
    }

    /** Percentage first, then the remaining time, short enough for one line in a narrow notification. */
    fun progressTitle(progress: Int, seconds: Int?, checkFollows: Boolean = false): String = when {
        progress >= 100 || (seconds != null && seconds <= 5) -> "$progress % · gleich ${if (checkFollows) "lesbar" else "fertig"}"
        seconds == null -> "$progress % transkribiert"
        seconds < 60 -> "$progress % · noch etwa ${roundTo5(seconds)} s"
        else -> "$progress % · noch etwa ${(seconds + 30) / 60} min"
    }

    private fun roundTo5(seconds: Int): Int = maxOf(5, ((seconds + 2) / 5) * 5)

    /** The tail of the live transcript, so the newest words stay visible. */
    fun livePreview(text: String, maxChars: Int = 220): String {
        val clean = text.replace(Regex("\\s+"), " ").trim()
        if (clean.length <= maxChars) return clean
        val tail = clean.takeLast(maxChars)
        val cut = tail.indexOf(' ').takeIf { it in 0..30 } ?: 0
        return "… " + tail.substring(cut).trimStart()
    }

    /** Offsets of [word] (edge punctuation ignored) as a whole word inside [text], or null. */
    fun findWord(text: String, word: String, from: Int = 0, to: Int = text.length): IntRange? {
        val needle = word.trim().trim { !it.isLetterOrDigit() && it != '€' && it != '%' }
        if (needle.isEmpty()) return null
        var index = text.indexOf(needle, startIndex = from.coerceAtLeast(0))
        while (index >= 0 && index + needle.length <= to) {
            val before = text.getOrNull(index - 1)
            val after = text.getOrNull(index + needle.length)
            val wholeWord = (before == null || !before.isLetterOrDigit()) && (after == null || !after.isLetterOrDigit())
            if (wholeWord) return index until index + needle.length
            index = text.indexOf(needle, startIndex = index + 1)
        }
        return null
    }

    /**
     * Marks uncertain critical words inside the TL;DR. The TL;DR is made of verbatim transcript
     * sentences, so a check's word is marked where its sentence appears in the TL;DR.
     */
    fun marksIn(text: String, checks: List<Triple<String, String, Boolean>>): List<MarkSpan> =
        checks.mapNotNull { (sentence, word, strong) ->
            val sentenceStart = text.indexOf(sentence.trim()).takeIf { it >= 0 } ?: return@mapNotNull null
            findWord(text, word, sentenceStart, sentenceStart + sentence.trim().length)?.let { MarkSpan(it.first, it.last + 1, strong) }
        }.distinctBy { it.start }.sortedBy { it.start }
}
