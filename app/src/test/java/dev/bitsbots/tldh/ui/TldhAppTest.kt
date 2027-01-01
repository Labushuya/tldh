package dev.bitsbots.tldh.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isSelected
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
import dev.bitsbots.tldh.transcription.TinyAsrGerman
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
    fun setupOfANewInstallationProposesQuickWithItsSize() {
        storedJob(JobStatus.READY)
        removeModel()
        inApp {
            awaitText("Einmal einrichten")
            compose.onNodeWithText("Laden und loslegen · 34 MB").assertIsDisplayed()
            compose.onNode(hasText("Schnell") and isSelected()).assertExists()
            compose.onNodeWithText("34 MB Download, einmalig", substring = true).assertExists()
            assertNull(engine.models.value.download)
        }
    }

    @Test
    fun setupAfterTheStartedModelWasDeletedGoesOnWithTheInstalledOne() {
        storedJob(JobStatus.TRANSCRIBING, attempts = 1, modelId = TinyAsrGerman.id)
        inApp {
            awaitText("Erkennung wählen")
            compose.onNode(hasText("Ausgewogen") and isSelected()).assertExists()
            compose.onNodeWithText("Verwenden und loslegen").performClick()
            awaitUi { state is TldhUiState.Result }
        }
    }

    @Test
    fun whisperUsersSeeTheOfferUntilTheyDeclineIt() {
        inApp {
            awaitText("Neu: Schnell")
            compose.onNodeWithText("Ausgewogen · bereit").assertExists()
            compose.onNodeWithText("Laden · 34 MB").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Nicht jetzt").performScrollTo().performClick()
            compose.onNodeWithText("Neu: Schnell").assertDoesNotExist()
            assertNull(engine.models.value.download)
        }
        inApp {
            awaitText("So geht's")
            compose.onNodeWithText("Neu: Schnell").assertDoesNotExist()
        }
    }

    @Test
    fun afterSwitchingTheSettingsOfferToDeleteOnlyTheUnusedModel() {
        installModel(TinyAsrGerman)
        engine.activateModel(TinyAsrGerman)
        inApp {
            awaitText("Schnell · bereit")
            compose.onNodeWithContentDescription("Einstellungen").performClick()
            awaitText("Ungenutzte löschen")
            compose.onNodeWithText("Ungenutzte löschen").performScrollTo().performClick()
            compose.onNodeWithText("„Ausgewogen“ wird gelöscht, das macht 60 MB frei. „Schnell“ bleibt.").assertIsDisplayed()
            compose.onNodeWithText("Löschen").performClick()
            awaitText("Modell löschen")
            assertEquals(listOf(TinyAsrGerman), engine.models.value.installed)
        }
    }

    @Test
    fun settingsShowTheLicenseTexts() {
        inApp {
            awaitText("So geht's")
            compose.onNodeWithContentDescription("Einstellungen").performClick()
            awaitText("Lizenzen")
            compose.onNodeWithText("Lizenzen").performScrollTo().performClick()
            listOf("Silero VAD ·" to "Copyright (c) 2020-present Silero Team", "TinyASR · Apache" to "Apache License").forEach { (component, text) ->
                compose.onNode(hasText(component, substring = true) and hasClickAction()).performScrollTo().performClick()
                compose.onNode(hasText(text, substring = true) and hasAnyAncestor(isDialog()) and !hasText("·", substring = true)).assertExists()
                compose.onNodeWithText("Schließen").performClick()
            }
        }
    }

    @Test
    fun unsureTimesAreMarkedInTheKeyPointsAndAllChecksCanBeShown() {
        removeModel()
        installModel(TinyAsrGerman)
        val words = (1..8).joinToString(",") { """{"text":"$it:30","start":0.1,"end":0.2,"p":0.3},{"text":"Uhr.","start":0.2,"end":0.3,"p":0.9}""" }
        quickOutput("""{"type":"words","position":2.0,"words":[$words]}""", QUICK_DONE)
        storedJob(JobStatus.READY)
        inApp {
            awaitText("8 Stellen prüfen")
            compose.onAllNodes(hasText("„", substring = true) and hasText(":30“", substring = true)).assertCountEquals(6)
            compose.onNodeWithText("Alle 8 Stellen anzeigen").performScrollTo().performClick()
            compose.onAllNodes(hasText("„", substring = true) and hasText(":30“", substring = true)).assertCountEquals(8)
            compose.onAllNodes(hasContentDescription("unsicher erkannt")).assertCountEquals(5)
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
