package dev.bitsbots.tldh.ui.screens

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.bitsbots.tldh.analysis.Difference
import dev.bitsbots.tldh.analysis.DifferenceFinding
import dev.bitsbots.tldh.analysis.WordRange
import dev.bitsbots.tldh.transcription.TranscriptWord
import dev.bitsbots.tldh.ui.SecondPass
import dev.bitsbots.tldh.ui.UiText
import dev.bitsbots.tldh.ui.components.GhostButton
import dev.bitsbots.tldh.ui.components.MarkStyle
import dev.bitsbots.tldh.ui.components.MarkedText
import dev.bitsbots.tldh.ui.components.Pill
import dev.bitsbots.tldh.ui.components.TextMark
import dev.bitsbots.tldh.ui.theme.TldhColors
import dev.bitsbots.tldh.ui.theme.TldhType
import dev.bitsbots.tldh.ui.theme.tabular

/** What the user can do about the second pass. [onStart] is null if "Genau" cannot check this text. */
class CheckActions(val onStart: (() -> Unit)?, val onCancel: () -> Unit, val onShow: (accurate: Boolean) -> Unit)

/**
 * One calm line below the title: how far the check is, and what can be done. It belongs to the top bar and keeps its
 * height, so nothing moves below somebody's eyes while "Genau" works.
 */
@Composable
internal fun CheckLine(state: SecondPass, accurateShown: Boolean, actions: CheckActions) {
    val offered = state is SecondPass.Done && !accurateShown
    val (text, action, onAction) = when (state) {
        is SecondPass.Running -> Triple(UiText.checking(state.progress), "Abbrechen", actions.onCancel)
        is SecondPass.Stopped -> Triple(state.reason?.let(UiText::checkStopped) ?: "Schnelle Fassung", "Genauer prüfen", actions.onStart)
        is SecondPass.Done ->
            if (accurateShown) {
                val what = if (state.questions > 0) UiText.openQuestions(state.questions) else UiText.differences(state.differences)
                Triple("Genaue Fassung · $what", "Schnelle anzeigen", { actions.onShow(false) })
            } else {
                Triple(UiText.differencesFound(state.differences, state.critical), "Genaue Fassung anzeigen", { actions.onShow(true) })
            }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .padding(start = 20.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text,
            style = TldhType.Caption.tabular(),
            color = TldhColors.TextMuted,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            // Only the offer is worth interrupting a screen reader for, not every percent.
            modifier = Modifier
                .weight(1f)
                .then(if (offered) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier)
        )
        if (onAction != null) GhostButton(text = action, onClick = onAction, contentColor = TldhColors.Text)
    }
}

/** A difference about a number, a time, an amount or a negation, with what both understood. */
@Composable
internal fun DifferenceRow(
    finding: DifferenceFinding,
    words: List<TranscriptWord>,
    quickWords: List<TranscriptWord>,
    canPlay: Boolean,
    playing: Boolean,
    onPlay: () -> Unit,
    modifier: Modifier = Modifier
) {
    val difference = finding.difference
    Row(
        modifier = modifier.padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(UiText.understood(difference.accurate.of(words)), style = TldhType.BodyStrong, modifier = Modifier.weight(1f, fill = false))
                Pill(text = finding.category.label, color = TldhColors.Danger)
            }
            Text(UiText.otherUnderstood(difference.quick.of(quickWords)), style = TldhType.Small)
            if (finding.sentence.isNotEmpty()) {
                val mark = difference.accurate.of(words).firstOrNull()?.let { UiText.findWord(finding.sentence, it.text) }
                MarkedText(
                    text = AnnotatedString(finding.sentence),
                    marks = listOfNotNull(mark?.let { TextMark(it.first, it.last + 1, MarkStyle.Wavy) }),
                    style = TldhType.Small,
                    color = TldhColors.TextMuted
                )
            }
        }
        difference.span(quickWords, words)?.takeIf { canPlay }?.let { PlayButton(time = UiText.timestamp(it.startMs), playing = playing, onClick = onPlay) }
    }
}

internal fun differenceKey(difference: Difference): String = "difference-${difference.accurate.from}-${difference.quick.from}"

/**
 * Where the user is reading. When the other text takes the place of this one, the same moment of the recording
 * comes to the same height again; above the transcript, the same section does.
 */
internal class ReadingPlace {
    private class Block(val firstWord: Int, val starts: IntArray, val ends: IntArray) {
        var layout: TextLayoutResult? = null
        var coordinates: LayoutCoordinates? = null

        /** Index of the word at a character of this block. */
        fun wordAt(offset: Int): Int = starts.indexOfLast { it <= offset }.coerceAtLeast(0) + firstWord
    }

    private class Anchor(val timeMs: Long?, val section: String?, val distance: Float)

    /** Something the user has opened: a row, or words of the transcript. */
    class Focus(val row: String?, val words: WordRange)

    private val blocks = HashMap<Int, Block>()
    private val sections = LinkedHashMap<String, LayoutCoordinates>()
    private val heights = HashMap<String, Int>()
    private val rows = HashMap<String, LayoutCoordinates>()

    /** Sections above what the user looks at while the text is being changed. */
    private var above: Set<String> = emptySet()

    /** What was opened last. */
    var focus: Focus? = null
    private var words: List<TranscriptWord> = emptyList()

    /** The top bar; reading begins below it. */
    var bar: LayoutCoordinates? = null

    /**
     * A section of the page. When it gets taller or shorter because of a correction further down, the page moves along
     * in the same frame, so what the user looks at stays where it is.
     */
    fun section(name: String, scroll: ScrollState): Modifier = Modifier
        .onGloballyPositioned { sections[name] = it }
        .layout { measurable, constraints ->
            val placeable = measurable.measure(constraints)
            val before = heights.put(name, placeable.height)
            if (before != null && before != placeable.height && name in above) scroll.dispatchRawDelta((placeable.height - before).toFloat())
            layout(placeable.width, placeable.height) { placeable.place(0, 0) }
        }

