package dev.bitsbots.tldh.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.bitsbots.tldh.analysis.CriticalFinding
import dev.bitsbots.tldh.analysis.Difference
import dev.bitsbots.tldh.analysis.NoteFormatter
import dev.bitsbots.tldh.analysis.ReplySuggestions
import dev.bitsbots.tldh.analysis.ReplyTone
import dev.bitsbots.tldh.analysis.WordMark
import dev.bitsbots.tldh.audio.SnippetPlayer
import dev.bitsbots.tldh.summarization.AudioSummary
import dev.bitsbots.tldh.transcription.ConfidenceLevel
import dev.bitsbots.tldh.transcription.SpeechGap
import dev.bitsbots.tldh.transcription.TranscriptWord
import dev.bitsbots.tldh.transcription.TranscriptionOutcome
import dev.bitsbots.tldh.transcription.wordsBefore
import dev.bitsbots.tldh.ui.CheckedText
import dev.bitsbots.tldh.ui.SecondPass
import dev.bitsbots.tldh.ui.TldhUiState
import dev.bitsbots.tldh.ui.UiText
import dev.bitsbots.tldh.ui.components.GhostButton
import dev.bitsbots.tldh.ui.components.GlassEdge
import dev.bitsbots.tldh.ui.components.GlassPane
import dev.bitsbots.tldh.ui.components.GlassScaffold
import dev.bitsbots.tldh.ui.components.GlassState
import dev.bitsbots.tldh.ui.components.Group
import dev.bitsbots.tldh.ui.components.GroupDivider
import dev.bitsbots.tldh.ui.components.IconRow
import dev.bitsbots.tldh.ui.components.MarkStyle
import dev.bitsbots.tldh.ui.components.MarkedText
import dev.bitsbots.tldh.ui.components.OutlineButton
import dev.bitsbots.tldh.ui.components.Pill
import dev.bitsbots.tldh.ui.components.RoundIconButton
import dev.bitsbots.tldh.ui.components.SegmentedControl
import dev.bitsbots.tldh.ui.components.TextMark
import dev.bitsbots.tldh.ui.components.TldhIcons
import dev.bitsbots.tldh.ui.components.MarkEmphasis
import dev.bitsbots.tldh.ui.components.rememberGlassState
import dev.bitsbots.tldh.ui.components.rememberPressScale
import dev.bitsbots.tldh.ui.copyToClipboard
import dev.bitsbots.tldh.ui.theme.LocalReducedMotion
import dev.bitsbots.tldh.ui.theme.TldhColors
import dev.bitsbots.tldh.ui.theme.TldhGlass
import dev.bitsbots.tldh.ui.theme.TldhMotion
import dev.bitsbots.tldh.ui.theme.TldhShapes
import dev.bitsbots.tldh.ui.theme.TldhType
import dev.bitsbots.tldh.ui.theme.tabular
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private data class PlayingSnippet(val key: String, val label: String)

/** A difference the user has tapped. It stays on the screen after the snippet: a word is over before one has read this. */
private data class OpenedDifference(val key: String, val title: String, val text: String, val difference: Difference)

private const val MAX_CHECKS_SHOWN = 6
private const val COLLAPSED_WORDS = 60

/** Around a single word: what was said before and after it. */
private const val WORD_CONTEXT_MS = 600L
private const val POSSIBLE_GAP_SIGN = "…?"
private const val NO_PLAYBACK = "Anhören geht nicht: Die Audiokopie fehlt oder ist beschädigt."

/**
 * @param secondPass gives null if "Genau" has nothing to do with this result. Asked only where it is shown, so that
 * not every percent builds the whole screen again.
 */
