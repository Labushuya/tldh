package dev.bitsbots.tldh.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.bitsbots.tldh.analysis.CorrectedText
import dev.bitsbots.tldh.analysis.CorrectionQuestion
import dev.bitsbots.tldh.analysis.CriticalFinding
import dev.bitsbots.tldh.analysis.Difference
import dev.bitsbots.tldh.analysis.NoteFormatter
import dev.bitsbots.tldh.analysis.ReplySuggestions
import dev.bitsbots.tldh.analysis.ReplyTone
import dev.bitsbots.tldh.analysis.TextPlace
import dev.bitsbots.tldh.analysis.TextUnit
import dev.bitsbots.tldh.analysis.WordMark
import dev.bitsbots.tldh.analysis.WordRange
import dev.bitsbots.tldh.audio.SnippetPlayer
import dev.bitsbots.tldh.job.Drafts
import dev.bitsbots.tldh.summarization.AudioSummary
import dev.bitsbots.tldh.transcription.ConfidenceLevel
import dev.bitsbots.tldh.transcription.SpeechGap
import dev.bitsbots.tldh.transcription.TranscriptionOutcome
import dev.bitsbots.tldh.ui.SecondPass
import dev.bitsbots.tldh.ui.TextChange
import dev.bitsbots.tldh.ui.TldhUiState
import dev.bitsbots.tldh.ui.UiText
import dev.bitsbots.tldh.ui.components.GhostButton
import dev.bitsbots.tldh.ui.components.GlassScaffold
import dev.bitsbots.tldh.ui.components.Group
import dev.bitsbots.tldh.ui.components.GroupDivider
import dev.bitsbots.tldh.ui.components.IconRow
import dev.bitsbots.tldh.ui.components.MarkEmphasis
import dev.bitsbots.tldh.ui.components.MarkStyle
import dev.bitsbots.tldh.ui.components.MarkedText
import dev.bitsbots.tldh.ui.components.OutlineButton
import dev.bitsbots.tldh.ui.components.Pill
import dev.bitsbots.tldh.ui.components.RoundIconButton
import dev.bitsbots.tldh.ui.components.SegmentedControl
import dev.bitsbots.tldh.ui.components.TextMark
import dev.bitsbots.tldh.ui.components.TldhIcons
import dev.bitsbots.tldh.ui.components.rememberGlassState
import dev.bitsbots.tldh.ui.components.rememberPressScale
import dev.bitsbots.tldh.ui.copyToClipboard
import dev.bitsbots.tldh.ui.theme.LocalReducedMotion
import dev.bitsbots.tldh.ui.theme.TldhColors
import dev.bitsbots.tldh.ui.theme.TldhMotion
import dev.bitsbots.tldh.ui.theme.TldhShapes
import dev.bitsbots.tldh.ui.theme.TldhType
import dev.bitsbots.tldh.ui.theme.tabular
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

private const val MAX_CHECKS_SHOWN = 6
private const val COLLAPSED_WORDS = 60

/** Around a single word: what was said before and after it. */
private const val WORD_CONTEXT_MS = 600L
private const val POSSIBLE_GAP_SIGN = "…?"
private const val REMOVED_SIGN = "–"
private const val NO_PLAYBACK = "Anhören geht nicht: Die Audiokopie fehlt oder ist beschädigt."

/**
 * @param secondPass gives null if "Genau" has nothing to do with this result. Asked only where it is shown, so that
 * not every percent builds the whole screen again. [drafts] and [change] are read in the same way, for every letter.
 */
