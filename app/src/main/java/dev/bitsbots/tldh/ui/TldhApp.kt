package dev.bitsbots.tldh.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.bitsbots.tldh.analysis.ReplyTone
import dev.bitsbots.tldh.engine.RunFailures
import dev.bitsbots.tldh.engine.TldhEngine
import dev.bitsbots.tldh.share.SharedAudio
import dev.bitsbots.tldh.transcription.CohereNano
import dev.bitsbots.tldh.transcription.TinyAsrGerman
import dev.bitsbots.tldh.transcription.downloadLabel
import dev.bitsbots.tldh.transcription.megabytes
import dev.bitsbots.tldh.ui.screens.ConfirmDialog
import dev.bitsbots.tldh.ui.screens.CheckActions
import dev.bitsbots.tldh.ui.screens.ErrorScreen
import dev.bitsbots.tldh.ui.screens.InterruptedScreen
import dev.bitsbots.tldh.ui.screens.ModelOffer
import dev.bitsbots.tldh.ui.screens.PhoneInfo
import dev.bitsbots.tldh.ui.screens.PlaceActions
import dev.bitsbots.tldh.ui.screens.ProcessingScreen
import dev.bitsbots.tldh.ui.screens.QuickInstead
import dev.bitsbots.tldh.ui.screens.RecognitionStatus
import dev.bitsbots.tldh.ui.screens.ResultScreen
import dev.bitsbots.tldh.ui.screens.SettingsScreen
import dev.bitsbots.tldh.ui.screens.SetupReason
import dev.bitsbots.tldh.ui.screens.SetupScreen
import dev.bitsbots.tldh.ui.screens.StartScreen
import dev.bitsbots.tldh.ui.screens.StatusTone
import dev.bitsbots.tldh.ui.theme.LocalReducedMotion
import dev.bitsbots.tldh.ui.theme.TldhColors
import dev.bitsbots.tldh.ui.theme.TldhMotion
import kotlinx.coroutines.delay

private const val PREFS = "tldh_settings"
private const val KEY_TONE = "reply_tone"
private const val KEY_MARK_UNCERTAIN = "mark_uncertain"
private const val KEY_ASKED_NOTIFICATIONS = "asked_notifications"
private const val KEY_QUICK_OFFER_DISMISSED = "quick_offer_dismissed"
private const val KEY_ACCURATE_OFFER_DISMISSED = "accurate_offer_dismissed"
private const val RESULT_SETTLED_MS = 1000L

/** What is on screen: the settings page or the current step of the voice-note flow. */
private sealed interface Screen {
    val key: String

    data object Settings : Screen {
        override val key: String = "settings"
    }

    data class Flow(val state: TldhUiState) : Screen {
        override val key: String
            get() = when (state) {
                TldhUiState.Idle -> "start"
                TldhUiState.NeedsModel -> "setup"
                is TldhUiState.Processing -> "processing"
                is TldhUiState.Result -> "result"
                is TldhUiState.Error -> "error"
                is TldhUiState.Interrupted -> "interrupted"
                is TldhUiState.ChooseRecognition -> "choose"
            }
    }
}

/**
 * The window onto [TldhEngine]. Holds no work of its own: state comes from the engine, so the
 * screen can be recreated (rotation) or closed while a voice note keeps processing.
 */
