package dev.bitsbots.tldhbench.compare

import java.util.Locale

/** The user's verdict on one difference after listening to it. */
enum class Verdict(val label: String) {
    LEFT("TinyASR"),
    RIGHT("Whisper"),
    NEITHER("Keiner"),
    SAME("Egal")
}

data class CompareResult(
    val language: CompareLanguage,
    val audioMs: Long,
    val tiny: EngineRun,
    /** The same model with two threads, timed only: it needs fewer fast cores. */
    val tinyTwoThreadsMs: Long?,
    val whisper: EngineRun,
    val diff: DiffResult,
    val device: String,
    val appVersion: String
)

object CompareReport {
    /**
     * Numbers only by default. The words of a voice note leave the app only when the user asks for
     * [withText], because the report is meant to be pasted somewhere else.
     */
    fun text(result: CompareResult, verdicts: Map<Int, Verdict>, withText: Boolean): String = buildString {
        appendLine("tl;dh STT Bench ${result.appVersion} · Schnellvergleich · ${result.language.label}")
        appendLine("Gerät: ${result.device}")
        appendLine("Audio: ${seconds(result.audioMs)}")
        appendLine(engine(result.tiny, result.audioMs))
        result.tinyTwoThreadsMs?.let { appendLine("TinyASR mit 2 Threads: ${seconds(it)}") }
        appendLine(engine(result.whisper, result.audioMs))
        appendLine("Übereinstimmung: ${percent(result.diff.agreement)} · Unterschiede: ${result.diff.differences.size}")
        val counts = Verdict.entries.associateWith { verdict -> verdicts.values.count { it == verdict } }
        appendLine("Bewertet: ${verdicts.size} · " + counts.entries.joinToString(" · ") { "${it.key.label} ${it.value}" })
        if (withText) {
            result.diff.differences.forEachIndexed { index, difference ->
                appendLine(
                    "${index + 1}. [${clock(difference.startMs)}] … ${difference.before} [TinyASR: ${side(difference.left)} | Whisper: ${side(difference.right)}] ${difference.after} …" +
                        (verdicts[index]?.let { " → ${it.label}" } ?: "")
                )
            }
        }
    }.trimEnd()

    fun side(words: List<CompareWord>): String = if (words.isEmpty()) "(nichts)" else words.joinToString(" ") { it.text }

    fun clock(ms: Long): String = "%d:%02d".format(ms / 60_000, ms / 1000 % 60)

    fun seconds(ms: Long): String = "%.1f s".format(Locale.GERMANY, ms / 1000.0)

    private fun engine(run: EngineRun, audioMs: Long): String =
        "${run.name}: ${seconds(run.wallMs)}" +
            (run.speed(audioMs)?.let { " · %.1f× Echtzeit".format(Locale.GERMANY, it) } ?: "") +
            " · ${run.threads} Threads · ${run.words.size} Wörter, davon unsicher ${run.words.count { it.unsure }}"

    private fun percent(share: Double): String = "%.0f %%".format(Locale.GERMANY, share * 100)
}
