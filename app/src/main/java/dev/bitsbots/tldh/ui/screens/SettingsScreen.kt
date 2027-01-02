package dev.bitsbots.tldh.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.bitsbots.tldh.analysis.ReplyTone
import dev.bitsbots.tldh.device.DeviceTier
import dev.bitsbots.tldh.engine.RunFailures
import dev.bitsbots.tldh.transcription.RecognitionModel
import dev.bitsbots.tldh.transcription.WhisperDecoding
import dev.bitsbots.tldh.transcription.downloadLabel
import dev.bitsbots.tldh.transcription.megabytes
import dev.bitsbots.tldh.transcription.storageLabel
import dev.bitsbots.tldh.ui.BackgroundCheck
import dev.bitsbots.tldh.ui.BackgroundChecks
import dev.bitsbots.tldh.ui.ModelUiState
import dev.bitsbots.tldh.ui.UiText
import dev.bitsbots.tldh.ui.UpdateController
import dev.bitsbots.tldh.ui.UpdateUiState
import dev.bitsbots.tldh.ui.components.GhostButton
import dev.bitsbots.tldh.ui.components.GlassScaffold
import dev.bitsbots.tldh.ui.components.Group
import dev.bitsbots.tldh.ui.components.GroupDivider
import dev.bitsbots.tldh.ui.components.IconRow
import dev.bitsbots.tldh.ui.components.OutlineButton
import dev.bitsbots.tldh.ui.components.PrimaryButton
import dev.bitsbots.tldh.ui.components.SectionLabel
import dev.bitsbots.tldh.ui.components.SegmentedControl
import dev.bitsbots.tldh.ui.components.SwitchRow
import dev.bitsbots.tldh.ui.components.TldhIcons
import dev.bitsbots.tldh.ui.theme.TldhColors
import dev.bitsbots.tldh.ui.theme.TldhMotion
import dev.bitsbots.tldh.ui.theme.TldhType
import dev.bitsbots.tldh.ui.theme.tabular
import java.util.Locale

private val toneSamples = mapOf(
    ReplyTone.KURZ to "Passt, am Samstag bin ich dabei.",
    ReplyTone.FREUNDLICH to "Ja, Samstag passt mir gut, ich freu mich!",
    ReplyTone.FOERMLICH to "Am Samstag passt es mir, ich bin gerne dabei."
)

/** What the settings show about the phone. */
class PhoneInfo(
    val tier: DeviceTier,
    val ramGb: Int,
    /** Why something does not run here, or not at the moment. */
    val readNotes: () -> List<String>,
    val onMeasure: (RecognitionModel) -> Unit,
    /** Takes back that a recognition starts although memory is short. */
    val onAskAgain: (RecognitionModel) -> Unit
)

