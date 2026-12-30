package dev.bitsbots.tldhbench.compare

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.bitsbots.tldhbench.audio.SnippetPlayer
import dev.bitsbots.tldhbench.share.SharedAudio
import dev.bitsbots.tldhbench.ui.Accent2
import dev.bitsbots.tldhbench.ui.ActionStack
import dev.bitsbots.tldhbench.ui.Bad
import dev.bitsbots.tldhbench.ui.CardBlock
import dev.bitsbots.tldhbench.ui.FieldBorder
import dev.bitsbots.tldhbench.ui.Good
import dev.bitsbots.tldhbench.ui.PrimaryActionButton
import dev.bitsbots.tldhbench.ui.SecondaryActionButton
import dev.bitsbots.tldhbench.ui.TextMain
import dev.bitsbots.tldhbench.ui.TextMuted
import dev.bitsbots.tldhbench.ui.Warn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * One voice note, both engines, one tap. Afterwards the user hears only the places where the engines
 * disagree and picks the right text without knowing whose it is.
 */
@Composable
fun CompareScreen(sharedAudio: SharedAudio?, onPickAudio: (Uri) -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val store = remember { CompareModelStore(context) }
    val runner = remember { CompareRunner(context, store) }
    val player = remember { SnippetPlayer() }
    var language by remember { mutableStateOf(CompareLanguage.GERMAN) }
    var missingBytes by remember { mutableStateOf(store.missing(CompareLanguage.GERMAN).sumOf { it.downloadBytes }) }
    var step by remember { mutableStateOf<CompareStep?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var outcome by remember { mutableStateOf<CompareOutcome?>(null) }
    var revealed by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    val verdicts = remember { mutableStateMapOf<Int, Verdict>() }
    val running = step != null

    fun clearResult() {
        player.stop()
        outcome = null
        error = null
        revealed = false
        copied = false
        verdicts.clear()
    }

    fun refreshModels() {
        missingBytes = store.missing(language).sumOf { it.downloadBytes }
    }

    fun start(audio: SharedAudio) {
        clearResult()
        job = scope.launch {
            try {
                if (store.missing(language).isNotEmpty()) {
                    step = CompareStep("Modelle werden geladen", 0f)
                    store.download(language) { step = CompareStep("Modelle werden geladen", it) }
                }
                outcome = runner.run(audio, language) { step = it }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                error = failure.message ?: "Der Vergleich ist fehlgeschlagen."
            } finally {
                refreshModels()
                step = null
            }
        }
    }

    LaunchedEffect(sharedAudio?.uri, sharedAudio?.createdAtMs) {
        job?.cancel()
        clearResult()
    }
    // A dark display slows both engines down on some phones; the bench measures with the display on.
    val view = LocalView.current
    DisposableEffect(running) {
        view.keepScreenOn = running
        onDispose { view.keepScreenOn = false }
    }
    DisposableEffect(Unit) { onDispose { player.stop() } }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(onPickAudio) }

    CardBlock(title = "Schnellvergleich") {
        Text(
            "TinyASR gegen das Whisper aus tl;dh, mit deiner eigenen Sprachnachricht. Alles läuft auf dem Handy.",
            color = TextMuted,
            lineHeight = 20.sp
        )
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CompareLanguage.entries.forEach { option ->
                Choice(option.label, selected = option == language, enabled = !running, modifier = Modifier.weight(1f)) {
                    language = option
                    refreshModels()
                    clearResult()
                }
            }
        }
        Text(
            sharedAudio?.let { "Nachricht: ${it.displayName ?: "geteilte Audiodatei"}" } ?: "Noch keine Nachricht. In WhatsApp teilen oder hier eine Datei wählen.",
            color = if (sharedAudio != null) Good else Warn,
            lineHeight = 20.sp,
            modifier = Modifier.padding(bottom = 8.dp)
        )
        val current = step
        if (current != null) {
            val progress = current.progress
            Text(
                current.label + (progress?.let { " · ${(it * 100).toInt()} %" } ?: ""),
                color = TextMain,
                fontWeight = FontWeight.SemiBold
            )
            if (progress != null) {
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
            }
            SecondaryActionButton("Abbrechen", onClick = { job?.cancel() })
        } else {
            ActionStack {
                PrimaryActionButton(
                    if (missingBytes > 0) "Modelle laden und vergleichen (${megabytes(missingBytes)})" else "Vergleichen",
                    onClick = { sharedAudio?.let(::start) },
                    enabled = sharedAudio != null && runner.isAvailable()
                )
                SecondaryActionButton("Audiodatei wählen", onClick = { runCatching { picker.launch(arrayOf("audio/*", "application/ogg")) } })
            }
        }
        if (!runner.isAvailable()) Text("Die Engines fehlen in diesem Build (nur 64-Bit-ARM).", color = Bad)
        error?.let { Text(it, color = Bad, lineHeight = 20.sp, modifier = Modifier.padding(top = 8.dp)) }
    }

    val done = outcome ?: return
    val result = done.result
    val differences = result.diff.differences
    val showNames = revealed || verdicts.size == differences.size

    CardBlock(title = "Tempo") {
        SpeedRow(result.tiny.name, result.tiny.wallMs, result.tiny.speed(result.audioMs), Good)
        result.tinyTwoThreadsMs?.let { SpeedRow("TinyASR mit 2 Threads", it, null, TextMuted) }
        SpeedRow(result.whisper.name, result.whisper.wallMs, result.whisper.speed(result.audioMs), TextMain)
        Text(
            "Nachricht: ${CompareReport.clock(result.audioMs)} min · gleiche Wörter: ${(result.diff.agreement * 100).toInt()} %",
            color = TextMuted,
            modifier = Modifier.padding(top = 6.dp)
        )
    }

    CardBlock(title = if (differences.isEmpty()) "Keine Unterschiede" else "Wer hat recht? ${verdicts.size} von ${differences.size}") {
        if (differences.isEmpty()) {
            Text("Beide Engines haben dasselbe verstanden.", color = TextMuted)
        } else {
            Text("Anhören und den richtigen Text antippen. Welche Engine es war, siehst du erst am Ende.", color = TextMuted, lineHeight = 20.sp)
        }
        differences.forEachIndexed { index, difference ->
            DifferenceRow(
                index = index,
                difference = difference,
                verdict = verdicts[index],
                onPlay = { scope.launch { player.play(done.pcmFile, done.sampleRate, difference.startMs, difference.endMs) } },
                onVerdict = {
                    verdicts[index] = it
                    copied = false
                }
            )
        }
        if (differences.isNotEmpty() && !showNames) {
            SecondaryActionButton("Jetzt auflösen", onClick = { revealed = true }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
        }
    }

    if (showNames) {
        CardBlock(title = "Auflösung") {
            if (differences.isNotEmpty()) {
                Verdict.entries.forEach { verdict ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(if (verdict == Verdict.LEFT || verdict == Verdict.RIGHT) "${verdict.label} hatte recht" else verdict.label, color = TextMuted)
                        Text("${verdicts.values.count { it == verdict }}", color = TextMain, fontWeight = FontWeight.Bold)
                    }
                }
            }
            Transcript("TinyASR", result.tiny.words)
            Transcript("Whisper small", result.whisper.words)
        }
    }

    CardBlock(title = "Ergebnis weitergeben") {
        Text("Ohne Text enthält die Kopie nur Zahlen, nichts aus der Nachricht.", color = TextMuted, lineHeight = 20.sp)
        ActionStack {
            PrimaryActionButton(if (copied) "Kopiert" else "Zahlen kopieren", onClick = {
                clipboard.setText(AnnotatedString(CompareReport.text(result, verdicts.toMap(), withText = false)))
                copied = true
            })
            SecondaryActionButton("Mit den unterschiedlichen Stellen kopieren", onClick = {
                clipboard.setText(AnnotatedString(CompareReport.text(result, verdicts.toMap(), withText = true)))
                copied = true
            })
        }
    }
}