@Composable
fun ResultScreen(
    result: TldhUiState.Result,
    secondPass: () -> SecondPass?,
    check: CheckActions,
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
    var playing by remember { mutableStateOf<PlayingSnippet?>(null) }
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
    var opened by remember { mutableStateOf<OpenedDifference?>(null) }
    val scroll = rememberScrollState()
    val place = remember { ReadingPlace() }
    place.Keep(version = checked != null, scroll = scroll)

    fun stop() {
        playJob?.cancel()
        player.stop()
        playing = null
    }

    fun play(key: String, label: String, startMs: Long, endMs: Long, contextMs: Long) {
        if (playing?.key == key) {
            stop()
            return
        }
        val pcm = transcription.pcmFile ?: return
        playJob?.cancel()
        playing = null
        if (opened?.key != key) opened = null
        playJob = scope.launch {
            try {
                player.play(pcm, transcription.sampleRate, startMs, endMs, contextMs) { playing = PlayingSnippet(key, label) }
            } catch (cancelled: CancellationException) {
                // Another snippet may be playing by now.
                throw cancelled
            } catch (_: Exception) {
                player.stop()
            }
            playing = null
        }
    }

    fun playWord(key: String, word: TranscriptWord) {
        val start = word.startMs ?: return
        val end = word.endMs ?: return
        play(key, "„${cleanWord(word.text)}“ · ${UiText.timestamp(start)}", start, end, WORD_CONTEXT_MS)
    }

    /** Exactly the part that has no text. */
    fun playGap(gap: SpeechGap) = play(gapKey(gap), UiText.timeRange(gap), gap.startMs, gap.endMs, contextMs = 0)

    /** So short that it says little without the words around it. */
    fun playPossibleGap(gap: SpeechGap) = play(gapKey(gap), UiText.timestamp(gap.startMs), gap.startMs, gap.endMs, WORD_CONTEXT_MS)

    fun playDifference(difference: Difference) {
        val quickWords = checked?.quickWords ?: return
        val span = difference.span(quickWords, transcription.words)
        play(differenceKey(difference), UiText.timestamp(span?.startMs ?: 0), span?.startMs ?: return, span.endMs, WORD_CONTEXT_MS)
    }

    /** Plays the place and says what "Schnell" understood there. */
    fun open(difference: Difference) {
        val quickWords = checked?.quickWords ?: return
        opened = OpenedDifference(
            key = differenceKey(difference),
            title = UiText.understood(difference.accurate.of(transcription.words)),
            text = UiText.otherUnderstood(difference.quick.of(quickWords)),
            difference = difference
        )
        if (playing?.key != differenceKey(difference)) playDifference(difference)
    }

    // What plays or is open belongs to the text that was on the screen before.
    DisposableEffect(checked) {
        onDispose {
            stop()
            opened = null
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
            Column(Modifier.onGloballyPositioned { place.bar = it }) {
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
            SnippetPane(
                playing = playing,
                opened = opened,
                canPlay = canPlay,
                glass = glass,
                onStop = { stop() },
                onReplay = { opened?.let { playDifference(it.difference) } },
                onClose = {
                    stop()
                    opened = null
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(16.dp)
            )
        }
    ) {
        Column(
            modifier = Modifier.padding(top = 20.dp),
            verticalArrangement = Arrangement.spacedBy(32.dp)
        ) {
            Column(Modifier.onGloballyPositioned { place.section("summary", it) }, verticalArrangement = Arrangement.spacedBy(20.dp)) {
                if (transcription.muchMissing) MissingHint(transcription)
                TldrSection(result, markUncertain)
            }
            if (transcription.words.isNotEmpty() || transcription.gaps.isNotEmpty()) {
                ChecksSection(
                    checks = remember(result) { checksBesides(result) },
                    gaps = transcription.gaps,
                    checked = checked,
                    words = transcription.words,
                    canPlay = canPlay,
                    playingKey = playing?.key,
                    onPlay = { check -> playWord("check-${check.wordIndex}", check.word) },
                    onPlayGap = ::playGap,
                    onPlayDifference = ::playDifference,
                    modifier = Modifier.onGloballyPositioned { place.section("checks", it) }
                )
            }
            KeyPointsSection(summary)
            summary.replies?.let { replies ->
                RepliesSection(
                    replies = replies,
                    note = summary.note,
                    tone = tone,
                    onToneChange = onToneChange,
                    copied = copied,
                    onCopy = { key, text -> copy(key, text) },
                    modifier = Modifier.onGloballyPositioned { place.section("replies", it) }
                )
            }
            summary.transcript?.let { transcript ->
                TranscriptSection(
                    transcript = transcript,
                    transcription = transcription,
                    checked = checked,
                    place = place,
                    markUncertain = markUncertain,
                    canPlay = canPlay,
                    playingKey = playing?.key,
                    onWordTap = { index, word -> playWord("word-$index", word) },
                    onDifferenceTap = ::open,
                    onPlayGap = ::playGap,
                    onPlayPossibleGap = ::playPossibleGap,
                    modifier = Modifier.onGloballyPositioned { place.section("transcript", it) }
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
    }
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
 * What to check by ear, each with a button to hear that moment: first numbers, times and negations "Schnell" and
 * "Genau" disagree about, then speech without any text, then meaning-critical words (negations, times, numbers,
 * conditions, modal verbs) that were recognized with low confidence, the most important ones first.
 */
@Composable
private fun ChecksSection(
    checks: List<CriticalFinding>,
    gaps: List<SpeechGap>,
    checked: CheckedText?,
    words: List<TranscriptWord>,
    canPlay: Boolean,
    playingKey: String?,
    onPlay: (CriticalFinding) -> Unit,
    onPlayGap: (SpeechGap) -> Unit,
    onPlayDifference: (Difference) -> Unit,
    modifier: Modifier = Modifier
) {
    var showAll by rememberSaveable { mutableStateOf(false) }
    val differences = checked?.critical.orEmpty()
    val count = gaps.size + differences.size + checks.size
    Group(modifier) {
        if (count == 0) {
            IconRow(
                icon = TldhIcons.Check,
                iconTint = TldhColors.Success,
                title = "Nichts Kritisches unsicher erkannt",
                subtitle = "Verneinungen, Zeiten und Zahlen wurden sicher erkannt.",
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
                        differences.isNotEmpty() -> "Hier sind sich „Genau“ und „Schnell“ nicht einig, oder etwas ist unsicher oder fehlt."
                        gaps.isEmpty() -> "Diese Wörter können die Aussage ändern und sind unsicher erkannt."
                        checks.isEmpty() -> "Hier wird gesprochen, aber der Text fehlt."
                        else -> "Hier fehlt Text, oder ein wichtiges Wort ist unsicher erkannt."
                    }
                    Text(reason, style = TldhType.Small, color = TldhColors.TextMuted)
                    if (!canPlay) Text(NO_PLAYBACK, style = TldhType.Small, color = TldhColors.TextMuted)
                }
            }
            val shown = if (showAll) count else MAX_CHECKS_SHOWN
            differences.take(shown).forEach { finding ->
                GroupDivider(inset = 20.dp)
                DifferenceRow(
                    finding,
                    words,
                    checked?.quickWords.orEmpty(),
                    canPlay,
                    playing = playingKey == differenceKey(finding.difference),
                    onPlay = { onPlayDifference(finding.difference) }
                )
            }
            gaps.take((shown - differences.size).coerceAtLeast(0)).forEach { gap ->
                GroupDivider(inset = 20.dp)
                GapCheckRow(gap, canPlay, playing = playingKey == gapKey(gap), onPlay = { onPlayGap(gap) })
            }
            checks.take((shown - gaps.size - differences.size).coerceAtLeast(0)).forEach { check ->
                GroupDivider(inset = 20.dp)
                CheckRow(check, canPlay, playing = playingKey == "check-${check.wordIndex}", onPlay = { onPlay(check) })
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

@Composable
private fun GapCheckRow(gap: SpeechGap, canPlay: Boolean, playing: Boolean, onPlay: () -> Unit) {
    Row(
        modifier = Modifier.padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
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
private fun CheckRow(check: CriticalFinding, canPlay: Boolean, playing: Boolean, onPlay: () -> Unit) {
    val veryUnsure = check.word.confidence == ConfidenceLevel.SEHR_UNSICHER
    val word = cleanWord(check.word.text)
    Row(
        modifier = Modifier.padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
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
private fun KeyPointsSection(summary: AudioSummary) {
    val sections = listOf(
        Triple("Fragen an dich", summary.questions, false),
        Triple("Termine & Zahlen", summary.datesAndNumbers, true),
        Triple("Aufgaben & Bitten", summary.tasks, false)
    ).filter { it.second.isNotEmpty() }
    if (sections.isEmpty()) return
    Column {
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
 * The transcript with uncertain words marked twice (tint plus dotted or wavy underline). Tapping
 * a marked word plays the moment around it. Speech without text has a row of its own between the words; where
 * something only may be missing, there is a small mark in the line.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TranscriptSection(
    transcript: String,
    transcription: TranscriptionOutcome,
    checked: CheckedText?,
    place: ReadingPlace,
    markUncertain: Boolean,
    canPlay: Boolean,
    playingKey: String?,
    onWordTap: (Int, TranscriptWord) -> Unit,
    onDifferenceTap: (Difference) -> Unit,
    onPlayGap: (SpeechGap) -> Unit,
    onPlayPossibleGap: (SpeechGap) -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val words = transcription.words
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
        // Built once per transcript/state, not on every recomposition of the result screen.
        val onlyQuick = remember(checked, markUncertain) { checked?.comparison?.differences.orEmpty().filter { markUncertain && it.accurate.isEmpty } }
        // Where "Schnell" heard something that is not in this text, that says more than a mark for a possible gap.
        val possibleGaps = remember(transcription.possibleGaps, onlyQuick) {
            transcription.possibleGaps.filter { gap -> onlyQuick.none { it.accurate.from == gap.wordsBefore(words) } }
        }
        val blocks = remember(transcript, words, transcription.gaps, possibleGaps, checked, markUncertain, showAll) {
            place.newTranscript(words)
            renderTranscript(transcript, words, transcription.gaps, possibleGaps, onlyQuick, checked, markUncertain, showAll)
        }
        val currentPlaying by rememberUpdatedState(playingKey)
        val currentOnPlay by rememberUpdatedState(onPlayPossibleGap)
        val currentOnDifference by rememberUpdatedState(onDifferenceTap)
        val inlineMarks = remember(possibleGaps, onlyQuick, canPlay) {
            fun inline(content: @Composable () -> Unit) = InlineTextContent(Placeholder(36.sp, 24.sp, PlaceholderVerticalAlign.TextCenter)) { content() }
            possibleGaps.associate { gap ->
                gapKey(gap) to inline {
                    MaybeMissingMark(
                        "Hier könnte etwas fehlen, bei ${UiText.timestamp(gap.startMs)}",
                        strong = false,
                        playing = currentPlaying == gapKey(gap),
                        onTap = { currentOnPlay(gap) }.takeIf { canPlay }
                    )
                }
            } + onlyQuick.associate { difference ->
                differenceKey(difference) to inline {
                    MaybeMissingMark(
                        "Hier könnte etwas fehlen. ${UiText.otherUnderstood(difference.quick.of(checked?.quickWords.orEmpty()))}",
                        strong = difference.critical,
                        playing = currentPlaying == differenceKey(difference),
                        onTap = { currentOnDifference(difference) }
                    )
                }
            }
        }
        fun tapped(index: Int) {
            val difference = checked?.comparison?.at(index)
            if (difference != null) onDifferenceTap(difference) else words.getOrNull(index)?.takeIf { canPlay }?.let { onWordTap(index, it) }
        }
        Column(
            // animateContentSize clips; the underline of the last line needs a little room below the text.
            modifier = sizeModifier.padding(bottom = 2.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            blocks.forEach { block ->
                when (block) {
                    is TranscriptBlock.Gap -> GapRow(block.gap, canPlay, playing = playingKey == gapKey(block.gap), onPlay = { onPlayGap(block.gap) })
                    is TranscriptBlock.Words -> MarkedText(
                        text = block.text,
                        marks = block.marks,
                        style = TldhType.Transcript,
                        modifier = Modifier.onGloballyPositioned { place.block(block.firstWord, block.starts, coordinates = it) },
                        maxLines = if (showAll || words.isNotEmpty()) Int.MAX_VALUE else 4,
                        inlineContent = inlineMarks,
                        onLayout = { place.block(block.firstWord, block.starts, layout = it) },
                        onMarkTap = if (canPlay || checked != null) { mark -> tapped(mark.tag) } else null
                    )
                }
            }
        }
        val showsUncertain = markUncertain && remember(words, checked) {
            checked?.comparison?.marks?.isNotEmpty() ?: words.any { it.confidence != ConfidenceLevel.SICHER }
        }
        val showsPossibleGaps = words.isNotEmpty() && inlineMarks.isNotEmpty()
        if (showsUncertain || showsPossibleGaps) {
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
                if (showsPossibleGaps) Text("$POSSIBLE_GAP_SIGN hier könnte etwas fehlen", style = TldhType.Caption, color = TldhColors.TextMuted)
                val tap = when {
                    !canPlay -> NO_PLAYBACK
                    checked == null -> "Antippen spielt die Stelle ab"
                    else -> "Antippen spielt die Stelle ab und zeigt, was „Schnell“ verstanden hat"
                }
                Text(tap, style = TldhType.Caption, color = TldhColors.TextMuted)
            }
        } else if (words.isNotEmpty() && markUncertain && transcription.gaps.isEmpty()) {
            Text(
                if (checked == null) "Alle Wörter wurden sicher erkannt." else "„Genau“ war sich überall sicher, und „Schnell“ hat dasselbe verstanden.",
                style = TldhType.Caption, color = TldhColors.TextMuted)
        }
        if (transcription.mayOmitWords) {
            Text("Bei „Schnell“ können einzelne Wörter fehlen.", style = TldhType.Caption, color = TldhColors.TextMuted)
        }
    }
}

/**
 * Small mark in the line where something may be missing. Tapping plays that moment; a screen reader says what it
 * means. [strong] if it is about a number, a time or a negation.
 */
@Composable
private fun MaybeMissingMark(description: String, strong: Boolean, playing: Boolean, onTap: (() -> Unit)?) {
    val click = if (onTap != null) {
        Modifier.clickable(role = Role.Button, onClickLabel = if (playing) "Wiedergabe stoppen" else "Stelle abspielen", onClick = onTap)
    } else {
        Modifier
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 2.dp)
            .clip(TldhShapes.Pill)
            .background(if (strong) TldhColors.Danger.copy(alpha = 0.18f) else Color.Transparent)
            .border(1.dp, if (strong) TldhColors.Danger else TldhColors.Muted, TldhShapes.Pill)
            .then(click)
            .clearAndSetSemantics { contentDescription = description },
        contentAlignment = Alignment.Center
    ) {
        if (playing) {
            EqualizerBars(color = TldhColors.Text, height = 10.dp)
        } else {
            Text(POSSIBLE_GAP_SIGN, style = TldhType.Micro, color = if (strong) TldhColors.Text else TldhColors.TextMuted)
        }
    }
}

/** "0:42–1:03 nicht verstanden · anhören", in the place where the text is missing. Tapping plays exactly that part. */
@Composable
private fun GapRow(gap: SpeechGap, canPlay: Boolean, playing: Boolean, onPlay: () -> Unit) {
    val click = if (canPlay) {
        Modifier.clickable(role = Role.Button, onClickLabel = if (playing) "Wiedergabe stoppen" else "Stelle abspielen", onClick = onPlay)
    } else {
        Modifier
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(TldhShapes.Inner)
            .background(TldhColors.Danger.copy(alpha = 0.14f))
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
        /** Where each of its words begins in [text]. */
        val starts: IntArray = IntArray(0)
    ) : TranscriptBlock
    class Gap(val gap: SpeechGap) : TranscriptBlock
}

/** The transcript, divided where speech has no text. Collapsed, only the first words are laid out at all. */
private fun renderTranscript(
    transcript: String,
    words: List<TranscriptWord>,
    gaps: List<SpeechGap>,
    possibleGaps: List<SpeechGap>,
    onlyQuick: List<Difference>,
    checked: CheckedText?,
    markUncertain: Boolean,
    showAll: Boolean
): List<TranscriptBlock> {
    if (words.isEmpty()) return listOf(TranscriptBlock.Words(AnnotatedString(transcript), emptyList()))
    val end = if (showAll) words.size else minOf(words.size, COLLAPSED_WORDS)
    // Inline marks by the word they stand in front of: their id and what is read aloud in the flow of the text.
    val inline = (
        possibleGaps.map { it.wordsBefore(words) to (gapKey(it) to "[hier könnte etwas fehlen]") } +
            onlyQuick.map { it.accurate.from to (differenceKey(it) to "[hier könnte etwas fehlen]") }
        ).groupBy({ it.first }, { it.second })

    fun styleOf(index: Int): MarkStyle? = when {
        !markUncertain -> null
        checked == null -> markStyle(words[index].confidence)
        else -> when (checked.comparison.marks[index]) {
            WordMark.CLEAR -> MarkStyle.Wavy
            WordMark.SUBTLE -> MarkStyle.Faint
            null -> null
        }
    }
    val blocks = mutableListOf<TranscriptBlock>()
    var next = 0

    fun addWordsUpTo(index: Int) {
        val atTheEnd = inline[index].orEmpty().takeIf { index == words.size }.orEmpty()
        if (index <= next && atTheEnd.isEmpty()) return
        val marks = ArrayList<TextMark>()
        val first = next
        val starts = IntArray((index - next).coerceAtLeast(0))
        val text = buildAnnotatedString {
            fun appendInline(marks: List<Pair<String, String>>) = marks.forEach { (id, spoken) ->
                if (length > 0) append(' ')
                // On screen, MaybeMissingMark takes its place.
                appendInlineContent(id, spoken)
            }
            for (i in next until index) {
                appendInline(inline[i].orEmpty())
                if (length > 0) append(' ')
                val style = styleOf(i)
                val start = length
                starts[i - first] = start
                append(words[i].text)
                if (style != null) marks += TextMark(start, length, style, tag = i)
            }
            appendInline(atTheEnd)
            if (index == end && end < words.size) append(" …")
        }
        blocks += TranscriptBlock.Words(text, marks, first, starts)
        next = index
    }

    gaps.map { it to it.wordsBefore(words) }.filter { (_, place) -> showAll || place < end }.forEach { (gap, place) ->
        addWordsUpTo(place)
        blocks += TranscriptBlock.Gap(gap)
    }
    addWordsUpTo(end)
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

/**
 * Floating glass pane while a snippet plays, with a stop button. For a difference it also says what "Schnell"
 * understood, and stays until it is closed.
 */
@Composable
private fun SnippetPane(
    playing: PlayingSnippet?,
    opened: OpenedDifference?,
    canPlay: Boolean,
    glass: GlassState,
    onStop: () -> Unit,
    onReplay: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    var last by remember { mutableStateOf<PlayingSnippet?>(null) }
    var lastOpened by remember { mutableStateOf<OpenedDifference?>(null) }
    LaunchedEffect(playing, opened) {
        if (playing != null || opened != null) {
            last = playing
            lastOpened = opened
        }
    }
    val reduced = LocalReducedMotion.current
    AnimatedVisibility(
        visible = playing != null || opened != null,
        modifier = modifier,
        enter = fadeIn(tween(if (reduced) 0 else TldhMotion.ENTER_MS, easing = TldhMotion.Enter)) +
            slideInVertically(tween(if (reduced) 0 else TldhMotion.ENTER_MS, easing = TldhMotion.Enter)) { it / 2 },
        exit = fadeOut(tween(if (reduced) 0 else 180)) + slideOutVertically(tween(if (reduced) 0 else 180)) { it / 2 }
    ) {
        val shown = playing ?: last
        val difference = opened ?: lastOpened.takeIf { playing == null }
        if (difference != null) {
            GlassPane(state = glass, shape = TldhShapes.Group, tint = TldhGlass.PaneTint, edge = GlassEdge.Outline, modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.padding(start = 18.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        Modifier
                            .weight(1f)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(difference.title, style = TldhType.BodyStrong)
                        Text(difference.text, style = TldhType.Small, color = TldhColors.TextMuted)
                    }
                    when {
                        playing != null -> RoundIconButton(icon = TldhIcons.Stop, contentDescription = "Wiedergabe stoppen", onClick = onStop, iconSize = 18.dp)
                        canPlay -> RoundIconButton(icon = TldhIcons.Play, contentDescription = "Noch einmal abspielen", onClick = onReplay, iconSize = 18.dp)
                    }
                    RoundIconButton(icon = TldhIcons.Close, contentDescription = "Hinweis schließen", onClick = onClose, iconSize = 18.dp)
                }
            }
            return@AnimatedVisibility
        }
        GlassPane(state = glass, shape = TldhShapes.Pill, tint = TldhGlass.PaneTint, edge = GlassEdge.Outline) {
            Row(
                modifier = Modifier.padding(start = 18.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                EqualizerBars(color = TldhColors.Glow)
                Text(
                    shown?.label.orEmpty(),
                    style = TldhType.Label.tabular()
                )
                RoundIconButton(icon = TldhIcons.Stop, contentDescription = "Wiedergabe stoppen", onClick = onStop, iconSize = 18.dp)
            }
        }
    }
}

private fun markStyle(confidence: ConfidenceLevel): MarkStyle? = when (confidence) {
    ConfidenceLevel.SICHER -> null
    ConfidenceLevel.UNSICHER -> MarkStyle.Dotted
    ConfidenceLevel.SEHR_UNSICHER -> MarkStyle.Wavy
}

private fun cleanWord(text: String): String = text.trim().trimEnd(',', '.', '!', '?', ';', ':').trim('„', '“', '"')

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
        checks.forEach { appendLine("- ${it.category.label}: \"${cleanWord(it.word.text)}\" in: ${it.sentence}") }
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