@Composable
fun ResultScreen(
    result: TldhUiState.Result,
    secondPass: () -> SecondPass?,
    check: CheckActions,
    drafts: () -> Drafts,
    change: () -> TextChange?,
    places: PlaceActions,
    markUncertain: Boolean,
    tone: ReplyTone,
    onToneChange: (ReplyTone) -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val glass = rememberGlassState()
    val player = remember { SnippetPlayer() }
    DisposableEffect(player) { onDispose { player.stop() } }
    var playing by remember { mutableStateOf<TextPlace?>(null) }
    var playJob by remember { mutableStateOf<Job?>(null) }
    var copied by remember { mutableStateOf<String?>(null) }
    var showDetails by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied != null) {
            delay(1800)
            copied = null
        }
    }
    val summary = result.summary
    val transcription = result.transcription
    val canPlay = transcription.pcmFile != null
    val checked = result.checked
    val text = result.text
    val currentDrafts by rememberUpdatedState(drafts)
    // Only the place, not what is typed for it: the transcript reads this.
    val place by remember(text.version) { derivedStateOf { currentDrafts().of(text.version)?.place } }
    // The row it was opened from; null for a word of the transcript.
    var openedRow by rememberSaveable { mutableStateOf<String?>(null) }
    val scroll = rememberScrollState()
    val reading = remember { ReadingPlace() }
    reading.Keep(version = checked != null, scroll = scroll)
    remember(text) { text.also { reading.hold() } }
    LaunchedEffect(text) {
        withFrameNanos { }
        reading.release()
    }

    fun stop() {
        playJob?.cancel()
        player.stop()
        playing = null
    }

    fun play(place: TextPlace) {
        if (playing == place) {
            stop()
            return
        }
        val pcm = transcription.pcmFile ?: return
        val span = place.span ?: return
        // Of speech without text exactly that part; anything else says little without the words around it.
        val contextMs = if (text.unitsIn(place).singleOrNull()?.opening?.clear == true) 0 else WORD_CONTEXT_MS
        playJob?.cancel()
        playing = null
        playJob = scope.launch {
            try {
                player.play(pcm, transcription.sampleRate, span.startMs, span.endMs, contextMs) { playing = place }
            } catch (cancelled: CancellationException) {
                // Another snippet may be playing by now.
                throw cancelled
            } catch (_: Exception) {
                player.stop()
            }
            playing = null
        }
    }

    /** Plays a place and opens it, to say what is really said there. */
    fun open(wanted: TextPlace, row: String? = null) {
        val typed = drafts().of(text.version)?.typed
        val before = place?.let { text.wordsIn(it) }.orEmpty().joinToString(" ") { it.text }
        // What is typed already is not given up for a touch on another word. Listening to that one is fine.
        if (typed == null || typed == before) {
            openedRow = row
            if (place != wanted) places.onOpen(wanted)
        }
        play(wanted)
    }

    fun close() {
        stop()
        places.onOpen(null)
    }

    // What plays belongs to the text that was on the screen before.
    DisposableEffect(text.version) { onDispose { stop() } }

    // Back closes the place first. Without this, it would end the whole voice note.
    BackHandler(enabled = place != null) { if (drafts().of(text.version)?.typed != null) places.onType(null) else close() }

    val marked: (TextPlace) -> Boolean = { wanted -> text.unitsIn(wanted).any { unit -> unit.opening != null || (unit.correction == null && isMarked(result, unit)) } }
    val opened = remember(text, place) { place?.takeIf { text.unitsIn(it).isNotEmpty() }?.let { OpenPlace(text, it, places, marked) } }

    // Where the pane begins. It rests on the keyboard, so this is also what the keyboard leaves of the text.
    var paneTop by remember { mutableStateOf<Float?>(null) }
    var pageBottom by remember { mutableFloatStateOf(0f) }
    val reduced = LocalReducedMotion.current
    val room = with(LocalDensity.current) { 20.dp.toPx() }
    LaunchedEffect(opened, openedRow) {
        val focus = ReadingPlace.Focus(openedRow, opened?.shown ?: return@LaunchedEffect)
        reading.focus = focus
        snapshotFlow { paneTop to scroll.maxValue }.collectLatest { (below, _) ->
            // Moves the text only as far as the pane would cover the place, and together with the keyboard.
            while (below != null) {
                withFrameNanos { }
                val hidden = reading.hidden(focus, below, room)
                if (abs(hidden) < 1f || scroll.scrollBy(if (reduced || abs(hidden) < 4f) hidden else hidden * 0.35f) == 0f) break
            }
        }
    }

    fun copy(key: String, text: String) {
        context.copyToClipboard(text)
        copied = key
    }

    GlassScaffold(
        glass = glass,
        scrollState = scroll,
        topBar = {
            Column(Modifier.onGloballyPositioned { reading.bar = it }) {
                ScreenTitleBar(
                    icon = TldhIcons.Close,
                    iconDescription = "Schließen und Session löschen",
                    title = result.title,
                    subtitle = result.subtitle,
                    onIcon = onClose
                ) {
                    RoundIconButton(
                        icon = if (copied == "all") TldhIcons.Check else TldhIcons.Copy,
                        contentDescription = if (copied == "all") "Alles kopiert" else "Alles kopieren",
                        onClick = { copy("all", formatSummary(result)) },
                        tint = if (copied == "all") TldhColors.Success else TldhColors.TextMuted,
                        iconSize = 22.dp
                    )
                }
                secondPass()?.let { CheckLine(it, accurateShown = checked != null, check) }
            }
        },
        overlay = {
            PlacePane(
                open = opened,
                draft = { drafts().of(text.version) },
                change = change(),
                playing = opened != null && playing == opened.place,
                canPlay = canPlay,
                glass = glass,
                actions = places,
                onPlay = { opened?.let { play(it.place) } },
                onStop = { stop() },
                onClose = { close() },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime).union(WindowInsets.statusBars))
                    .padding(16.dp)
                    .widthIn(max = 600.dp)
                    .onGloballyPositioned {
                        paneTop = it.positionInRoot().y.takeIf { _ -> it.size.height > 0 }
                        pageBottom = it.findRootCoordinates().size.height.toFloat()
                    }
            )
        }
    ) {
        Column(Modifier.padding(top = 20.dp)) {
            Column(reading.section("summary", scroll).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                if (transcription.muchMissing) MissingHint(transcription)
                TldrSection(result, markUncertain)
            }
            Column(reading.section("checks", scroll)) {
                if (text.units.isNotEmpty()) {
                    ChecksSection(
                        result = result,
                        checks = remember(result) { checksBesides(result) },
                        canPlay = canPlay,
                        playing = playing,
                        reading = reading,
                        onOpen = { place, row -> open(place, row) },
                        onPlay = { play(it) },
                        onAnswer = places.onAnswer,
                        modifier = Modifier.padding(bottom = 32.dp)
                    )
                }
            }
            Column(reading.section("keypoints", scroll)) { KeyPointsSection(summary, Modifier.padding(bottom = 32.dp)) }
            Column(reading.section("replies", scroll)) {
                summary.replies?.let { replies ->
                    RepliesSection(
                        replies = replies,
                        note = summary.note,
                        tone = tone,
                        onToneChange = onToneChange,
                        copied = copied,
                        onCopy = { key, text -> copy(key, text) },
                        modifier = Modifier.padding(bottom = 32.dp)
                    )
                }
            }
            if (summary.transcript != null || text.checkedByUser > 0) {
                TranscriptSection(
                    transcript = summary.transcript.orEmpty(),
                    result = result,
                    reading = reading,
                    markUncertain = markUncertain,
                    canPlay = canPlay,
                    playing = playing,
                    selected = { place },
                    onOpen = { place, row -> open(place, row) },
                    modifier = reading.section("transcript", scroll)
                )
            }
        }
        Column(
            modifier = Modifier.padding(top = 40.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            GroupDivider(inset = 0.dp)
            Spacer(Modifier.height(14.dp))
            OutlineButton(
                text = "Session löschen",
                icon = TldhIcons.Trash,
                contentColor = TldhColors.Danger,
                onClick = onClose,
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                "Audio und Transkript werden auch beim Schließen gelöscht.",
                style = TldhType.Caption,
                color = TldhColors.TextMuted,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp)
            )
            val rotation by animateFloatAsState(if (showDetails) 180f else 0f, tween(200, easing = TldhMotion.Enter), label = "details")
            GhostButton(
                text = "Technische Details",
                onClick = { showDetails = !showDetails },
                trailingIcon = TldhIcons.ChevronDown,
                trailingRotation = rotation,
                modifier = Modifier.padding(top = 8.dp)
            )
            AnimatedVisibility(visible = showDetails) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(horizontal = 12.dp)) {
                    (summary.technicalDetails + summary.warnings).forEach { detail ->
                        Text("· $detail", style = TldhType.Caption, color = TldhColors.TextMuted)
                    }
                }
            }
        }
        RoomForPane(open = opened != null, height = { paneTop?.let { pageBottom - it } ?: 0f })
    }
}