@Composable
fun SettingsScreen(
    models: ModelUiState,
    phone: PhoneInfo,
    onSelectModel: (RecognitionModel) -> Unit,
    onCancelDownload: () -> Unit,
    onDeleteModels: (List<RecognitionModel>) -> Unit,
    onAutoCheckChange: (Boolean) -> Unit,
    autoThreads: Int,
    threadChoice: Int,
    onThreadChoice: (Int) -> Unit,
    background: BackgroundCheck,
    tone: ReplyTone,
    onToneChange: (ReplyTone) -> Unit,
    markUncertain: Boolean,
    onMarkUncertainChange: (Boolean) -> Unit,
    updates: UpdateController?,
    appVersion: String,
    channel: String,
    repositorySlug: String,
    onBack: () -> Unit
) {
    var confirmDelete by remember { mutableStateOf(false) }
    GlassScaffold(
        topBar = {
            ScreenTitleBar(icon = TldhIcons.Back, iconDescription = "Zurück", title = "Einstellungen", subtitle = null, onIcon = onBack, large = true)
        }
    ) {
        Column(
            modifier = Modifier.padding(top = 8.dp, bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(28.dp)
        ) {
            if (!background.ok) BackgroundSection(background)
            RecognitionSection(
                models,
                onSelectModel,
                onCancelDownload,
                onDeleteRequest = { confirmDelete = true },
                onAutoCheckChange,
                autoThreads,
                threadChoice,
                onThreadChoice
            )
            PhoneSection(phone, models)
            RepliesSettings(tone, onToneChange, markUncertain, onMarkUncertainChange)
            if (updates != null) UpdatesSection(updates, appVersion)
            PrivacySection()
            AboutSection(repositorySlug, appVersion, channel)
        }
    }
    if (confirmDelete) {
        val unused = models.unused
        ConfirmDialog(
            title = when {
                unused.isNotEmpty() -> "Ungenutzte Modelle löschen?"
                models.inUse.size > 1 -> "Beide Modelle löschen?"
                else -> "Modell löschen?"
            },
            text = if (unused.isEmpty()) {
                if (models.inUse.size > 1) {
                    "Für die nächste Sprachnachricht lädt tl;dh „Schnell“ dann neu herunter. Soll nur „Genau“ weg, schalte vorher „Automatisch genau prüfen“ aus."
                } else {
                    "Für die nächste Sprachnachricht lädt tl;dh das Modell dann neu herunter."
                }
            } else {
                "${unused.joinToString(" und ") { "„${it.qualityLabel}“" + if (it in models.unfinished) " (nicht vollständig geladen)" else "" }} " +
                    "${if (unused.size == 1) "wird" else "werden"} gelöscht, das macht ${megabytes(unused.sumOf { models.bytesOf(it) })} frei." +
                    models.inUse.takeIf { it.isNotEmpty() }?.let { kept -> " ${kept.joinToString(" und ") { "„${it.qualityLabel}“" }} ${if (kept.size == 1) "bleibt" else "bleiben"}." }.orEmpty()
            },
            confirm = "Löschen",
            dismiss = "Abbrechen",
            onConfirm = {
                confirmDelete = false
                onDeleteModels(unused.ifEmpty { models.installed })
            },
            onDismiss = { confirmDelete = false }
        )
    }
}

@Composable
private fun RecognitionSection(
    models: ModelUiState,
    onSelectModel: (RecognitionModel) -> Unit,
    onCancelDownload: () -> Unit,
    onDeleteRequest: () -> Unit,
    onAutoCheckChange: (Boolean) -> Unit,
    autoThreads: Int,
    threadChoice: Int,
    onThreadChoice: (Int) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionLabel("Erkennung")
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
                    models = models,
                    options = models.choices,
                    selected = models.download?.spec ?: models.testing ?: models.first,
                    onSelect = onSelectModel,
                    onCancelDownload = onCancelDownload,
                    statusFor = { spec ->
                        when {
                            spec == models.testing -> "Kurzer Test läuft" to false
                            spec in models.failed -> "Test nicht bestanden · ${spec.storageLabel}" to false
                            spec == models.first -> "Aktiv · ${spec.storageLabel}" to true
                            spec in models.inUse -> "Prüft danach · ${spec.storageLabel}" to true
                            spec in models.installed -> "Geladen · ${spec.storageLabel}" to false
                            spec in models.unfinished -> "Nicht vollständig geladen · ${megabytes(models.bytesOf(spec))} belegt. Antippen lädt weiter." to false
                            else -> "Nicht geladen · ${spec.downloadLabel} Download" to false
                        }
                    }
                )
                GroupDivider(inset = 0.dp)
                if (models.canCheck) {
                    SwitchRow(
                        title = "Automatisch genau prüfen",
                        subtitle = "Du liest gleich den schnellen Text. „Genau“ prüft ihn danach von selbst.",
                        checked = models.checksAfterwards,
                        onCheckedChange = onAutoCheckChange
                    )
                    GroupDivider(inset = 0.dp)
                }
                ThreadChoice(autoThreads, threadChoice, onThreadChoice)
                GroupDivider(inset = 0.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Belegter Speicher", style = TldhType.Small, color = TldhColors.TextMuted)
                        Text(
                            if (models.storageBytes == 0L) "Kein Modell geladen" else megabytes(models.storageBytes),
                            style = TldhType.Row.tabular()
                        )
                    }
                    if (models.storageBytes > 0L) {
                        GhostButton(
                            text = if (models.unused.isEmpty()) "Modell löschen" else "Ungenutzte löschen",
                            onClick = onDeleteRequest,
                            contentColor = TldhColors.Danger,
                            enabled = !models.busy
                        )
                    }
                }
            }
        }
        models.error?.let {
            Text(it, style = TldhType.Caption, color = TldhColors.Danger, modifier = Modifier.padding(horizontal = 4.dp))
        }
        if (models.unsuitable.isNotEmpty()) {
            Text(
                UiText.onlyForLargePhones(models.unsuitable.map { it.qualityLabel }),
                style = TldhType.Caption,
                color = TldhColors.TextMuted,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
        }
        Text(
            "Modelle werden einmalig geladen und danach offline genutzt.",
            style = TldhType.Caption,
            color = TldhColors.TextMuted,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
    }
}

