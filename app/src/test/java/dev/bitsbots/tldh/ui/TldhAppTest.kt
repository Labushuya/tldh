package dev.bitsbots.tldh.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import dev.bitsbots.tldh.MainActivity
import dev.bitsbots.tldh.engine.EngineTestBase
import dev.bitsbots.tldh.engine.TldhEngine
import dev.bitsbots.tldh.job.JobStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.TimeUnit

/** What the user sees and can do with a restored voice note, through the real activity. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TldhAppTest : EngineTestBase() {
    @get:Rule
    val compose = createEmptyComposeRule()

    private fun inApp(block: (ActivityScenario<MainActivity>) -> Unit) = ActivityScenario.launch(MainActivity::class.java).use(block)

    private fun awaitUi(condition: () -> Boolean) = compose.waitUntil(20_000) {
        shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
        condition()
    }

    private fun awaitText(text: String) = awaitUi { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun ActivityScenario<MainActivity>.back() = onActivity { it.onBackPressedDispatcher.onBackPressed() }

    private val playButtons = hasContentDescription("Stelle bei", substring = true)
    private val noPlayback = hasText("Anhören geht nicht", substring = true)

    @Test
    fun backOnAnInterruptedVoiceNoteDiscardsNothing() {
        val job = storedJob(JobStatus.TRANSCRIBING, attempts = 2)
        inApp { activity ->
            awaitText("Sprachnachricht unterbrochen")
            activity.onActivity { assertFalse("Back belongs to the system here", it.onBackPressedDispatcher.hasEnabledCallbacks()) }
            activity.back()
            compose.waitForIdle()
            assertTrue(state is TldhUiState.Interrupted)
            assertEquals(job, onDisk())
        }
    }

    @Test
    fun interruptedVoiceNoteIsDiscardedWithTheButton() {
        storedJob(JobStatus.TRANSCRIBING, attempts = 2)
        inApp {
            awaitText("Erneut versuchen")
            compose.onNodeWithText("Verwerfen").performClick()
            awaitUi { files().isEmpty() }
            assertEquals(TldhUiState.Idle, state)
        }
    }

    @Test
    fun failureNamesTheReasonAndOffersARetry() {
        storedJob(JobStatus.READY)
        whisper("killed")
        inApp {
            awaitText("Erkennung abgebrochen")
            compose.onNodeWithText("Arbeitsspeicher", substring = true).assertIsDisplayed()
            compose.onNodeWithText("Technischer Grund: Erkennung beendet, Code 137").assertIsDisplayed()
            whisper("ok")
            compose.onNodeWithText("Erneut versuchen").performClick()
            awaitUi { state is TldhUiState.Result }
        }
    }

    @Test
    fun setupOfARestoredVoiceNoteSaysThatItWaitsAndAsksBeforeDiscarding() {
        storedJob(JobStatus.READY)
        removeModel()
        inApp { activity ->
            awaitText("Sprachnachricht wartet")
            compose.onNodeWithContentDescription("Schließen").performClick()
            compose.onNodeWithText("Sprachnachricht verwerfen?").assertIsDisplayed()
            compose.onNodeWithText("Weiter einrichten").performClick()
            assertEquals(JobStatus.READY, onDisk().status)

            activity.back()
            compose.onNodeWithText("Sprachnachricht verwerfen?").assertIsDisplayed()
            assertEquals(JobStatus.READY, onDisk().status)
            compose.onNodeWithText("Verwerfen").performClick()
            awaitUi { files().isEmpty() }
            assertEquals(TldhUiState.Idle, state)
            assertEquals(TldhEngine.TOAST_DISCARDED, engine.toast.value)
        }
    }

    @Test
    fun resultWithoutAudioCopyShowsTheTextAndSaysThatListeningIsOff() {
        storedJob(JobStatus.DONE, attempts = 1, withAudio = false)
        inApp {
            awaitText("Kurz gesagt")
            compose.onAllNodes(playButtons).assertCountEquals(0)
            assertTrue(compose.onAllNodes(noPlayback).fetchSemanticsNodes().isNotEmpty())
        }
    }

    @Test
    fun resultWithAudioCopyOffersListening() {
        storedJob(JobStatus.DONE, attempts = 1)
        inApp {
            awaitText("Kurz gesagt")
            assertTrue(compose.onAllNodes(playButtons).fetchSemanticsNodes().isNotEmpty())
            compose.onAllNodes(noPlayback).assertCountEquals(0)
        }
    }

    /** Three buttons and the gesture line: the end of the result scrolls clear of both, and nothing shines through. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun navigationBarNeverCoversTheEndOfTheResult() {
        storedJob(JobStatus.DONE, attempts = 1)
        inApp { activity ->
            awaitText("Kurz gesagt")
            compose.onNodeWithText("Technische Details").performScrollTo().performClick()
            compose.waitForIdle()
            listOf(48, 24).forEach { barDp ->
                var bar = 0
                activity.onActivity {
                    bar = (barDp * it.resources.displayMetrics.density).toInt()
                    val insets = WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, bar)).build()
                    it.window.decorView.dispatchApplyWindowInsets(insets.toWindowInsets()!!)
                }
                val page = compose.onNode(hasScrollAction())
                page.performSemanticsAction(SemanticsActions.ScrollBy) { scroll -> scroll(0f, -100_000f) }
                awaitUi { page.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value() == 0f }
                assertEquals("Text behind the $barDp dp bar", 0, brightPixels(activity, bar))

                page.performSemanticsAction(SemanticsActions.ScrollBy) { scroll -> scroll(0f, 100_000f) }
                awaitUi { page.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].run { value() == maxValue() } }
                val screen = compose.onRoot().fetchSemanticsNode().boundsInRoot
                val last = compose.onAllNodes(hasText("· ", substring = true)).fetchSemanticsNodes().maxOf { it.boundsInRoot.bottom }
                assertTrue("End of the result at $last, $barDp dp bar from ${screen.bottom - bar}", last <= screen.bottom - bar)
            }
        }
    }

    /** Pixels in the lowest [height] rows that are as bright as open text; the glass dims it to 38 % (its blur is not drawn here). */
    private fun brightPixels(activity: ActivityScenario<MainActivity>, height: Int): Int {
        var bright = 0
        activity.onActivity {
            val view = it.window.decorView
            val picture = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(picture))
            for (y in view.height - height until view.height) for (x in 0 until view.width) {
                if (Color.red(picture.getPixel(x, y)) > 128) bright++
            }
        }
        return bright
    }

    @Test
    fun resultOnScreenResetsItsOpenCounter() {
        storedJob(JobStatus.DONE, attempts = 1, resultOpens = 1)
        inApp {
            awaitText("Kurz gesagt")
            awaitUi { onDisk().resultOpens == 0 }
        }
    }
}