/** Below the end of the page, as high as what covers it, so that the last words can be moved above the pane, too. */
@Composable
private fun RoomForPane(open: Boolean, height: () -> Float) {
    val wanted = if (open) height() else 0f
    // At once when it is needed; slowly when it goes, or the page would jump.
    val room by animateFloatAsState(wanted, if (open || LocalReducedMotion.current) snap<Float>() else tween(TldhMotion.MOVE_MS, easing = TldhMotion.Enter), label = "room")
    Spacer(Modifier.height(with(LocalDensity.current) { room.toDp() }))
}

/** A word that is unsure, or that the other recognition understood in another way. */
private fun isMarked(result: TldhUiState.Result, unit: TextUnit): Boolean = (unit.shown.from until unit.shown.to).any { word ->
    result.checked?.comparison?.marks?.containsKey(word) ?: (result.text.words[word].confidence != ConfidenceLevel.SICHER)
}

/** First of all when a lot of speech has no text: the summary below is built from what is left. */
@Composable
private fun MissingHint(transcription: TranscriptionOutcome) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
        Icon(TldhIcons.Warning, contentDescription = null, tint = TldhColors.Danger, modifier = Modifier.size(20.dp))
        Text(UiText.missingHint(transcription.gaps, transcription.hasTranscript), style = TldhType.Small, modifier = Modifier.weight(1f))
    }
}

/** Unsure words that are not already part of a difference listed above them. */
private fun checksBesides(result: TldhUiState.Result): List<CriticalFinding> =
    result.summary.checks.filter { check -> result.checked?.critical.orEmpty().none { check.wordIndex in it.difference.accurate } }

@Composable
private fun TldrSection(result: TldhUiState.Result, markUncertain: Boolean) {
    val summary = result.summary
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Kurz gesagt", style = TldhType.Small, color = TldhColors.TextMuted, modifier = Modifier.semantics { heading() })
        val spans = if (markUncertain) {
            val differences = result.checked?.critical.orEmpty().flatMap { finding ->
                finding.difference.accurate.of(result.transcription.words).map { Triple(finding.sentence, it.text, true) }
            }
            UiText.marksIn(
                summary.tldr,
                differences + summary.checks.map { Triple(it.sentence, it.word.text, it.word.confidence == ConfidenceLevel.SEHR_UNSICHER) }
            )
        } else {
            emptyList()
        }
        val marks = spans.map { TextMark(it.start, it.end, if (it.strong) MarkStyle.Wavy else MarkStyle.Dotted) }
        MarkedText(text = AnnotatedString(summary.tldr), marks = marks, style = TldhType.Tldr)
        Text("Wörtlich aus dem Transkript, nichts dazuerfunden", style = TldhType.Caption, color = TldhColors.TextMuted)
    }
}

/**
 * What to check by ear, each with a button to hear that moment: first corrections from the other text nobody can say
 * the place of, then numbers, times and negations "Schnell" and "Genau" disagree about, then speech without any text,
 * then meaning-critical words (negations, times, numbers, conditions, modal verbs) that were recognized with low
 * confidence, the most important ones first. What the user has corrected or confirmed is not here any more.
 */