@Composable
private fun SpeedRow(name: String, wallMs: Long, speed: Double?, color: Color) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(name, color = color, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        Text(
            CompareReport.seconds(wallMs) + (speed?.let { " · %.1f× Echtzeit".format(Locale.GERMANY, it) } ?: ""),
            color = TextMain
        )
    }
}

@Composable
private fun DifferenceRow(index: Int, difference: Difference, verdict: Verdict?, onPlay: () -> Unit, onVerdict: (Verdict) -> Unit) {
    // Which engine comes first changes from place to place, so its position gives nothing away.
    val tinyFirst = (difference.startMs / 100 + index) % 2 == 0L
    val sides = listOf(Verdict.LEFT to difference.left, Verdict.RIGHT to difference.right).let { if (tinyFirst) it else it.reversed() }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 12.dp)
            .border(1.dp, FieldBorder, RoundedCornerShape(16.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            "${index + 1}. … ${difference.before} ____ ${difference.after} …",
            color = TextMuted,
            lineHeight = 20.sp
        )
        SecondaryActionButton("Anhören · ${CompareReport.clock(difference.startMs)}", onClick = onPlay)
        sides.forEach { (side, words) ->
            Choice(CompareReport.side(words), selected = verdict == side, modifier = Modifier.fillMaxWidth()) { onVerdict(side) }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Choice("Beide falsch", selected = verdict == Verdict.NEITHER, modifier = Modifier.weight(1f)) { onVerdict(Verdict.NEITHER) }
            Choice("Egal", selected = verdict == Verdict.SAME, modifier = Modifier.weight(1f)) { onVerdict(Verdict.SAME) }
        }
    }
}

@Composable
private fun Choice(text: String, selected: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Text(
        text,
        color = if (selected) TextMain else TextMuted,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
        lineHeight = 20.sp,
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(if (selected) Accent2.copy(alpha = 0.35f) else Color.Transparent)
            .border(1.dp, if (selected) Accent2 else FieldBorder, shape)
            .clickable(enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 14.dp)
    )
}

/** The whole transcript; unsure words are underlined, as in tl;dh. */
@Composable
private fun Transcript(name: String, words: List<CompareWord>) {
    Text("$name · unsicher: ${words.count { it.unsure }} von ${words.size}", color = TextMain, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 12.dp))
    Text(
        buildAnnotatedString {
            words.forEachIndexed { i, word ->
                if (i > 0) append(' ')
                if (word.unsure) withStyle(SpanStyle(color = Warn, textDecoration = TextDecoration.Underline)) { append(word.text) } else append(word.text)
            }
        },
        color = TextMuted,
        lineHeight = 22.sp
    )
}

private fun megabytes(bytes: Long): String = "%.0f MB".format(Locale.GERMANY, bytes / 1_000_000.0)
