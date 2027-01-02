package dev.bitsbots.tldh.ui.screens

import android.view.accessibility.AccessibilityManager
import android.view.inputmethod.EditorInfo
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.bitsbots.tldh.analysis.CorrectedText
import dev.bitsbots.tldh.analysis.Correction
import dev.bitsbots.tldh.analysis.CorrectionQuestion
import dev.bitsbots.tldh.analysis.TextPlace
import dev.bitsbots.tldh.analysis.WordRange
import dev.bitsbots.tldh.job.Draft
import dev.bitsbots.tldh.transcription.TranscriptWord
import dev.bitsbots.tldh.ui.TextChange
import dev.bitsbots.tldh.ui.UiText
import dev.bitsbots.tldh.ui.components.GlassEdge
import dev.bitsbots.tldh.ui.components.GlassPane
import dev.bitsbots.tldh.ui.components.GlassState
import dev.bitsbots.tldh.ui.components.GhostButton
import dev.bitsbots.tldh.ui.components.OutlineButton
import dev.bitsbots.tldh.ui.components.Pill
import dev.bitsbots.tldh.ui.components.PrimaryButton
import dev.bitsbots.tldh.ui.components.RoundIconButton
import dev.bitsbots.tldh.ui.components.TldhIcons
import dev.bitsbots.tldh.ui.theme.LocalReducedMotion
import dev.bitsbots.tldh.ui.theme.TldhColors
import dev.bitsbots.tldh.ui.theme.TldhGlass
import dev.bitsbots.tldh.ui.theme.TldhMotion
import dev.bitsbots.tldh.ui.theme.TldhShapes
import dev.bitsbots.tldh.ui.theme.TldhType
import dev.bitsbots.tldh.ui.theme.tabular
import kotlinx.coroutines.delay

/** What the user can do with a place of the text. All of it belongs to the text that is on the screen. */
class PlaceActions(
    /** Opens a place, or another one instead; null closes it. */
    val onOpen: (TextPlace?) -> Unit,
    /** What is typed so far; null goes back to only looking at the place. */
    val onType: (String?) -> Unit,
    /** This is what is said at the open place; empty: nothing. */
    val onCorrect: (String) -> Unit,
    /** "Stimmt so" */
    val onConfirm: () -> Unit,
    val onReset: () -> Unit,
    val onAnswer: (CorrectionQuestion, Boolean) -> Unit,
    val onUndo: () -> Unit,
    val onForgetChange: (TextChange) -> Unit,
    /** What the other recognition understood there; null if that is the same or there is none. */
    val otherAt: (TextPlace) -> List<TranscriptWord>?
)

/** What is needed to show an open place. Put together only when the place or the text changes, not for every letter. */
internal class OpenPlace(val text: CorrectedText, val place: TextPlace, actions: PlaceActions, marked: (TextPlace) -> Boolean) {
    val units = text.unitsIn(place)
    val words = units.flatMap { it.shown.of(text.words) }
    val shown = WordRange(units.first().shown.from, units.last().shown.to)

    /** The user has said something about exactly this place before. */
    val byUser = units.singleOrNull()?.takeIf { it.correction != null }
    val question = text.questions.firstOrNull { it.place == place }
    val other = if (question == null) actions.otherAt(place) else null
    val marked = byUser == null && question == null && marked(place)
    val gap = units.firstNotNullOfOrNull { unit -> unit.opening?.takeIf { it.clear }?.gap }
}

/** The room the keyboard and the pane leave is found out by the screen; the pane only says what can be done. */
private sealed interface PaneContent {
    class Open(val open: OpenPlace, val typed: Boolean) : PaneContent
    class Changed(val change: TextChange) : PaneContent
}

/**
 * Floating glass pane about the place that is open: listen again, take what the other recognition understood, type,
 * confirm. Right after a change it offers to take that back.
 */