@Composable
private fun ChecksSection(
    result: TldhUiState.Result,
    checks: List<CriticalFinding>,
    canPlay: Boolean,
    playing: TextPlace?,
    reading: ReadingPlace,
    onOpen: (TextPlace, String) -> Unit,
    onPlay: (TextPlace) -> Unit,
    onAnswer: (CorrectionQuestion, Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    var showAll by rememberSaveable { mutableStateOf(false) }
    val text = result.text
    val checked = result.checked
    val questions = text.questions
    val gaps = remember(text) { text.units.filter { it.opening?.clear == true } }
    val differences = checked?.critical.orEmpty()
    val count = questions.size + gaps.size + differences.size + checks.size

    /** Opens its place with a touch anywhere on the row; the button does the same and can stop. */
    @Composable
    fun OpenableRow(key: String, place: TextPlace, content: @Composable (Modifier, Boolean, () -> Unit) -> Unit) {
        GroupDivider(inset = 20.dp)
        val open = { onOpen(place, key) }
        content(reading.row(key).clickable(onClickLabel = if (canPlay) "Anhören und berichtigen" else "Berichtigen", onClick = open), playing == place, open)
    }
    Group(modifier) {
        if (count == 0) {
            IconRow(
                icon = TldhIcons.Check,
                iconTint = TldhColors.Success,
                title = if (text.checkedByUser > 0) "Keine Stelle mehr offen" else "Nichts Kritisches unsicher erkannt",
                subtitle = if (text.checkedByUser > 0) "Was unsicher war, hast du geprüft." else "Verneinungen, Zeiten und Zahlen wurden sicher erkannt.",
                titleStyle = TldhType.BodyStrong
            )
        } else {
            Row(
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top
            ) {
                Icon(TldhIcons.Warning, contentDescription = null, tint = TldhColors.Unsure, modifier = Modifier.padding(top = 1.dp).size(22.dp))
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        if (count == 1) "1 Stelle prüfen" else "$count Stellen prüfen",
                        style = TldhType.BodyStrong,
                        modifier = Modifier.semantics { heading() }
                    )
                    val reason = when {
                        questions.isNotEmpty() -> "Bei deiner Korrektur ist unklar, wo sie in diesen Text gehört."
                        differences.isNotEmpty() -> "Hier sind sich „Genau“ und „Schnell“ nicht einig, oder etwas ist unsicher oder fehlt."
                        gaps.isEmpty() -> "Diese Wörter können die Aussage ändern und sind unsicher erkannt."
                        checks.isEmpty() -> "Hier wird gesprochen, aber der Text fehlt."
                        else -> "Hier fehlt Text, oder ein wichtiges Wort ist unsicher erkannt."
                    }
                    Text(reason, style = TldhType.Small, color = TldhColors.TextMuted)
                    if (!canPlay) Text(NO_PLAYBACK, style = TldhType.Small, color = TldhColors.TextMuted)
                }
            }
            questions.forEach { question ->
                GroupDivider(inset = 20.dp)
                QuestionRow(question, text, canPlay, playing = playing == question.place, onPlay = { onPlay(question.place) }, onAnswer = { onAnswer(question, it) })
            }
            val shown = if (showAll) count else (MAX_CHECKS_SHOWN - questions.size).coerceAtLeast(0)
            differences.take(shown).forEach { finding ->
                val difference = finding.difference
                val place = remember(finding) { placeOf(text, difference) } ?: return@forEach
                OpenableRow(differenceKey(difference), place) { row, playing, open ->
                    DifferenceRow(finding, text.words, checked?.quickWords.orEmpty(), canPlay, playing, onPlay = open, modifier = row)
                }
            }
            gaps.take((shown - differences.size).coerceAtLeast(0)).forEach { unit ->
                val gap = unit.opening?.gap ?: return@forEach
                OpenableRow(gapKey(gap), unit.place) { row, playing, open -> GapCheckRow(gap, canPlay, playing, onPlay = open, modifier = row) }
            }
            checks.take((shown - gaps.size - differences.size).coerceAtLeast(0)).forEach { check ->
                OpenableRow("check-${check.wordIndex}", remember(check) { text.unitAt(check.wordIndex).place }) { row, playing, open ->
                    CheckRow(check, canPlay, playing, onPlay = open, modifier = row)
                }
            }
            if (count > MAX_CHECKS_SHOWN && !showAll) {
                GroupDivider(inset = 20.dp)
                GhostButton(
                    text = "Alle $count Stellen anzeigen",
                    onClick = { showAll = true },
                    contentColor = TldhColors.Text,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }
    }
}

/** The words of a difference as they are shown, or the mark where only "Schnell" heard something. */
private fun placeOf(text: CorrectedText, difference: Difference): TextPlace? =
    if (!difference.accurate.isEmpty) text.placeOf(difference.accurate) else text.units.firstOrNull { it.opening?.difference?.quick == difference.quick }?.place

@Composable
private fun GapCheckRow(gap: SpeechGap, canPlay: Boolean, playing: Boolean, onPlay: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Nicht verstanden", style = TldhType.BodyStrong)
                Pill(text = UiText.gapLength(gap.durationMs), color = TldhColors.Danger)
            }
            Text(UiText.timeRange(gap), style = TldhType.Small.tabular(), color = TldhColors.TextMuted)
        }
        if (canPlay) PlayButton(time = UiText.timestamp(gap.startMs), playing = playing, onClick = onPlay)
    }
}

@Composable
private fun CheckRow(check: CriticalFinding, canPlay: Boolean, playing: Boolean, onPlay: () -> Unit, modifier: Modifier = Modifier) {
    val veryUnsure = check.word.confidence == ConfidenceLevel.SEHR_UNSICHER
    val word = UiText.quoted(check.word.text)
    Row(
        modifier = modifier.padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("„$word“", style = TldhType.BodyStrong.copy(fontWeight = FontWeight.Bold))
                Pill(
                    text = "${check.category.label} · ${(check.word.probability * 100).toInt()} %",
                    color = if (veryUnsure) TldhColors.Danger else TldhColors.Unsure
                )
            }
            val range = UiText.findWord(check.sentence, check.word.text)
            val style = if (veryUnsure) MarkStyle.Wavy else MarkStyle.Dotted
            val marks = range?.let { listOf(TextMark(it.first, it.last + 1, style)) }.orEmpty()
            val text = buildAnnotatedString {
                append(check.sentence)
                marks.forEach { addStyle(MarkEmphasis, it.start, it.end) }
            }
            MarkedText(text = text, marks = marks, style = TldhType.Small, color = TldhColors.TextMuted)
        }
        check.word.startMs?.takeIf { canPlay }?.let { start ->
            PlayButton(time = UiText.timestamp(start), playing = playing, onClick = onPlay)
        }
    }
}

@Composable
internal fun PlayButton(time: String, playing: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val scale = rememberPressScale(interaction)
    val background by animateColorAsState(
        targetValue = if (playing) TldhColors.Accent else TldhColors.Accent.copy(alpha = 0f),
        animationSpec = tween(TldhMotion.PRESS_MS, easing = TldhMotion.Enter),
        label = "playBackground"
    )
    Row(
        modifier = Modifier
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
            }
            .widthIn(min = 72.dp)
            .height(48.dp)
            .clip(TldhShapes.Pill)
            .background(background)
            .border(1.dp, TldhColors.Muted, TldhShapes.Pill)
            .clickable(interactionSource = interaction, indication = LocalIndication.current, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = if (playing) "Wiedergabe stoppen" else "Stelle bei $time abspielen" }
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (playing) {
            EqualizerBars(color = TldhColors.Text)
        } else {
            Icon(TldhIcons.Play, contentDescription = null, tint = TldhColors.Text, modifier = Modifier.size(14.dp))
        }
        Text(time, style = TldhType.Label.tabular())
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun KeyPointsSection(summary: AudioSummary, modifier: Modifier = Modifier) {
    val sections = listOf(
        Triple("Fragen an dich", summary.questions, false),
        Triple("Termine & Zahlen", summary.datesAndNumbers, true),
        Triple("Aufgaben & Bitten", summary.tasks, false)
    ).filter { it.second.isNotEmpty() }
    if (sections.isEmpty()) return
    Column(modifier) {
        sections.forEachIndexed { index, (title, items, chips) ->
            if (index > 0) GroupDivider(inset = 0.dp)
            Column(
                modifier = Modifier.padding(top = if (index > 0) 18.dp else 0.dp, bottom = if (index < sections.lastIndex) 18.dp else 0.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(title, style = TldhType.BodyStrong, modifier = Modifier.semantics { heading() })
                if (chips) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items.forEach { InfoChip(it, mark = summary.unsurePhrases[it]?.let(::markStyle)) }
                    }
                } else {
                    items.forEach { Text(it, style = TldhType.Body) }
                }
            }
        }
    }
}

