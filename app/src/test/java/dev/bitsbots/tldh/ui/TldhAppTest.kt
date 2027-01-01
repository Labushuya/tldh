package dev.bitsbots.tldh.ui

import android.os.Looper
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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

    @Test
    fun resultOnScreenResetsItsOpenCounter() {
        storedJob(JobStatus.DONE, attempts = 1, resultOpens = 1)
        inApp {
            awaitText("Kurz gesagt")
            awaitUi { onDisk().resultOpens == 0 }
        }
    }
}