@Composable
internal fun PlacePane(
    open: OpenPlace?,
    /** Read only where the field is, so that a letter does not build everything again. */
    draft: () -> Draft?,
    change: TextChange?,
    playing: Boolean,
    canPlay: Boolean,
    glass: GlassState,
    actions: PlaceActions,
    onPlay: () -> Unit,
    onStop: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val typing = draft()?.typed != null
    val content = open?.let { PaneContent.Open(it, typing) } ?: change?.let { PaneContent.Changed(it) }
    // Stays while the pane fades out.
    var last by remember { mutableStateOf<PaneContent?>(null) }
    LaunchedEffect(open, typing, change) { if (content != null) last = content }
    val reduced = LocalReducedMotion.current
    AnimatedVisibility(
        visible = content != null,
        modifier = modifier,
        enter = fadeIn(tween(if (reduced) 0 else TldhMotion.ENTER_MS, easing = TldhMotion.Enter)) +
            slideInVertically(tween(if (reduced) 0 else TldhMotion.ENTER_MS, easing = TldhMotion.Enter)) { it / 2 },
        exit = fadeOut(tween(if (reduced) 0 else 180)) + slideOutVertically(tween(if (reduced) 0 else 180)) { it / 2 }
    ) {
        // Less see-through than other panes: there is something to read and to type here.
        GlassPane(state = glass, shape = TldhShapes.Group, tint = TldhGlass.PaneTint.copy(alpha = 0.9f), edge = GlassEdge.Outline, modifier = Modifier.fillMaxWidth()) {
            when (val shown = content ?: last) {
                is PaneContent.Open -> Column(
                    // With large letters or a low screen it does not fit as a whole. Some of the text stays visible
                    // above it; the field shows the words around the place itself and needs the room more.
                    (if (shown.typed) Modifier else Modifier.atMost(0.7f))
                        .semantics { paneTitle = "Stelle im Transkript" }
                        .verticalScroll(rememberScrollState())
                        .padding(start = 18.dp, end = 6.dp, top = 8.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Header(shown.open, shown.typed, playing, canPlay, onPlay, onStop, onClose)
                    if (shown.typed) TypeContent(shown.open, draft, actions) else LookContent(shown.open, actions)
                }
                is PaneContent.Changed -> ChangeContent(shown.change, actions)
                null -> Unit
            }
        }
    }
}

private fun Modifier.atMost(share: Float): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(minHeight = 0, maxHeight = (constraints.maxHeight * share).toInt()))
    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
}

@Composable
private fun Header(open: OpenPlace, typing: Boolean, playing: Boolean, canPlay: Boolean, onPlay: () -> Unit, onStop: () -> Unit, onClose: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Column(
            Modifier
                .weight(1f)
                .semantics { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            if (typing) {
                Surroundings(open)
                return@Column
            }
            val quoted = "„${UiText.quoted(open.words.joinToString(" ") { it.text })}“"
            val title = when {
                open.words.isNotEmpty() -> if (open.gap == null) quoted else "$quoted und die Stelle ohne Text"
                open.byUser != null -> "Entfernt"
                open.gap != null -> "Hier fehlt Text"
                else -> "Hier könnte etwas fehlen"
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = TldhType.BodyStrong, modifier = Modifier.weight(1f, fill = false))
                if (open.byUser != null) Pill(text = "von dir", color = TldhColors.TextMuted)
            }
            val time = open.place.span?.let { if (open.gap != null) UiText.timeRange(it) else UiText.timestamp(it.startMs) }
            if (time != null) Text(time, style = TldhType.Caption.tabular(), color = TldhColors.TextMuted)
        }
        if (canPlay && open.place.span != null) {
            if (playing) {
                RoundIconButton(icon = TldhIcons.Stop, contentDescription = "Wiedergabe stoppen", onClick = onStop, iconSize = 18.dp)
            } else {
                RoundIconButton(icon = TldhIcons.Play, contentDescription = "Noch einmal abspielen", onClick = onPlay, iconSize = 18.dp)
            }
        }
        RoundIconButton(icon = TldhIcons.Close, contentDescription = "Stelle schließen", onClick = onClose, iconSize = 18.dp)
    }
}

private val TouchHeight = Modifier.heightIn(min = 48.dp)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LookContent(open: OpenPlace, actions: PlaceActions) {
    Column(Modifier.padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        open.byUser?.let { Text(UiText.byUser(it, open.text.recognized), style = TldhType.Small, color = TldhColors.TextMuted) }
        open.question?.let { Text(UiText.question(it.correction.text, it.correction.confirmed), style = TldhType.Small) }
        open.other?.let { Text(UiText.otherUnderstood(it, open.text.version.other), style = TldhType.Small, color = TldhColors.TextMuted) }
        SelectionRow(open, actions)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val question = open.question
            if (question != null) {
                OutlineButton("Übernehmen", onClick = { actions.onAnswer(question, true) }, height = 48.dp)
                OutlineButton("Nicht übernehmen", onClick = { actions.onAnswer(question, false) }, height = 48.dp)
            }
            val other = open.other.orEmpty()
            if (other.isNotEmpty()) {
                val text = other.joinToString(" ") { it.text }
                OutlineButton("„${UiText.quoted(text, maxChars = 40)}“ übernehmen", onClick = { actions.onCorrect(text) }, height = 48.dp)
            }
            OutlineButton("Selbst tippen", onClick = { actions.onType(open.words.joinToString(" ") { it.text }) }, height = 48.dp)
            if (open.marked) {
                OutlineButton(if (open.words.isEmpty()) "Hier fehlt nichts" else "Stimmt so", onClick = actions.onConfirm, height = 48.dp)
            }
            if (open.byUser != null) OutlineButton("Zurücksetzen", onClick = actions.onReset, height = 48.dp)
            if (open.words.isNotEmpty()) GhostButton("Entfernen", onClick = { actions.onCorrect("") }, modifier = TouchHeight, contentColor = TldhColors.Text)
        }
    }
}