/**
 * Reply suggestions for the detected kind of message, in three tones. Tapping a reply copies it,
 * ready to paste into the chat; the note button copies the content as a note.
 */
@Composable
private fun RepliesSection(
    replies: ReplySuggestions,
    note: String?,
    tone: ReplyTone,
    onToneChange: (ReplyTone) -> Unit,
    copied: String?,
    onCopy: (String, String) -> Unit,
    modifier: Modifier = Modifier
) {
    Group(modifier) {
        Column(
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Antworten", style = TldhType.BodyStrong, modifier = Modifier.semantics { heading() })
                Text("Erkannt: ${replies.intent.label}", style = TldhType.Caption, color = TldhColors.TextMuted)
            }
            SegmentedControl(
                options = ReplyTone.entries,
                selected = tone,
                label = { it.label },
                onSelect = onToneChange
            )
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                replies.byTone.getValue(tone).forEachIndexed { index, reply ->
                    val key = "reply-${tone.name}-$index"
                    ReplyButton(text = reply, copied = copied == key, onClick = { onCopy(key, reply) })
                }
            }
            Text(
                "Antippen kopiert. In WhatsApp ins Eingabefeld tippen und einfügen.",
                style = TldhType.Caption,
                color = TldhColors.TextMuted,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
            note?.let { text ->
                OutlineButton(
                    text = if (copied == "note") "Notiz kopiert" else "Als Notiz kopieren",
                    icon = if (copied == "note") TldhIcons.Check else TldhIcons.Note,
                    contentColor = if (copied == "note") TldhColors.Success else TldhColors.Text,
                    onClick = { onCopy("note", text) },
                    height = 48.dp,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun ReplyButton(text: String, copied: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val scale = rememberPressScale(interaction)
    val border by animateColorAsState(
        targetValue = if (copied) TldhColors.Success else TldhColors.Divider,
        animationSpec = tween(TldhMotion.ENTER_MS, easing = TldhMotion.Enter),
        label = "replyBorder"
    )
    Row(
        modifier = Modifier
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
            }
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(TldhShapes.Inner)
            .background(TldhColors.SurfaceRaised)
            .border(1.dp, border, TldhShapes.Inner)
            .clickable(interactionSource = interaction, indication = LocalIndication.current, role = Role.Button, onClickLabel = "Antwort kopieren", onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text, style = TldhType.Row, modifier = Modifier.weight(1f))
        if (copied) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(TldhIcons.Check, contentDescription = null, tint = TldhColors.Success, modifier = Modifier.size(16.dp))
                Text("Kopiert", style = TldhType.Caption.copy(fontWeight = FontWeight.Medium), color = TldhColors.Success)
            }
        } else {
            Icon(TldhIcons.Copy, contentDescription = null, tint = TldhColors.TextMuted, modifier = Modifier.size(18.dp))
        }
    }
}

/**
 * The transcript with uncertain words marked twice (tint plus dotted or wavy underline). Tapping any word plays the
 * moment around it and opens it for a correction. Speech without text has a row of its own between the words; where
 * something only may be missing, or the user has taken something out, there is a small mark in the line.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TranscriptSection(
    transcript: String,
    result: TldhUiState.Result,
    reading: ReadingPlace,
    markUncertain: Boolean,
    canPlay: Boolean,
    playing: TextPlace?,
    /** Read only while drawing and in the small marks. */
    selected: () -> TextPlace?,
    onOpen: (TextPlace, String?) -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val text = result.text
    val words = text.words
    val checked = result.checked
    val collapsible = if (words.isNotEmpty()) words.size > COLLAPSED_WORDS else transcript.length > 240
    val reduced = LocalReducedMotion.current
    val rotation by animateFloatAsState(if (expanded) 180f else 0f, tween(200, easing = TldhMotion.Enter), label = "chevron")
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Transkript", style = TldhType.BodyStrong, modifier = Modifier.semantics { heading() })
            if (collapsible) {
                GhostButton(
                    text = if (expanded) "Einklappen" else "Ganz anzeigen",
                    onClick = { expanded = !expanded },
                    trailingIcon = TldhIcons.ChevronDown,
                    trailingRotation = rotation
                )
            }
        }
        val showAll = expanded || !collapsible
        val sizeModifier = if (reduced) Modifier else Modifier.animateContentSize(tween(TldhMotion.MOVE_MS, easing = TldhMotion.Enter))
        val bySentence = rememberScreenReader()
        // Built once per transcript/state, not on every recomposition of the result screen.
        val small = remember(result, markUncertain) { smallMarks(result, markUncertain) }
        val blocks = remember(result, transcript, small, markUncertain, showAll, bySentence) {
            reading.newTranscript(words)
            renderTranscript(transcript, result, small, markUncertain, showAll, bySentence)
        }
        val currentPlaying by rememberUpdatedState(playing)
        val currentOnOpen by rememberUpdatedState(onOpen)
        val inlineMarks = remember(small, canPlay) {
            small.associate { mark ->
                mark.key to InlineTextContent(Placeholder(36.sp, 24.sp, PlaceholderVerticalAlign.TextCenter)) {
                    InlineMark(
                        mark,
                        playing = currentPlaying == mark.unit.place,
                        selected = { selected()?.covers(mark.unit.place) == true },
                        onTap = { currentOnOpen(mark.unit.place, null) }.takeIf { canPlay || mark.unit.correction != null }
                    )
                }
            }
        }

        fun tapped(block: TranscriptBlock.Words, offset: Int) {
            val mark = block.inline.firstOrNull { offset >= it.first.start && offset <= it.first.end }?.second
            if (mark != null) {
                if (canPlay || mark.unit.correction != null) onOpen(mark.unit.place, null)
                return
            }
            val word = block.starts.indexOfLast { it <= offset }
            if (word < 0 || offset > block.ends[word] + 1) return
            onOpen(placeAt(result, block.firstWord + word), null)
        }
        Column(
            // animateContentSize clips; the underline of the last line needs a little room below the text.
            modifier = sizeModifier.padding(bottom = 2.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            blocks.forEach { block ->
                when (block) {
                    is TranscriptBlock.Gap -> {
                        val key = "row-${gapKey(block.gap)}"
                        GapRow(
                            block.gap,
                            canPlay,
                            playing = playing == block.place,
                            selected = { selected()?.covers(block.place) == true },
                            onOpen = { onOpen(block.place, key) },
                            modifier = reading.row(key)
                        )
                    }
                    is TranscriptBlock.Words -> MarkedText(
                        text = block.text,
                        marks = block.marks,
                        style = TldhType.Transcript,
                        modifier = Modifier
                            .onGloballyPositioned { reading.block(block.firstWord, block.starts, block.ends, coordinates = it) }
                            .then(if (bySentence && block.starts.isNotEmpty()) Modifier.openable(result, block, canPlay, onOpen) else Modifier),
                        maxLines = if (showAll || words.isNotEmpty()) Int.MAX_VALUE else 4,
                        inlineContent = inlineMarks,
                        onLayout = { reading.block(block.firstWord, block.starts, block.ends, layout = it) },
                        selected = { selected()?.let { block.charactersOf(text, it) } },
                        onTap = if (block.text.isNotEmpty() && text.units.isNotEmpty()) { offset -> tapped(block, offset) } else null
                    )
                }
            }
        }
        val showsUncertain = markUncertain && remember(result) {
            checked?.comparison?.marks?.isNotEmpty() ?: words.any { it.confidence != ConfidenceLevel.SICHER }
        }
        val showsPossibleGaps = small.any { it.unit.opening != null }
        val showsOwn = remember(text) { text.units.any { it.changed } }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (showsUncertain && checked == null) {
                LegendItem(word = "gepunktet", meaning = "unsicher", style = MarkStyle.Dotted)
                LegendItem(word = "wellig", meaning = "sehr unsicher", style = MarkStyle.Wavy)
            }
            if (showsUncertain && checked != null) {
                LegendItem(word = "wellig", meaning = "bitte prüfen", style = MarkStyle.Wavy)
                LegendItem(word = "gepunktet", meaning = "unsicher oder von „Schnell“ anders verstanden", style = MarkStyle.Faint)
            }
            if (showsOwn) LegendItem(word = "unterstrichen", meaning = "von dir", style = MarkStyle.Own)
            if (showsPossibleGaps) Text("$POSSIBLE_GAP_SIGN hier könnte etwas fehlen", style = TldhType.Caption, color = TldhColors.TextMuted)
            if (words.isNotEmpty() && !showsUncertain && markUncertain && !showsPossibleGaps && transcription(result).gaps.isEmpty() && text.checkedByUser == 0) {
                Text(
                    if (checked == null) "Alle Wörter wurden sicher erkannt." else "„Genau“ war sich überall sicher, und „Schnell“ hat dasselbe verstanden.",
                    style = TldhType.Caption, color = TldhColors.TextMuted
                )
            }
            if (words.isNotEmpty()) {
                val tap = when {
                    !canPlay -> "$NO_PLAYBACK Antippen berichtigt ein Wort."
                    bySentence -> "Antippen spielt einen Satz ab. Dann kannst du ihn berichtigen."
                    else -> "Antippen spielt ein Wort ab. Dann kannst du es berichtigen."
                }
                Text(tap, style = TldhType.Caption, color = TldhColors.TextMuted)
            }
        }
        if (transcription(result).mayOmitWords) {
            Text("Bei „Schnell“ können einzelne Wörter fehlen.", style = TldhType.Caption, color = TldhColors.TextMuted)
        }
    }
}

