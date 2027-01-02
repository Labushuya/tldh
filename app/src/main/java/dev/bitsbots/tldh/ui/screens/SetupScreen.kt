package dev.bitsbots.tldh.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.bitsbots.tldh.engine.RunProblem
import dev.bitsbots.tldh.transcription.RecognitionModel
import dev.bitsbots.tldh.transcription.RecognitionModels
import dev.bitsbots.tldh.transcription.TinyAsrGerman
import dev.bitsbots.tldh.transcription.downloadLabel
import dev.bitsbots.tldh.ui.ModelUiState
import dev.bitsbots.tldh.ui.components.GlassScaffold
import dev.bitsbots.tldh.ui.components.Group
import dev.bitsbots.tldh.ui.components.IconRow
import dev.bitsbots.tldh.ui.components.OutlineButton
import dev.bitsbots.tldh.ui.components.PrimaryButton
import dev.bitsbots.tldh.ui.components.TldhIcons
import dev.bitsbots.tldh.ui.theme.TldhColors
import dev.bitsbots.tldh.ui.theme.TldhType
import dev.bitsbots.tldh.ui.theme.tabular

/** Why the user has to pick a recognition for the voice note that waits. */
enum class SetupReason(val headline: String, val text: String) {
    FIRST_USE(
        "Einmal einrichten",
        "tl;dh erkennt Sprache direkt auf deinem Handy. Dafür braucht es einmalig ein Erkennungsmodell, danach läuft alles offline."
    ),
    GONE(
        "Erkennung wählen",
        "Die Erkennung, mit der diese Sprachnachricht begonnen hat, ist nicht mehr auf dem Handy. Wähle, womit tl;dh weitermacht."
    ),
    ANOTHER("Andere Erkennung wählen", "Wähle, womit tl;dh es jetzt versucht. Diese Erkennung gilt dann auch für die nächsten Sprachnachrichten."),
    DAMAGED("Erkennung neu laden", "Die beschädigten Dateien sind gelöscht und werden noch einmal geladen.")
}

/**
 * While a voice note waits: pick a recognition, download it if needed, then continue with it.
 *
 * @param reason null: the setup finds out itself whether this is the first use.
 * @param triedWith what the voice note failed with. Not offered as another recognition, but when it is loaded again.
 */