/** One word more or less at either end. The signs stand where the words are: on the left what comes before. */
@Composable
private fun SelectionRow(open: OpenPlace, actions: PlaceActions) {
    val (text, place) = open.text to open.place

    @Composable
    fun Step(description: String, plus: Boolean, to: TextPlace?) = RoundIconButton(
        icon = if (plus) TldhIcons.Plus else TldhIcons.Minus,
        contentDescription = description,
        onClick = { to?.let(actions.onOpen) },
        enabled = to != null,
        iconSize = 20.dp
    )
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Step("Ein Wort davor dazunehmen", plus = true, remember(open) { text.wider(place, before = true) })
        Step("Das erste Wort weglassen", plus = false, remember(open) { text.narrower(place, before = true) })
        Text("Auswahl", style = TldhType.Caption, color = TldhColors.TextMuted, textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
        Step("Das letzte Wort weglassen", plus = false, remember(open) { text.narrower(place, before = false) })
        Step("Ein Wort danach dazunehmen", plus = true, remember(open) { text.wider(place, before = false) })
    }
}

private const val LARGE_LETTERS = 1.3f

/** The place among the words around it, so that it is always next to the field, also where the keyboard leaves no room for the text. */
@Composable
private fun Surroundings(open: OpenPlace) {
    val words = open.text.words
    // Few enough that the place itself is never cut off.
    val around = if (LocalDensity.current.fontScale > LARGE_LETTERS) 2 else 4
    val before = words.subList(maxOf(0, open.shown.from - around), open.shown.from).joinToString(" ") { it.text }
    val after = words.subList(open.shown.to, minOf(words.size, open.shown.to + around)).joinToString(" ") { it.text }
    val place = open.units.filter { it.isStep || open.words.isEmpty() }.joinToString(" ") { unit ->
        unit.shown.of(words).joinToString(" ") { it.text }.ifEmpty { "\u00A0?\u00A0" }
    }
    val text = buildAnnotatedString {
        if (open.shown.from > around) append("… ")
        if (before.isNotEmpty()) append("$before ")
        withStyle(SpanStyle(color = TldhColors.Text, fontWeight = FontWeight.Medium, background = TldhColors.Glow.copy(alpha = 0.34f))) {
            append(place)
        }
        if (after.isNotEmpty()) append(" $after")
        if (open.shown.to + around < words.size) append(" …")
    }
    Text(
        text,
        style = TldhType.Small,
        color = TldhColors.TextMuted,
        maxLines = 3,
        modifier = if (open.words.isNotEmpty()) Modifier else Modifier.semantics { contentDescription = "Zwischen „$before“ und „$after“" }
    )
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun TypeContent(open: OpenPlace, draft: () -> Draft?, actions: PlaceActions) {
    val before = remember(open) { open.words.joinToString(" ") { it.text } }
    var field by rememberSaveable(open.place.range.from, open.place.range.to, stateSaver = TextFieldValue.Saver) {
        val typed = draft()?.typed ?: before
        mutableStateOf(TextFieldValue(typed, TextRange(typed.length)))
    }
    val focus = remember { FocusRequester() }
    val said = Correction.clean(field.text)
    val possible = said.isNotEmpty() || before.isNotEmpty()

    @Composable
    fun Field(modifier: Modifier) {
        LaunchedEffect(Unit) { focus.requestFocus() }
        // What is said in a voice note is none of the keyboard's business: it is asked not to learn from it.
        InterceptPlatformTextInput(
            interceptor = { request, next ->
                next.startInputMethod(
                    PlatformTextInputMethodRequest { info ->
                        request.createInputConnection(info).also { info.imeOptions = info.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING }
                    }
                )
            }
        ) {
            OutlinedTextField(
                value = field,
                onValueChange = {
                    field = if (it.text.length <= Correction.MAX_CHARS) it else field
                    actions.onType(field.text)
                },
                textStyle = TldhType.Body,
                label = { Text("Was wird hier gesagt?") },
                maxLines = 3,
                shape = TldhShapes.Control,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (possible) actions.onCorrect(field.text) }),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = TldhColors.Text,
                    unfocusedTextColor = TldhColors.Text,
                    cursorColor = TldhColors.Glow,
                    selectionColors = TextSelectionColors(handleColor = TldhColors.Glow, backgroundColor = TldhColors.Glow.copy(alpha = 0.4f)),
                    focusedBorderColor = TldhColors.Glow,
                    unfocusedBorderColor = TldhColors.Muted,
                    focusedLabelColor = TldhColors.TextMuted,
                    unfocusedLabelColor = TldhColors.TextMuted,
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent
                ),
                modifier = modifier
                    .fillMaxWidth()
                    .focusRequester(focus)
            )
        }
    }

    @Composable
    fun Cancel() = GhostButton("Abbrechen", onClick = { actions.onType(null) }, modifier = TouchHeight, contentColor = TldhColors.Text)

    @Composable
    fun Save(modifier: Modifier) = PrimaryButton(
        text = if (said.isEmpty() && before.isNotEmpty()) "Entfernen" else "Übernehmen",
        onClick = { actions.onCorrect(field.text) },
        enabled = possible,
        modifier = modifier
    )
    val largeLetters = LocalDensity.current.fontScale > LARGE_LETTERS
    val wide = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() } >= 560.dp
    Column(Modifier.padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when {
            largeLetters -> {
                Field(Modifier)
                Save(Modifier)
                Cancel()
            }
            // A phone held sideways: with the keyboard there is hardly any height left.
            wide -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Field(Modifier.weight(1f))
                Cancel()
                Save(Modifier.width(144.dp))
            }
            else -> {
                Field(Modifier)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Cancel()
                    Save(Modifier.weight(1f))
                }
            }
        }
    }
}