private fun transcription(result: TldhUiState.Result): TranscriptionOutcome = result.transcription

/** What a touch on a word opens: all of what was corrected together, understood differently, or asked about. */
private fun placeAt(result: TldhUiState.Result, word: Int): TextPlace {
    val text = result.text
    val unit = text.unitAt(word)
    text.questions.firstOrNull { question -> !question.place.range.isEmpty && question.place.covers(unit.place) }?.let { return it.place }
    val difference = if (unit.correction == null) result.checked?.comparison?.at(word) else null
    return if (difference != null) text.placeOf(difference.accurate) else unit.place
}

/** For a screen reader a sentence is one thing that can be opened. In the pane it can be made shorter. */
private fun Modifier.openable(result: TldhUiState.Result, block: TranscriptBlock.Words, canPlay: Boolean, onOpen: (TextPlace, String?) -> Unit): Modifier {
    val shown = WordRange(block.firstWord, block.firstWord + block.starts.size)
    val byUser = (shown.from until shown.to).any { result.text.unitAt(it).changed } || block.inline.any { it.second.unit.changed }
    return semantics {
        if (byUser) stateDescription = "Enthält eine Korrektur von dir"
        onClick(label = if (canPlay) "Anhören und berichtigen" else "Berichtigen") {
            onOpen(result.text.placeOf(shown), null)
            true
        }
    }
}