/** What this phone can do and how fast it is, in plain words. */
@Composable
private fun PhoneSection(phone: PhoneInfo, models: ModelUiState) {
    // Read again when the user comes back (other apps closed, phone cooled down) and after a test.
    var notes by remember { mutableStateOf(emptyList<String>()) }
    LifecycleResumeEffect(models.testing, models.installed, models.startsAnyway) {
        notes = phone.readNotes()
        onPauseOrDispose { }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionLabel("Dein Handy")
        Group {
            IconRow(
                icon = TldhIcons.Phone,
                title = "Ausstattung: ${phone.tier.label}",
                subtitle = "${phone.ramGb} GB Arbeitsspeicher. " + when (phone.tier) {
                    DeviceTier.FULL -> "Genug für alle Erkennungen von tl;dh."
                    DeviceTier.BASE -> "„Schnell“ passt am besten zu diesem Handy. Größere Erkennungen brauchen mehr Arbeitsspeicher und deutlich länger."
                }
            )
            models.inUse.forEach { model ->
                GroupDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 56.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    val result = models.tests[model]
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("Tempo mit „${model.qualityLabel}“", style = TldhType.Row)
                        Text(
                            when {
                                models.testing == model -> "Wird gemessen …"
                                result == null -> "Noch nicht gemessen."
                                !result.passed -> RunFailures.testVerdict(model, result.outcome)
                                else -> result.msPerMinute?.let { UiText.speed(it) } ?: "Noch nicht gemessen."
                            },
                            style = TldhType.Small.tabular(),
                            color = if (result?.passed == false) TldhColors.Danger else TldhColors.TextMuted
                        )
                    }
                    if (models.testing == model) {
                        Spinner(Modifier.padding(end = 12.dp))
                    } else {
                        GhostButton(text = "Messen", onClick = { phone.onMeasure(model) }, enabled = !models.busy)
                    }
                }
            }
            notes.forEach { note ->
                GroupDivider()
                IconRow(icon = TldhIcons.Warning, iconTint = TldhColors.Danger, title = note)
            }
            models.installed.filter { it in models.startsAnyway }.forEach { model ->
                GroupDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 56.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("„${model.qualityLabel}“ startet auch bei wenig Arbeitsspeicher", style = TldhType.Row, modifier = Modifier.weight(1f))
                    GhostButton(text = "Wieder fragen", onClick = { phone.onAskAgain(model) })
                }
            }
        }
    }
}

/** For testing on the phone: fewer threads can be faster when Android hides fast cores in the background. */
@Composable
private fun ThreadChoice(autoThreads: Int, threadChoice: Int, onThreadChoice: (Int) -> Unit) {
    val options = WhisperDecoding.threadOptions(autoThreads)
    Column(
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Threads", style = TldhType.Body)
        SegmentedControl(
            options = options,
            selected = if (threadChoice in options) threadChoice else WhisperDecoding.AUTO,
            label = { if (it == WhisperDecoding.AUTO) "Auto ($autoThreads)" else "$it" },
            onSelect = onThreadChoice
        )
        Text(
            "Zum Testen. Mit weniger Threads kann tl;dh im Hintergrund schneller sein. Tempo, Kerne und Takt stehen nach jeder Sprachnachricht unter „Technische Details“.",
            style = TldhType.Small,
            color = TldhColors.TextMuted
        )
    }
}

/** Shown only when something stops tl;dh from working in the background. */
@Composable
private fun BackgroundSection(background: BackgroundCheck) {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionLabel("Im Hintergrund")
        Group {
            if (background.restricted) {
                IconRow(
                    icon = TldhIcons.Warning,
                    iconTint = TldhColors.Danger,
                    title = "Hintergrundnutzung eingeschränkt",
                    subtitle = "Verlässt du die App, kann die Verarbeitung stoppen. Tippen und in der App-Info unter Akku ändern.",
                    onClick = { BackgroundChecks.openAppInfo(context) },
                    trailing = { Icon(TldhIcons.External, contentDescription = null, tint = TldhColors.TextMuted, modifier = Modifier.size(20.dp)) }
                )
            }
            if (background.restricted && background.notificationsOff) GroupDivider()
            if (background.notificationsOff) {
                IconRow(
                    icon = TldhIcons.Warning,
                    iconTint = TldhColors.Danger,
                    title = "Benachrichtigungen aus",
                    subtitle = "tl;dh kann nicht melden, wenn eine Sprachnachricht fertig ist. Tippen, um sie zu erlauben.",
                    onClick = { BackgroundChecks.openNotificationSettings(context) },
                    trailing = { Icon(TldhIcons.External, contentDescription = null, tint = TldhColors.TextMuted, modifier = Modifier.size(20.dp)) }
                )
            }
        }
    }
}