private const val CHANGE_SHOWN_MS = 10_000L

/** "„Hose“ ist jetzt „Dose“." with "Rückgängig". Goes away by itself, later for those who need more time. */
@Composable
private fun ChangeContent(change: TextChange, actions: PlaceActions) {
    val accessibility = LocalAccessibilityManager.current
    LaunchedEffect(change) {
        if (!change.stored) return@LaunchedEffect
        delay(accessibility?.calculateRecommendedTimeoutMillis(CHANGE_SHOWN_MS, containsText = true, containsControls = true) ?: CHANGE_SHOWN_MS)
        actions.onForgetChange(change)
    }
    Row(
        modifier = Modifier.padding(start = 18.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Column(
            Modifier
                .weight(1f)
                .semantics { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(change.message, style = TldhType.Small)
            if (!change.stored) Text(UiText.NOT_STORED, style = TldhType.Small, color = TldhColors.Danger)
        }
        GhostButton("Rückgängig", onClick = actions.onUndo, modifier = TouchHeight, contentColor = TldhColors.Text)
        RoundIconButton(icon = TldhIcons.Close, contentDescription = "Hinweis schließen", onClick = { actions.onForgetChange(change) }, iconSize = 18.dp)
    }
}

/**
 * "Deine Korrektur: „…“, übernehmen?" for a correction from the other text that has no certain place in this one. It
 * says what stands there now, so that nobody has to look for it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun QuestionRow(question: CorrectionQuestion, text: CorrectedText, canPlay: Boolean, playing: Boolean, onPlay: () -> Unit, onAnswer: (Boolean) -> Unit) {
    Column(Modifier.padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(UiText.question(question.correction.text, question.correction.confirmed), style = TldhType.BodyStrong)
                Text(UiText.questionPlace(text.wordsIn(question.place)), style = TldhType.Small, color = TldhColors.TextMuted)
            }
            question.place.span?.takeIf { canPlay }?.let { PlayButton(time = UiText.timestamp(it.startMs), playing = playing, onClick = onPlay) }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlineButton("Übernehmen", onClick = { onAnswer(true) }, height = 48.dp)
            OutlineButton("Nicht übernehmen", onClick = { onAnswer(false) }, height = 48.dp)
        }
    }
}

/** True while a screen reader explores by touch. Then the transcript is divided into sentences that can be opened one by one. */
@Composable
internal fun rememberScreenReader(): Boolean {
    val manager = LocalContext.current.getSystemService(AccessibilityManager::class.java)
    var on by remember { mutableStateOf(manager.isTouchExplorationEnabled) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { on = it }
        manager.addTouchExplorationStateChangeListener(listener)
        onDispose { manager.removeTouchExplorationStateChangeListener(listener) }
    }
    return on
}