@Composable
fun SetupScreen(
    models: ModelUiState,
    onDownload: (RecognitionModel) -> Unit,
    onUseInstalled: (RecognitionModel) -> Unit,
    onCancelDownload: () -> Unit,
    onClose: () -> Unit,
    reason: SetupReason? = null,
    triedWith: RecognitionModel? = null
) {
    // Decided once, so the text does not change while the first download ends. If a model is installed, it is
    // the one this voice note was started with that is missing.
    val why = reason ?: rememberSaveable { if (models.active != null) SetupReason.GONE else SetupReason.FIRST_USE }
    val quickWorks = TinyAsrGerman in models.offered && TinyAsrGerman !in models.failed
    val choice = models.copy(
        offered = when {
            // "Genau" comes later, when something has been read already.
            why == SetupReason.FIRST_USE && quickWorks -> listOf(TinyAsrGerman)
            // "Schnell" did not work out: now everything there is can help.
            why == SetupReason.ANOTHER && triedWith == TinyAsrGerman -> models.offered - TinyAsrGerman
            why == SetupReason.ANOTHER -> models.choices - setOfNotNull(triedWith)
            else -> models.choices + listOfNotNull(triedWith?.takeIf { it !in models.choices })
        }
    )
    var selectedId by rememberSaveable { mutableStateOf((if (why == SetupReason.DAMAGED) triedWith else choice.suggestion)?.id) }
    val selected = RecognitionModels.byId(selectedId) ?: models.recommended
    val download = models.download
    GlassScaffold(
        topBar = {
            ScreenTitleBar(
                icon = TldhIcons.Close,
                iconDescription = "Schließen",
                title = "Sprachnachricht wartet",
                subtitle = null,
                onIcon = onClose
            )
        },
        bottomBar = {
            Column(
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                when {
                    !models.runtimeAvailable -> OutlineButton(text = "Zurück", onClick = onClose, modifier = Modifier.fillMaxWidth())
                    download != null -> {
                        Text(
                            "Wird geladen · ${(download.progress * 100).toInt()} % von ${download.spec.downloadLabel}",
                            style = TldhType.Label.tabular()
                        )
                        LinearProgress(download.progress)
                        Text(
                            "Danach wird deine Sprachnachricht sofort verarbeitet.",
                            style = TldhType.Caption,
                            color = TldhColors.TextMuted
                        )
                    }
                    models.testing != null -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Spinner()
                            Text("Kurzer Test auf deinem Handy", style = TldhType.Label)
                        }
                        Text(
                            "Dauert ein paar Sekunden. Danach wird deine Sprachnachricht verarbeitet.",
                            style = TldhType.Caption,
                            color = TldhColors.TextMuted
                        )
                    }
                    selected in models.installed -> PrimaryButton(
                        text = "Verwenden und loslegen",
                        onClick = { onUseInstalled(selected) }
                    )
                    else -> PrimaryButton(
                        text = "Laden und loslegen · ${selected.downloadLabel}",
                        icon = TldhIcons.Download,
                        onClick = { onDownload(selected) }
                    )
                }
            }
        }
    ) {
        Column(
            modifier = Modifier.padding(top = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    why.headline,
                    style = TldhType.Headline,
                    modifier = Modifier.semantics { heading() }
                )
                Text(
                    "${why.text} Deine Sprachnachricht ist übernommen und wartet so lange, höchstens 24 Stunden.",
                    style = TldhType.Body,
                    color = TldhColors.TextMuted
                )
            }
            Group {
                if (!models.runtimeAvailable) {
                    IconRow(
                        icon = TldhIcons.Warning,
                        iconTint = TldhColors.Danger,
                        title = "Auf diesem Handy nicht verfügbar",
                        subtitle = "tl;dh enthält die Spracherkennung nur für 64-Bit-ARM-Handys (arm64-v8a)."
                    )
                } else {
                    ModelOptions(
                        models = choice,
                        selected = download?.spec ?: models.testing ?: selected,
                        onSelect = { selectedId = it.id },
                        onCancelDownload = onCancelDownload,
                        statusFor = { spec ->
                            when {
                                spec in models.failed -> "Geladen · Test nicht bestanden" to false
                                spec in models.installed -> "Bereits geladen" to true
                                else -> "${spec.downloadLabel} Download, einmalig" to false
                            }
                        }
                    )
                }
            }
            models.error?.let { message ->
                IconRow(icon = TldhIcons.Warning, iconTint = TldhColors.Danger, title = message, modifier = Modifier.padding(horizontal = 0.dp))
            }
            Text(
                "Tipp: Über WLAN laden. In den Einstellungen kannst du jederzeit wechseln.",
                style = TldhType.Caption,
                color = TldhColors.TextMuted,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
        }
    }
}