@Composable
private fun RepliesSettings(
    tone: ReplyTone,
    onToneChange: (ReplyTone) -> Unit,
    markUncertain: Boolean,
    onMarkUncertainChange: (Boolean) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionLabel("Antworten & Transkript")
        Group {
            Column(
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Standard-Ton", style = TldhType.Body)
                SegmentedControl(options = ReplyTone.entries, selected = tone, label = { it.label }, onSelect = onToneChange)
                Text("„${toneSamples[tone].orEmpty()}“", style = TldhType.Small, color = TldhColors.TextMuted)
            }
            GroupDivider(inset = 0.dp)
            SwitchRow(
                title = "Unsichere Wörter markieren",
                subtitle = "Im Transkript gepunktet oder wellig unterstrichen",
                checked = markUncertain,
                onCheckedChange = onMarkUncertainChange
            )
        }
    }
}

@Composable
private fun UpdatesSection(updates: UpdateController, appVersion: String) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionLabel("Updates")
        Group {
            val updateState by updates.state.collectAsStateWithLifecycle()
            val state = updateState
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 12.dp, top = 14.dp, bottom = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Version $appVersion", style = TldhType.Body.tabular())
                    val (status, color) = when (state) {
                        UpdateUiState.Idle -> (if (updates.configured) "Prüfung nur auf Knopfdruck" else "Update-Quelle im Build nicht gesetzt") to TldhColors.TextMuted
                        UpdateUiState.Checking -> "Suche nach Updates …" to TldhColors.TextMuted
                        UpdateUiState.UpToDate -> "Du hast die neueste Version" to TldhColors.Success
                        is UpdateUiState.NeedsNewerAndroid ->
                            "Du hast die neueste Version für dein Handy. Version ${state.version} braucht ein neueres Android." to TldhColors.TextMuted
                        is UpdateUiState.Available -> "Version ${state.update.version} verfügbar" to TldhColors.Text
                        is UpdateUiState.Downloading -> "Wird geladen · ${(state.progress * 100).toInt()} %" to TldhColors.TextMuted
                        is UpdateUiState.ReadyToInstall -> "Geladen und geprüft (SHA-256)" to TldhColors.Success
                        is UpdateUiState.Error -> state.message to TldhColors.Danger
                    }
                    Text(status, style = TldhType.Caption.tabular(), color = color)
                }
                when (state) {
                    UpdateUiState.Checking -> Spinner()
                    is UpdateUiState.Downloading -> Spinner()
                    is UpdateUiState.Available, is UpdateUiState.ReadyToInstall -> Unit
                    else -> OutlineButton(
                        text = "Prüfen",
                        onClick = { updates.check() },
                        enabled = updates.configured,
                        height = 44.dp
                    )
                }
            }
            when (state) {
                is UpdateUiState.Available -> Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Der Download läuft auch weiter, wenn du die App verlässt. Danach prüft tl;dh die Datei und öffnet den Android-Installer.",
                        style = TldhType.Caption,
                        color = TldhColors.TextMuted
                    )
                    PrimaryButton(
                        text = state.update.apk.sizeBytes?.let { "Laden · %.0f MB".format(Locale.GERMANY, it / 1_000_000.0) } ?: "Laden",
                        icon = TldhIcons.Download,
                        onClick = { updates.download(state.update) }
                    )
                }
                is UpdateUiState.Downloading -> LinearProgress(state.progress, Modifier.padding(start = 20.dp, end = 20.dp, bottom = 18.dp))
                is UpdateUiState.ReadyToInstall -> PrimaryButton(
                    text = "Installieren",
                    onClick = { updates.install(state.apkFile) },
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 16.dp)
                )
                else -> Unit
            }
        }
    }
}

@Composable
private fun PrivacySection() {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionLabel("Datenschutz")
        Group {
            IconRow(icon = TldhIcons.Phone, title = "Verarbeitung nur auf dem Handy", subtitle = "Internet nur für Modell-Download und Updates")
            GroupDivider()
            IconRow(icon = TldhIcons.Trash, title = "Audio und Transkript werden gelöscht", subtitle = "beim Schließen des Ergebnisses; nach 24 Stunden beim nächsten Öffnen von tl;dh")
            GroupDivider()
            IconRow(icon = TldhIcons.NoAccount, title = "Kein Konto, keine Analyse", subtitle = "Kein Tracking, keine Werbung, keine Cloud")
        }
    }
}

/** A component with its license text, packaged from the repository's licenses folder. */
private class License(val text: String, val file: String)