    /** A row that can be opened. */
    fun row(key: String): Modifier = Modifier.onGloballyPositioned { rows[key] = it }

    /** Call while composing a changed text: the positions are still those of the one before. */
    fun hold() {
        val top = top() ?: return
        val bottom = bar?.findRootCoordinates()?.size?.height?.toFloat() ?: return
        val looksAt = focus?.let { bounds(it) }?.first?.takeIf { it in top..bottom } ?: top
        above = sections.filterValues { it.isAttached && it.positionInRoot().y + it.size.height <= looksAt + 1f }.keys.toSet()
    }

    /** Call when the changed text is on the screen. */
    fun release() {
        above = emptySet()
    }

    /** Upper and lower edge of [focus] on the screen. Null if it is not there, e.g. in the part that is folded up. */
    private fun bounds(focus: Focus): Pair<Float, Float>? {
        if (focus.row != null) return rows[focus.row]?.takeIf { it.isAttached }?.let { it.positionInRoot().y to it.positionInRoot().y + it.size.height }
        // A small mark between two words stands behind the first of them.
        val wanted = if (focus.words.isEmpty) (focus.words.from - 1).coerceAtLeast(0).let { WordRange(it, it + 1) } else focus.words
        val lines = blocks.values.mapNotNull { block ->
            val first = maxOf(wanted.from - block.firstWord, 0)
            val last = minOf(wanted.to - block.firstWord, block.starts.size) - 1
            val layout = block.layout ?: return@mapNotNull null
            val coordinates = block.coordinates?.takeIf { it.isAttached } ?: return@mapNotNull null
            if (first > last || block.ends[last] > layout.layoutInput.text.length) return@mapNotNull null
            val y = coordinates.positionInRoot().y
            y + layout.getLineTop(layout.getLineForOffset(block.starts[first])) to y + layout.getLineBottom(layout.getLineForOffset(block.ends[last] - 1))
        }
        return if (lines.isEmpty()) null else lines.minOf { it.first } to lines.maxOf { it.second }
    }

    /** How far to scroll so that [focus] is visible between the top bar and [below], with a little room around it. */
    fun hidden(focus: Focus, below: Float, room: Float): Float {
        val (first, last) = bounds(focus) ?: return 0f
        val top = top() ?: return 0f
        return when {
            // What is taller than the room there is begins at the top.
            first - room < top || last - first + 2 * room > below - top -> first - room - top
            last + room > below -> last + room - below
            else -> 0f
        }
    }

    fun newTranscript(words: List<TranscriptWord>) {
        this.words = words
        blocks.clear()
    }

    /** @param starts where each word of this block begins in its text, and [ends] where it ends. */
    fun block(firstWord: Int, starts: IntArray, ends: IntArray, layout: TextLayoutResult? = null, coordinates: LayoutCoordinates? = null) {
        // Nothing to find in a block without words, and the next one begins with the same.
        if (starts.isEmpty()) return
        val block = blocks[firstWord]?.takeIf { it.starts === starts } ?: Block(firstWord, starts, ends).also { blocks[firstWord] = it }
        layout?.let { block.layout = it }
        coordinates?.let { block.coordinates = it }
    }

    private fun top(): Float? = bar?.takeIf { it.isAttached }?.let { it.positionInRoot().y + it.size.height }

    private fun anchor(): Anchor? {
        val top = top() ?: return null
        for (block in blocks.values.sortedBy { it.firstWord }) {
            val coordinates = block.coordinates?.takeIf { it.isAttached } ?: continue
            val layout = block.layout ?: continue
            val y = coordinates.positionInRoot().y
            if (y > top || y + coordinates.size.height <= top) continue
            val line = layout.getLineForVerticalPosition(top - y)
            val time = words.getOrNull(block.wordAt(layout.getLineStart(line)))?.startMs ?: break
            return Anchor(time, null, y + layout.getLineTop(line) - top)
        }
        val section = sections.filterValues { it.isAttached && it.positionInRoot().y <= top }.maxByOrNull { it.value.positionInRoot().y } ?: return null
        return Anchor(null, section.key, section.value.positionInRoot().y - top)
    }

    /** How far to scroll so that [anchor] is where it was. */
    private fun distanceTo(anchor: Anchor): Float? {
        val top = top() ?: return null
        if (anchor.timeMs == null) return sections[anchor.section]?.takeIf { it.isAttached }?.let { it.positionInRoot().y - top - anchor.distance }
        val word = words.indexOfLast { (it.startMs ?: Long.MAX_VALUE) <= anchor.timeMs }.coerceAtLeast(0)
        val block = blocks.values.filter { it.firstWord <= word }.maxByOrNull { it.firstWord } ?: return null
        val layout = block.layout ?: return null
        val coordinates = block.coordinates?.takeIf { it.isAttached } ?: return null
        val offset = block.starts.getOrNull(word - block.firstWord) ?: return null
        return coordinates.positionInRoot().y + layout.getLineTop(layout.getLineForOffset(offset)) - top - anchor.distance
    }

    /** Call while composing. [version] says which of the two texts is shown. */
    @Composable
    fun Keep(version: Any, scroll: ScrollState) {
        // Runs before the new text is laid out, so the positions are still those of the old one.
        val before = remember(version) { anchor() }
        LaunchedEffect(version) {
            if (before == null) return@LaunchedEffect
            // Once after the new text is laid out, and once more should the first step have changed something.
            repeat(2) {
                withFrameNanos { }
                distanceTo(before)?.let { scroll.scrollBy(it) }
            }
        }
    }
}
