package dev.bitsbots.tldh.ui.components

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import dev.bitsbots.tldh.ui.theme.TldhType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The tint and underline of an uncertain word sit on that word, whatever line it is on. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MarkSegmentsTest {
    private val words = List(40) { "nnnn" }
    private val text = words.joinToString(" ")

    private fun mark(start: Int, end: Int) = TextMark(start, end, MarkStyle.Dotted)

    private fun layout(text: String, fontScale: Float = 1f, style: TextStyle = TldhType.Transcript, maxLines: Int = Int.MAX_VALUE, width: Int = 900): TextLayoutResult {
        val fonts = createFontFamilyResolver(ApplicationProvider.getApplicationContext<Application>())
        return TextMeasurer(fonts, Density(2.625f, fontScale), LayoutDirection.Ltr)
            .measure(text, style, TextOverflow.Ellipsis, maxLines = maxLines, constraints = Constraints(maxWidth = width))
    }

    /** The bottom edge of the drawn letters of [line]; "n" has no descender, so this is the baseline. */
    private fun drawnBaseline(layout: TextLayoutResult, line: Int): Float {
        val bitmap = Bitmap.createBitmap(layout.size.width, layout.size.height, Bitmap.Config.ARGB_8888)
        layout.multiParagraph.paint(Canvas(android.graphics.Canvas(bitmap)), color = Color.Black)
        val rows = layout.getLineTop(line).toInt() until minOf(layout.getLineBottom(line).toInt(), bitmap.height)
        val last = rows.last { y -> (0 until bitmap.width).any { x -> android.graphics.Color.alpha(bitmap.getPixel(x, y)) > 127 } }
        return last + 1f
    }

    @Test
    fun everyLineUsesItsOwnBaselineAlsoWithLargeSystemFont() {
        listOf(1f, 1.3f, 2f).forEach { fontScale ->
            listOf(TldhType.Transcript, TldhType.Tldr).forEach { style ->
                val layout = layout(text, fontScale, style)
                assertTrue("several lines at $fontScale", layout.lineCount >= 4)
                words.indices.forEach { word ->
                    val start = word * 5
                    val segment = markSegments(layout, mark(start, start + 4)).single()
                    val line = layout.getLineForOffset(start)
                    assertEquals("line $line, font scale $fontScale", drawnBaseline(layout, line), segment.baseline, 1.5f)
                }
            }
        }
    }

    @Test
    fun aWordAcrossALineBreakIsMarkedOnBothLines() {
        // Longer than a line, so it has to wrap inside the word.
        val long = "Donaudampfschifffahrtsgesellschaftskapitänsmützenfabrikant"
        val layout = layout("wegen $long gesagt")
        val start = 6
        val lines = layout.getLineForOffset(start)..layout.getLineForOffset(start + long.length - 1)
        assertTrue(lines.count() >= 2)

        val segments = markSegments(layout, mark(start, start + long.length))
        assertEquals(lines.map { layout.getLineBaseline(it) }, segments.map { it.baseline })
        segments.forEach { assertTrue(it.left >= 0f && it.right > it.left && it.right <= layout.size.width + 1f) }
        assertEquals("starts again at the left edge", 0f, segments[1].left, 1f)
        assertEquals("ends with the word", layout.getBoundingBox(start + long.length - 1).right, segments.last().right, 1f)
    }

    @Test
    fun textCutOffByMaxLinesIsNotMarked() {
        val layout = layout(text, maxLines = 2)
        val segments = words.indices.flatMap { markSegments(layout, mark(it * 5, it * 5 + 4)) }
        assertEquals(setOf(layout.getLineBaseline(0), layout.getLineBaseline(1)), segments.map { it.baseline }.toSet())
        assertEquals(emptyList<MarkSegment>(), markSegments(layout, mark(text.length - 4, text.length)))
    }
}