@Composable
fun TldhApp(
    engine: TldhEngine,
    appVersion: String,
    channel: String,
    repositorySlug: String
) {
    val context = LocalContext.current
    val reducedMotion = LocalReducedMotion.current
    val prefs = remember { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    val flow by engine.flow.collectAsStateWithLifecycle()
    val secondPass by engine.secondPass.collectAsStateWithLifecycle()
    val drafts by engine.drafts.collectAsStateWithLifecycle()
    val textChange by engine.change.collectAsStateWithLifecycle()
    val models by engine.models.collectAsStateWithLifecycle()
    val toast by engine.toast.collectAsStateWithLifecycle()
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var tone by remember {
        mutableStateOf(ReplyTone.entries.firstOrNull { it.name == prefs.getString(KEY_TONE, null) } ?: ReplyTone.FREUNDLICH)
    }
    var markUncertain by remember { mutableStateOf(prefs.getBoolean(KEY_MARK_UNCERTAIN, true)) }

    LaunchedEffect(toast) {
        val message = toast
        if (message != null) {
            delay(3200)
            engine.consumeToast(message)
        }
    }

    // A new voice note arriving while settings are open takes over the screen.
    val flowKey = Screen.Flow(flow).key
    LaunchedEffect(flowKey) {
        if (flow is TldhUiState.Processing || flow is TldhUiState.NeedsModel) showSettings = false
    }

    // Android 13+: ask once, when background work first starts, so tl;dh can say when it's done.
    // Hints about notifications only appear once the user has answered.
    var notificationsAsked by remember { mutableStateOf(prefs.getBoolean(KEY_ASKED_NOTIFICATIONS, false)) }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notificationsAsked = true
    }
    val background = rememberBackgroundCheck(notificationsAsked)
    val threadChoice by engine.threadChoice.collectAsStateWithLifecycle()
    val working = flow is TldhUiState.Processing || models.busy
    LaunchedEffect(working) {
        if (working &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !prefs.getBoolean(KEY_ASKED_NOTIFICATIONS, false)
        ) {
            prefs.edit().putBoolean(KEY_ASKED_NOTIFICATIONS, true).apply()
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    val openDocument = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            engine.process(PendingAudio(SharedAudio(uri = uri, mimeType = context.contentResolver.getType(uri)), AudioOrigin.FILE))
        }
    }

    fun openFile() {
        runCatching { openDocument.launch(arrayOf("audio/*", "application/ogg")) }
    }

    fun changeTone(selected: ReplyTone) {
        tone = selected
        prefs.edit().putString(KEY_TONE, selected.name).apply()
    }

    // Closing the setup would delete the voice note that waits for it, so that needs a clear yes.
    var confirmDiscard by remember { mutableStateOf(false) }
    if (confirmDiscard && flow is TldhUiState.NeedsModel) {
        ConfirmDialog(
            title = "Sprachnachricht verwerfen?",
            text = "Ohne Erkennungsmodell kann tl;dh sie nicht lesen. Beim Verwerfen wird die Audiokopie gelöscht, die Originaldatei bleibt unberührt.",
            confirm = "Verwerfen",
            dismiss = "Weiter einrichten",
            onConfirm = {
                confirmDiscard = false
                engine.closeSetup()
            },
            onDismiss = { confirmDiscard = false }
        )
    }

    models.meteredQuestion?.let { question ->
        ConfirmDialog(
            title = "Ohne WLAN laden?",
            text = "„${question.spec.qualityLabel}“ lädt ${megabytes(question.bytes)}. Dein Handy nutzt mobile Daten oder einen Hotspot, das kann dein Datenvolumen verbrauchen.",
            confirm = "Trotzdem laden",
            dismiss = "Nicht jetzt",
            onConfirm = { engine.downloadModel(question.spec, meteredAllowed = true) },
            onDismiss = { engine.declineMetered() },
            confirmColor = TldhColors.Text
        )
    }

    // While the user has to decide about an interrupted voice note, back only leaves the app:
    // nothing is discarded by a gesture.
    BackHandler(enabled = showSettings || (flow !is TldhUiState.Idle && flow !is TldhUiState.Interrupted)) {
        when {
            showSettings -> showSettings = false
            flow is TldhUiState.Result -> engine.endSession(TldhEngine.TOAST_SESSION_DELETED)
            flow is TldhUiState.Processing -> engine.endSession(TldhEngine.TOAST_CANCELLED)
            flow is TldhUiState.NeedsModel -> confirmDiscard = true
            flow is TldhUiState.ChooseRecognition -> engine.closeChoice()
            else -> engine.endSession(null)
        }
    }

    val recognition = when {
        !models.runtimeAvailable -> RecognitionStatus("Nicht verfügbar", StatusTone.Unavailable)
        models.download != null -> RecognitionStatus("Wird geladen · ${((models.download?.progress ?: 0f) * 100).toInt()} %", StatusTone.Busy)
        models.testing != null -> RecognitionStatus("Kurzer Test", StatusTone.Busy)
        models.active in models.failed -> RecognitionStatus("${models.active?.qualityLabel} · Test nicht bestanden", StatusTone.Attention)
        models.inUse.isEmpty() -> RecognitionStatus("Nicht eingerichtet", StatusTone.Attention)
        else -> RecognitionStatus("${models.inUse.joinToString(" + ") { it.qualityLabel }} · bereit", StatusTone.Ready)
    }
    var quickOfferDismissed by remember { mutableStateOf(prefs.getBoolean(KEY_QUICK_OFFER_DISMISSED, false)) }
    val quickOffer = if (models.suggestsQuick && !quickOfferDismissed) {
        ModelOffer(
            title = "Neu: Schnell",
            text = "Auch lange Sprachnachrichten sind meist in Sekunden fertig. Nach dem Laden nutzt tl;dh „Schnell“, zurückwechseln kannst du in den Einstellungen.",
            size = TinyAsrGerman.downloadLabel,
            error = models.error,
            onLoad = { engine.downloadModel(TinyAsrGerman) },
            onDismiss = {
                quickOfferDismissed = true
                prefs.edit().putBoolean(KEY_QUICK_OFFER_DISMISSED, true).apply()
            }
        )
    } else {
        null
    }
    var accurateOfferDismissed by remember { mutableStateOf(prefs.getBoolean(KEY_ACCURATE_OFFER_DISMISSED, false)) }
    val accurateOffer = if (models.suggestsAccurate && !accurateOfferDismissed) {
        ModelOffer(
            title = "Dazu passt: Genau",
            text = "„Genau“ versteht mehr als „Schnell“. Du liest weiter sofort den schnellen Text, und tl;dh prüft ihn danach von selbst. " +
                "Lade es am besten über WLAN.",
            size = CohereNano.downloadLabel,
            error = models.error,
            onLoad = { engine.downloadModel(CohereNano) },
            onDismiss = {
                accurateOfferDismissed = true
                prefs.edit().putBoolean(KEY_ACCURATE_OFFER_DISMISSED, true).apply()
            }
        )
    } else {
        null
    }

    AnimatedContent(
        targetState = if (showSettings) Screen.Settings else Screen.Flow(flow),
        contentKey = { it.key },
        transitionSpec = {
            if (reducedMotion) {
                fadeIn(snap()) togetherWith fadeOut(snap())
            } else {
                (fadeIn(tween(TldhMotion.ENTER_MS, easing = TldhMotion.Enter)) +
                    slideInVertically(tween(TldhMotion.ENTER_MS, easing = TldhMotion.Enter)) { it / 24 }) togetherWith
                    fadeOut(tween(140))
            }
        },
        label = "screen",
        modifier = Modifier
            .fillMaxSize()
            .background(TldhColors.Background)
    ) { screen ->
        when (screen) {
            Screen.Settings -> SettingsScreen(
                models = models,
                onSelectModel = { spec -> if (spec in models.installed) engine.activateModel(spec) else engine.downloadModel(spec) },
                onCancelDownload = { engine.cancelDownload() },
                onDeleteModels = { engine.deleteModels(it) },
                onAutoCheckChange = { engine.setAutoCheck(it) },
                phone = PhoneInfo(
                    engine.phoneTier,
                    engine.phoneRamGb,
                    readNotes = { engine.phoneNotes() },
                    onMeasure = { engine.measureSpeed(it) },
                    onAskAgain = { engine.askAboutMemoryAgain(it) }
                ),
                autoThreads = engine.autoThreads((models.first ?: models.recommended).engine),
                threadChoice = threadChoice,
                onThreadChoice = { engine.setThreadChoice(it) },
                background = background,
                tone = tone,
                onToneChange = { changeTone(it) },
                markUncertain = markUncertain,
                onMarkUncertainChange = { enabled ->
                    markUncertain = enabled
                    prefs.edit().putBoolean(KEY_MARK_UNCERTAIN, enabled).apply()
                },
                updates = engine.updates,
                appVersion = appVersion,
                channel = channel,
                repositorySlug = repositorySlug,
                onBack = { showSettings = false }
            )
            is Screen.Flow -> when (val state = screen.state) {
                TldhUiState.Idle -> StartScreen(
                    recognition = recognition,
                    quickOffer = quickOffer,
                    accurateOffer = accurateOffer,
                    // Only what the next voice note would run with. Others say so in the settings.
                    failedTest = models.active?.takeIf { it in models.failed }?.let { model -> models.tests[model]?.let { RunFailures.testVerdict(model, it.outcome) } },
                    toast = toast,
                    onOpenFile = { openFile() },
                    onOpenSettings = { showSettings = true }
                )
                TldhUiState.NeedsModel -> SetupScreen(
                    models = models,
                    onDownload = { spec -> engine.downloadModel(spec) },
                    onUseInstalled = { spec -> engine.useInstalledModel(spec) },
                    onCancelDownload = { engine.cancelDownload() },
                    onClose = { confirmDiscard = true }
                )
                is TldhUiState.ChooseRecognition -> SetupScreen(
                    models = models,
                    reason = if (state.reload) SetupReason.DAMAGED else SetupReason.ANOTHER,
                    triedWith = state.interrupted.triedWith,
                    onDownload = { spec -> engine.downloadModel(spec) },
                    onUseInstalled = { spec -> engine.useInstalledModel(spec) },
                    onCancelDownload = { engine.cancelDownload() },
                    onClose = { engine.closeChoice() }
                )
                is TldhUiState.Processing -> ProcessingScreen(
                    info = state.info,
                    background = background,
                    onCancel = { engine.endSession(TldhEngine.TOAST_CANCELLED) }
                )
                is TldhUiState.Result -> {
                    ResultScreen(
                        result = state,
                        secondPass = { secondPass },
                        check = CheckActions(
                            onStart = { engine.checkNow() }.takeIf { models.canCheck && state.transcription.pcmFile != null },
                            onCancel = { engine.cancelCheck() },
                            onShow = { engine.showVersion(accurate = it) }
                        ),
                        drafts = { drafts },
                        change = { textChange },
                        places = remember(engine) {
                            PlaceActions(
                                onOpen = { engine.openPlace(it) },
                                onType = { engine.type(it) },
                                onCorrect = { engine.correctPlace(it) },
                                onConfirm = { engine.confirmPlace() },
                                onReset = { engine.resetPlace() },
                                onAnswer = { question, accept -> engine.answer(question, accept) },
                                onUndo = { engine.undoChange() },
                                onForgetChange = { engine.forgetChange(it) },
                                otherAt = { engine.otherAt(it) }
                            )
                        },
                        markUncertain = markUncertain,
                        tone = tone,
                        onToneChange = { changeTone(it) },
                        onClose = { engine.endSession(TldhEngine.TOAST_SESSION_DELETED) }
                    )
                    // Drawn and still alive a moment later: showing this result is safe.
                    LaunchedEffect(state) {
                        repeat(2) { withFrameNanos { } }
                        delay(RESULT_SETTLED_MS)
                        engine.onResultShown()
                    }
                }
                is TldhUiState.Error -> ErrorScreen(
                    title = state.title,
                    message = state.message,
                    onOpenFile = { openFile() },
                    onClose = { engine.endSession(null) }
                )
                is TldhUiState.Interrupted -> InterruptedScreen(
                    title = state.title,
                    problem = state.problem,
                    reloadSize = state.triedWith?.takeIf { state.damaged }?.downloadLabel,
                    onRetry = { if (state.damaged) engine.reloadRecognition() else engine.retryInterrupted() },
                    onTryAnyway = { engine.tryAnyway() }.takeIf { state.mayInsist },
                    quickInstead = TinyAsrGerman.takeIf { state.quickInstead }?.let { quick ->
                        QuickInstead(downloadSize = quick.downloadLabel.takeIf { quick !in models.installed }, onUse = { engine.continueWithQuick() })
                    },
                    onChooseOther = { engine.chooseOtherRecognition() }.takeIf { state.triedWith != null && models.offered.any { it != state.triedWith } },
                    onDiscard = { engine.discardInterrupted() }
                )
            }
        }
    }
}