/** Something went wrong: say what, and offer the two ways forward. */
@Composable
fun ErrorScreen(title: String, message: String, onOpenFile: () -> Unit, onClose: () -> Unit) {
    GlassScaffold(
        topBar = {
            ScreenTitleBar(icon = TldhIcons.Close, iconDescription = "Zurück zum Start", title = "tl;dh", subtitle = null, onIcon = onClose)
        },
        bottomBar = {
            Column(
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                PrimaryButton(text = "Andere Datei öffnen", icon = TldhIcons.FileAudio, onClick = onOpenFile)
                OutlineButton(text = "Zurück zum Start", onClick = onClose, modifier = Modifier.fillMaxWidth())
            }
        }
    ) {
        Column(
            modifier = Modifier.padding(top = 28.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .background(TldhColors.Danger.copy(alpha = 0.14f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(TldhIcons.Warning, contentDescription = null, tint = TldhColors.Danger, modifier = Modifier.size(28.dp))
            }
            Text(title, style = TldhType.Headline, modifier = Modifier.semantics { heading() })
            Text(message, style = TldhType.Body, color = TldhColors.TextMuted)
        }
    }
}

/** "Schnell" as the better way on a phone with little memory; [downloadSize] is set if it has to be loaded first. */
class QuickInstead(val downloadSize: String?, val onUse: () -> Unit)

/**
 * The voice note is still there, but [problem] stopped it. Nothing restarts on its own: the user
 * chooses between a retry, another recognition and discarding the note. Only the button discards, so there
 * is no close icon.
 *
 * @param reloadSize set if a retry needs the recognition to be loaded again first.
 * @param onTryAnyway set if the phone is short of something and the user may decide.
 * @param quickInstead set if "Schnell" is the better way; it then takes the place of the other recognitions.
 * @param onChooseOther null if there is no other recognition or it would not help.
 */
@Composable
fun InterruptedScreen(
    title: String,
    problem: RunProblem,
    onRetry: () -> Unit,
    onDiscard: () -> Unit,
    reloadSize: String? = null,
    onTryAnyway: (() -> Unit)? = null,
    quickInstead: QuickInstead? = null,
    onChooseOther: (() -> Unit)? = null
) {
    GlassScaffold(
        topBar = {
            ScreenTitleBar(icon = null, title = "tl;dh", subtitle = title)
        },
        bottomBar = {
            Column(
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                when {
                    quickInstead != null -> {
                        PrimaryButton(
                            text = if (quickInstead.downloadSize == null) "Mit „Schnell“ weitermachen" else "„Schnell“ laden · ${quickInstead.downloadSize}",
                            icon = TldhIcons.Download.takeIf { quickInstead.downloadSize != null },
                            onClick = quickInstead.onUse
                        )
                        OutlineButton(text = "Erneut versuchen", onClick = onRetry, modifier = Modifier.fillMaxWidth())
                    }
                    reloadSize != null -> PrimaryButton(text = "Neu laden · $reloadSize", icon = TldhIcons.Download, onClick = onRetry)
                    else -> PrimaryButton(text = "Erneut versuchen", onClick = onRetry)
                }
                onTryAnyway?.let { OutlineButton(text = "Trotzdem versuchen", onClick = it, modifier = Modifier.fillMaxWidth()) }
                onChooseOther?.takeIf { quickInstead == null }?.let { OutlineButton(text = "Andere Erkennung wählen", onClick = it, modifier = Modifier.fillMaxWidth()) }
                OutlineButton(text = "Verwerfen", onClick = onDiscard, modifier = Modifier.fillMaxWidth())
            }
        }
    ) {
        Column(
            modifier = Modifier.padding(top = 28.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .background(TldhColors.Danger.copy(alpha = 0.14f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(TldhIcons.Warning, contentDescription = null, tint = TldhColors.Danger, modifier = Modifier.size(28.dp))
            }
            Text(problem.headline, style = TldhType.Headline, modifier = Modifier.semantics { heading() })
            Text(problem.message, style = TldhType.Body, color = TldhColors.TextMuted)
            if (quickInstead != null) {
                Text(
                    "„Schnell“ braucht viel weniger Arbeitsspeicher und ist meist in Sekunden fertig. tl;dh nimmt es dann auch für die nächsten Sprachnachrichten. " +
                        "Mit „Trotzdem versuchen“ fragt tl;dh künftig nicht mehr nach; das kannst du in den Einstellungen ändern.",
                    style = TldhType.Body,
                    color = TldhColors.TextMuted
                )
            }
            Text(
                "Beim Verwerfen löscht tl;dh die Audiokopie und den erkannten Text. Die Originaldatei bleibt unberührt.",
                style = TldhType.Body,
                color = TldhColors.TextMuted
            )
            problem.detail?.let { detail ->
                Text("Technischer Grund: $detail", style = TldhType.Caption, color = TldhColors.TextMuted)
            }
        }
    }
}