/** A small sign in the line: something may be missing here, or the user has taken something out. */
private class SmallMark(
    val key: String,
    val unit: TextUnit,
    /** What a screen reader says, and what it reads in the flow of the text. */
    val description: String,
    val spoken: String,
    val sign: String,
    /** About a number, a time or a negation. */
    val strong: Boolean = false
)

private fun smallMarks(result: TldhUiState.Result, markUncertain: Boolean): List<SmallMark> {
    val text = result.text
    val onlyQuick = if (markUncertain) text.units.mapNotNull { it.opening?.takeIf { opening -> opening.difference != null }?.position }.toSet() else emptySet()
    return text.units.mapNotNull { unit ->
        val opening = unit.opening
        val difference = opening?.difference
        when {
            unit.changed && unit.shown.isEmpty ->
                SmallMark("removed-${unit.range.from}", unit, "Hier hast du „${UiText.quoted(unit.range.of(text.recognized).joinToString(" ") { it.text })}“ entfernt", "[von dir entfernt]", REMOVED_SIGN)
            opening == null || opening.clear -> null
            difference != null -> SmallMark(
                differenceKey(difference),
                unit,
                "Hier könnte etwas fehlen. ${UiText.otherUnderstood(difference.quick.of(result.checked?.quickWords.orEmpty()))}",
                "[hier könnte etwas fehlen]",
                POSSIBLE_GAP_SIGN,
                strong = difference.critical
            ).takeIf { markUncertain }
            // Where "Schnell" heard something that is not in this text, that says more than a mark for a possible gap.
            opening.position in onlyQuick -> null
            else -> opening.gap?.let { gap ->
                SmallMark(gapKey(gap), unit, "Hier könnte etwas fehlen, bei ${UiText.timestamp(gap.startMs)}", "[hier könnte etwas fehlen]", POSSIBLE_GAP_SIGN)
            }
        }
    }
}

/** Tapping plays that moment and opens it; a screen reader says what it means. */
@Composable
private fun InlineMark(mark: SmallMark, playing: Boolean, selected: () -> Boolean, onTap: (() -> Unit)?) {
    val click = if (onTap != null) {
        Modifier.clickable(role = Role.Button, onClickLabel = if (playing) "Wiedergabe stoppen" else "Anhören und berichtigen", onClick = onTap)
    } else {
        Modifier
    }
    val color = when {
        selected() -> TldhColors.Glow
        mark.strong -> TldhColors.Danger
        else -> TldhColors.Muted
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 2.dp)
            .clip(TldhShapes.Pill)
            .background(if (mark.strong) TldhColors.Danger.copy(alpha = 0.18f) else Color.Transparent)
            .border(1.dp, color, TldhShapes.Pill)
            .then(click)
            .clearAndSetSemantics { contentDescription = mark.description },
        contentAlignment = Alignment.Center
    ) {
        if (playing) {
            EqualizerBars(color = TldhColors.Text, height = 10.dp)
        } else {
            Text(mark.sign, style = TldhType.Micro, color = if (mark.strong) TldhColors.Text else TldhColors.TextMuted)
        }
    }
}

/** "0:42–1:03 nicht verstanden · anhören", in the place where the text is missing. Tapping plays exactly that part and opens it. */
@Composable
private fun GapRow(gap: SpeechGap, canPlay: Boolean, playing: Boolean, selected: () -> Boolean, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val click = if (canPlay) {
        Modifier.clickable(role = Role.Button, onClickLabel = if (playing) "Wiedergabe stoppen" else "Anhören und berichtigen", onClick = onOpen)
    } else {
        Modifier
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(TldhShapes.Inner)
            .background(TldhColors.Danger.copy(alpha = 0.14f))
            .border(1.dp, if (selected()) TldhColors.Glow else Color.Transparent, TldhShapes.Inner)
            .then(click)
            .heightIn(min = 48.dp)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        when {
            playing -> EqualizerBars(color = TldhColors.Danger)
            canPlay -> Icon(TldhIcons.Play, contentDescription = null, tint = TldhColors.Danger, modifier = Modifier.size(14.dp))
            else -> Icon(TldhIcons.Warning, contentDescription = null, tint = TldhColors.Danger, modifier = Modifier.size(16.dp))
        }
        val action = if (!canPlay) "" else if (playing) " · stoppen" else " · anhören"
        Text("${UiText.timeRange(gap)} nicht verstanden$action", style = TldhType.Label.tabular(), modifier = Modifier.weight(1f))
    }
}

private fun gapKey(gap: SpeechGap): String = "gap-${gap.startMs}"

private sealed interface TranscriptBlock {
    /** Plain text plus marks: MarkedText draws tint and underline for uncertain words and handles taps. */
    class Words(
        val text: AnnotatedString,
        val marks: List<TextMark>,
        val firstWord: Int = 0,
        /** Where each of its words begins and ends in [text]. */
        val starts: IntArray = IntArray(0),
        val ends: IntArray = IntArray(0),
        val inline: List<Pair<TextRange, SmallMark>> = emptyList()
    ) : TranscriptBlock {
        /** The part of [place] that is in this block. */
        fun charactersOf(text: CorrectedText, place: TextPlace): TextRange? {
            val units = text.unitsIn(place)
            if (units.isEmpty()) return null
            val first = maxOf(units.first().shown.from - firstWord, 0)
            val last = minOf(units.last().shown.to - firstWord, starts.size) - 1
            return if (first > last) null else TextRange(starts[first], ends[last])
        }
    }

    class Gap(val gap: SpeechGap, val place: TextPlace) : TranscriptBlock
}

/** Longer than this nobody wants to listen to or type in one go, if a recognition writes no full stops. */
private const val MAX_SENTENCE_WORDS = 25

/**
 * The transcript, divided where speech has no text, and with [bySentence] also after each sentence. Collapsed, only
 * the first words are laid out at all.
 */