private val licenses = listOf(
    License("TinyASR · Apache License 2.0 · github.com/dkaraush/tinyasr, für tl;dh um die Wortsicherheit ergänzt", "Apache-2.0.txt"),
    License("TinyASR-Modell Französisch/Deutsch · Apache License 2.0 · huggingface.co/TelegramMessenger/TinyASR", "Apache-2.0.txt"),
    License("transcribe.cpp und ggml · MIT License · Copyright (c) 2026 The transcribe.cpp authors, 2023-2026 The ggml authors, für tl;dh gekürzt und um die Wortsicherheit ergänzt", "transcribe.cpp.txt"),
    License("Cohere Transcribe 2 Nano · Apache License 2.0 · Cohere und Cohere Labs, umgewandelt von handy-computer · huggingface.co/handy-computer/cohere-transcribe-2.0-nano-gguf", "Apache-2.0.txt"),
    License("Silero VAD · MIT License · Copyright (c) 2020-present Silero Team", "silero-vad-MIT.txt"),
    License("Rust-Standardbibliothek · MIT License oder Apache License 2.0 · Copyright (c) The Rust Project Contributors", "rust-standard-library.txt"),
    License("whisper.cpp · MIT License · Copyright (c) 2023-2026 The ggml authors", "whisper.cpp-MIT.txt"),
    License("OpenAI Whisper-Modelle · MIT License · Copyright (c) 2022 OpenAI", "openai-whisper-MIT.txt"),
    License("Testsatz, gesprochen von Thorsten Müller · CC0 1.0 (gemeinfrei) · huggingface.co/datasets/Thorsten-Voice/TV-44kHz-Full", "CC0-1.0.txt"),
    License("Bricolage Grotesque · SIL Open Font License 1.1 · The Bricolage Grotesque Project Authors", "BricolageGrotesque-OFL.txt"),
    License("AndroidX, Jetpack Compose, Kotlin · Apache License 2.0", "Apache-2.0.txt")
)

@Composable
private fun LicenseDialog(license: License, onDismiss: () -> Unit) {
    val assets = LocalContext.current.assets
    val text = remember(license) { assets.open(license.file).bufferedReader().use { it.readText() } }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Schließen", color = TldhColors.Text, style = TldhType.Label) } },
        title = { Text(license.text, style = TldhType.BodyStrong) },
        text = { Text(text.trim('\n'), style = TldhType.Caption, modifier = Modifier.verticalScroll(rememberScrollState())) },
        containerColor = TldhColors.SurfaceRaised,
        titleContentColor = TldhColors.Text,
        textContentColor = TldhColors.TextMuted
    )
}

@Composable
private fun AboutSection(repositorySlug: String, appVersion: String, channel: String) {
    val context = LocalContext.current
    var showLicenses by remember { mutableStateOf(false) }
    var shownLicense by remember { mutableStateOf<License?>(null) }
    shownLicense?.let { LicenseDialog(it, onDismiss = { shownLicense = null }) }
    val rotation by animateFloatAsState(if (showLicenses) 90f else 0f, tween(200, easing = TldhMotion.Enter), label = "licenses")
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionLabel("Über")
        Group {
            if (repositorySlug.contains('/')) {
                IconRow(
                    icon = null,
                    title = "Quellcode auf GitHub",
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/$repositorySlug")))
                        }
                    },
                    trailing = { Icon(TldhIcons.External, contentDescription = null, tint = TldhColors.TextMuted, modifier = Modifier.size(20.dp)) }
                )
                GroupDivider(inset = 0.dp)
            }
            IconRow(
                icon = null,
                title = "Lizenzen",
                subtitle = "TinyASR, Cohere Transcribe, whisper.cpp und weitere",
                onClick = { showLicenses = !showLicenses },
                trailing = {
                    Icon(
                        TldhIcons.ChevronRight,
                        contentDescription = null,
                        tint = TldhColors.TextMuted,
                        modifier = Modifier
                            .size(20.dp)
                            .graphicsLayer { rotationZ = rotation }
                    )
                }
            )
            AnimatedVisibility(visible = showLicenses) {
                Column(Modifier.padding(bottom = 8.dp)) {
                    licenses.forEach { license ->
                        Text(
                            license.text,
                            style = TldhType.Caption,
                            color = TldhColors.TextMuted,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(role = Role.Button, onClickLabel = "Lizenztext anzeigen") { shownLicense = license }
                                .heightIn(min = 48.dp)
                                .wrapContentHeight()
                                .padding(horizontal = 20.dp, vertical = 6.dp)
                        )
                    }
                }
            }
        }
        Text(
            "tl;dh $appVersion · $channel",
            style = TldhType.Caption.tabular(),
            color = TldhColors.TextMuted,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp)
        )
    }
}