private fun renderTranscript(
    transcript: String,
    result: TldhUiState.Result,
    small: List<SmallMark>,
    markUncertain: Boolean,
    showAll: Boolean,
    bySentence: Boolean
): List<TranscriptBlock> {
    val text = result.text
    val words = text.words
    if (text.units.isEmpty()) return listOf(TranscriptBlock.Words(AnnotatedString(transcript), emptyList()))
    val end = if (showAll) words.size else minOf(words.size, COLLAPSED_WORDS)
    val smallMarks = small.associateBy { it.unit }
    val asked = text.questions.flatMap { text.unitsIn(it.place) }.toSet()

    fun styleOf(unit: TextUnit, index: Int): MarkStyle? = when {
        unit in asked -> MarkStyle.Wavy
        unit.changed -> MarkStyle.Own
        !markUncertain -> null
        result.checked == null -> markStyle(words[index].confidence)
        else -> when (result.checked.comparison.marks[index]) {
            WordMark.CLEAR -> MarkStyle.Wavy
            WordMark.SUBTLE -> MarkStyle.Faint
            null -> null
        }
    }

    val blocks = mutableListOf<TranscriptBlock>()
    var builder = AnnotatedString.Builder()
    val marks = ArrayList<TextMark>()
    val starts = ArrayList<Int>()
    val ends = ArrayList<Int>()
    val inline = ArrayList<Pair<TextRange, SmallMark>>()
    var next = 0

    fun finish() {
        if (builder.length == 0) return
        blocks += TranscriptBlock.Words(builder.toAnnotatedString(), marks.toList(), next - starts.size, starts.toIntArray(), ends.toIntArray(), inline.toList())
        builder = AnnotatedString.Builder()
        marks.clear()
        starts.clear()
        ends.clear()
        inline.clear()
    }

    for (unit in text.units) {
        if (!showAll && unit.shown.from >= end) break
        val gap = unit.opening?.takeIf { it.clear }?.gap
        val mark = smallMarks[unit]
        if (gap != null) {
            finish()
            blocks += TranscriptBlock.Gap(gap, unit.place)
        }
        if (mark != null) {
            if (builder.length > 0) builder.append(' ')
            val start = builder.length
            // On screen, InlineMark takes its place.
            builder.appendInlineContent(mark.key, mark.spoken)
            inline += TextRange(start, builder.length) to mark
        }
        for (index in unit.shown.from until minOf(unit.shown.to, end)) {
            if (builder.length > 0) builder.append(' ')
            val start = builder.length
            builder.append(words[index].text)
            starts += start
            ends += builder.length
            styleOf(unit, index)?.let { marks += TextMark(start, builder.length, it, tag = index) }
            next = index + 1
            if (bySentence && (words[index].text.lastOrNull()?.let { it in ".!?" } == true || starts.size >= MAX_SENTENCE_WORDS)) finish()
        }
    }
    if (end < words.size) builder.append(" …")
    finish()
    return blocks
}

@Composable
private fun LegendItem(word: String, meaning: String, style: MarkStyle) {
    val text = buildAnnotatedString {
        append(word)
        addStyle(MarkEmphasis, 0, word.length)
        append(" $meaning")
    }
    MarkedText(text = text, marks = listOf(TextMark(0, word.length, style)), style = TldhType.Caption, color = TldhColors.TextMuted)
}

private fun markStyle(confidence: ConfidenceLevel): MarkStyle? = when (confidence) {
    ConfidenceLevel.SICHER -> null
    ConfidenceLevel.UNSICHER -> MarkStyle.Dotted
    ConfidenceLevel.SEHR_UNSICHER -> MarkStyle.Wavy
}

private fun formatSummary(result: TldhUiState.Result): String = buildString {
    val summary = result.summary
    val transcription = result.transcription
    val checks = checksBesides(result)
    appendLine("tl;dh · Long story, short.")
    appendLine()
    if (transcription.muchMissing) {
        appendLine(UiText.missingHint(transcription.gaps, transcription.hasTranscript))
        appendLine()
    }
    appendLine("Kurz gesagt")
    appendLine(summary.tldr)
    if (transcription.gaps.isNotEmpty()) {
        appendLine()
        appendLine("Nicht verstanden")
        transcription.gaps.forEach { appendLine("- ${UiText.timeRange(it)}") }
    }
    result.text.questions.takeIf { it.isNotEmpty() }?.let { questions ->
        appendLine()
        appendLine("Deine Korrekturen, hier noch nicht übernommen")
        questions.forEach { appendLine("- ${if (it.correction.text.isEmpty()) "etwas entfernt" else "„${UiText.quoted(it.correction.text)}“"}") }
    }
    result.checked?.takeIf { it.critical.isNotEmpty() }?.let { checked ->
        appendLine()
        appendLine("Prüfen (unterschiedlich verstanden)")
        checked.critical.forEach { finding ->
            val (accurate, quick) = finding.difference.accurate.of(transcription.words) to finding.difference.quick.of(checked.quickWords)
            appendLine("- ${finding.category.label}: ${UiText.understood(accurate)}. ${UiText.otherUnderstood(quick)}")
        }
    }
    if (checks.isNotEmpty()) {
        appendLine()
        appendLine("Prüfen (unsicher erkannt)")
        checks.forEach { appendLine("- ${it.category.label}: \"${UiText.quoted(it.word.text)}\" in: ${it.sentence}") }
    }
    listOf(
        "Fragen an dich" to summary.questions,
        "Termine & Zahlen" to summary.datesAndNumbers.map { NoteFormatter.withUnsureHint(it, summary.unsurePhrases) },
        "Aufgaben & Bitten" to summary.tasks
    ).filter { it.second.isNotEmpty() }.forEach { (title, items) ->
        appendLine()
        appendLine(title)
        items.forEach { appendLine("- $it") }
    }
    summary.transcript?.let {
        appendLine()
        appendLine("Transkript")
        appendLine(UiText.transcriptWithGaps(it, transcription.words, transcription.gaps))
    }
}
