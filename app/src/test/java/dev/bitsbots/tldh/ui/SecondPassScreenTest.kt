package dev.bitsbots.tldh.ui

import android.content.ClipboardManager
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import dev.bitsbots.tldh.MainActivity
import dev.bitsbots.tldh.engine.EngineTestBase
import dev.bitsbots.tldh.job.CheckRecord
import dev.bitsbots.tldh.job.CheckResult
import dev.bitsbots.tldh.job.CheckStatus
import dev.bitsbots.tldh.job.CheckStop
import dev.bitsbots.tldh.job.JobStatus
import dev.bitsbots.tldh.job.JobStore
import dev.bitsbots.tldh.transcription.CohereNano
import dev.bitsbots.tldh.transcription.TestOutcome
import dev.bitsbots.tldh.transcription.TestResult
import dev.bitsbots.tldh.transcription.TestResults
import dev.bitsbots.tldh.transcription.TinyAsrGerman
import dev.bitsbots.tldh.transcription.TranscriptWord
import dev.bitsbots.tldh.transcription.WhisperModelCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** What the user sees of the second pass, through the real activity. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SecondPassScreenTest : EngineTestBase() {
    @get:Rule
    val compose = createEmptyComposeRule()

    @Before
    fun bothAreThere() {
        removeModel()
        installModel(TinyAsrGerman)
        installModel(CohereNano)
        app.getSharedPreferences("tldh_settings", 0).edit().putString("whisper_model_id", TinyAsrGerman.id).commit()
        killProcess()
    }

    private fun inApp(block: (ActivityScenario<MainActivity>) -> Unit) = ActivityScenario.launch(MainActivity::class.java).use(block)

    private fun awaitUi(condition: () -> Boolean) = compose.waitUntil(20_000) {
        shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
        condition()
    }

    private fun awaitText(text: String) = awaitUi { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun exists(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun words(text: String, step: Long = 300L, unsure: Set<String> = emptySet()) = text.split(" ").mapIndexed { i, word ->
        TranscriptWord(word, i * step, i * step + step * 2 / 3, if (word in unsure) 0.5f else 0.95f)
    }

    /** A voice note as an earlier run of the app left it, checked or not. */
    private fun stored(quick: List<TranscriptWord>, accurate: List<TranscriptWord>?, check: CheckRecord? = null) {
        val job = storedJob(JobStatus.DONE, attempts = 1, modelId = TinyAsrGerman.id, pcm = ByteArray(12 * 32_000))
        fun text(words: List<TranscriptWord>) = words.joinToString(" ") { it.text }
        val done = accurate?.let {
            CheckRecord(CheckStatus.DONE, 1, result = CheckResult(text(it), it, modelId = CohereNano.id, modelName = "Genau", elapsedMs = 30_000))
        }
        JobStore(jobs).write(job.copy(words = quick, transcript = text(quick), elapsedMs = 8_000, check = done ?: check))
    }

    private fun lines(vararg words: String) = """{"type":"words","position":2.0,"words":[""" +
        words.mapIndexed { i, word -> """{"text":"$word","start":${i * 0.3},"end":${i * 0.3 + 0.2},"p":0.95}""" }.joinToString(",") + "]}"

    /** The transcript, not the sentence of the same text above it. */
    private fun transcript(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().maxBy { it.positionInRoot.y }

    // --- While it runs, and its end ---

    @Test
    fun theTextStaysUntilTheUserAsksForTheAccurateOne() {
        quickOutput(lines("Ich", "komme", "um", "5", "Uhr."), QUICK_DONE)
        accurateOutput(lines("Ich", "komme", "um", "15", "Uhr."), QUICK_DONE)
        accurate("hold")
        storedJob(JobStatus.READY)
        inApp {
            awaitText("Wird genauer geprüft · 100 %")
            compose.onNodeWithText("Abbrechen").assertIsDisplayed()
            assertFalse("Nothing says it is over", exists("fertig"))
            assertTrue(exists("Ich komme um 5 Uhr."))
            val place = transcript("Ich komme um 5 Uhr.").positionInRoot
            releaseWhisper()
            awaitText("Genaue Fassung anzeigen")
            compose.onNodeWithText("1 wichtiger Unterschied").assertIsDisplayed()
            assertFalse("Not exchanged", exists("15 Uhr"))
            assertEquals("Nothing has moved", place, transcript("Ich komme um 5 Uhr.").positionInRoot)

            compose.onNodeWithText("Genaue Fassung anzeigen").performClick()
            awaitText("Genaue Fassung · 1 Unterschied")
            assertTrue(exists("Ich komme um 15 Uhr."))
            compose.onNodeWithText("um 15 Uhr").assertExists()
            compose.onNodeWithText("1 Stelle prüfen").assertExists()
            compose.onNodeWithText("„15 Uhr“").assertExists()
            compose.onNodeWithText("„Schnell“ hat „5 Uhr“ verstanden.").assertExists()
            compose.onNodeWithText("Schnelle anzeigen").performClick()
            awaitText("Genaue Fassung anzeigen")
            assertTrue(exists("Ich komme um 5 Uhr."))
        }
    }

    @Test
    fun whoComesBackLaterReadsTheAccurateTextAtOnce() {
        quickOutput(lines("Ich", "komme", "um", "5", "Uhr."), QUICK_DONE)
        accurateOutput(lines("Ich", "komme", "um", "15", "Uhr."), QUICK_DONE)
        accurate("hold")
        storedJob(JobStatus.READY)
        inApp { activity ->
            awaitUi { exists("Wird genauer geprüft") }
            activity.moveToState(Lifecycle.State.CREATED)
            releaseWhisper()
            awaitUi { engine.secondPass.value is SecondPass.Done }
            activity.moveToState(Lifecycle.State.RESUMED)
            awaitText("Genaue Fassung · 1 Unterschied")
            assertTrue(exists("Ich komme um 15 Uhr."))
        }
    }

    @Test
    fun cancellingKeepsTheTextAndOffersTheCheckAgain() {
        quickOutput(lines("Ich", "komme."), QUICK_DONE)
        accurateOutput(lines("Ich", "komme."), QUICK_DONE)
        accurate("hold")
        storedJob(JobStatus.READY)
        inApp {
            awaitUi { exists("Wird genauer geprüft") }
            compose.onNodeWithText("Abbrechen").performClick()
            awaitText("Genaue Prüfung abgebrochen.")
            assertTrue(exists("Ich komme."))
            accurate("ok")
            compose.onNodeWithText("Genauer prüfen").performClick()
            awaitText("Keine Unterschiede")
        }
    }

    @Test
    fun everyReasonIsNamedAndTheButtonIsThereOnlyIfItCanHelp() {
        CheckStop.entries.forEach { reason ->
            stored(words("Ich komme."), null, CheckRecord(CheckStatus.STOPPED, 2, reason))
            inApp {
                awaitText(UiText.checkStopped(reason))
                compose.onNodeWithText("Genauer prüfen").assertIsDisplayed()
                engine.endSession(null)
                awaitUi { files().isEmpty() }
            }
            killProcess()
        }
        removeModel(CohereNano)
        killProcess()
        stored(words("Ich komme."), null, CheckRecord(CheckStatus.STOPPED, 1, CheckStop.DAMAGED))
        inApp {
            awaitText(UiText.checkStopped(CheckStop.DAMAGED))
            compose.onNodeWithText("Genauer prüfen").assertDoesNotExist()
        }
    }

    @Test
    fun withTheSwitchOffTheButtonIsThere() {
        engine.setAutoCheck(false)
        killProcess()
        stored(words("Ich komme."), null)
        inApp {
            awaitText("Schnelle Fassung")
            compose.onNodeWithText("Genauer prüfen").assertIsDisplayed()
        }
    }

    // --- The accurate text ---

    @Test
    fun differencesAboutNumbersComeFirstAndEverythingElseFollows() {
        stored(
            quick = words("Ich bin da und bringe 50 Euro mit aber vielleicht"),
            accurate = words("Ich bin dir und bringe nicht 15 Euro mit wenn vielleicht", unsure = setOf("wenn"))
        )
        inApp { activity ->
            awaitText("2 Stellen prüfen")
            fun top(text: String) = compose.onNodeWithText(text).fetchSemanticsNode().positionInRoot.y
            compose.onNodeWithText("Hier sind sich „Genau“ und „Schnell“ nicht einig, oder etwas ist unsicher oder fehlt.").assertExists()
            assertTrue(top("„nicht 15 Euro“") < top("„wenn“"))
            compose.onNodeWithText("„Schnell“ hat „50 Euro“ verstanden.").assertExists()
            compose.onNodeWithText("Verneinung").assertExists()
            compose.onNodeWithText("wellig bitte prüfen").assertExists()
            compose.onNodeWithText("gepunktet unsicher oder von „Schnell“ anders verstanden").assertExists()
            compose.onNodeWithText("Antippen spielt die Stelle ab und zeigt, was „Schnell“ verstanden hat").assertExists()

            compose.onNodeWithContentDescription("Alles kopieren").performClick()
            var copied = ""
            activity.onActivity { copied = it.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString() }
            assertTrue(copied, copied.contains("Prüfen (unterschiedlich verstanden)\n- Verneinung: „nicht 15 Euro“. „Schnell“ hat „50 Euro“ verstanden.\n"))
            assertTrue(copied, copied.contains("15 Euro (unsicher erkannt)"))
        }
    }

    @Test
    fun whatOnlyQuickHeardIsASmallMarkThatSaysSo() {
        stored(quick = words("Ich komme heute Abend nicht mit zum Essen"), accurate = words("Ich komme heute Abend mit zum"))
        inApp {
            awaitText("Genaue Fassung · 2 Unterschiede")
            compose.onNodeWithText("Hier könnte etwas fehlen").assertExists()
            compose.onNodeWithText("„Schnell“ hat „nicht“ verstanden.").assertExists()
            compose.onNodeWithText("Ich komme heute Abend [hier könnte etwas fehlen] mit zum [hier könnte etwas fehlen]", substring = true).assertExists()
            val marks = compose.onAllNodes(hasContentDescription("Hier könnte etwas fehlen. „Schnell“ hat", substring = true))
            marks.assertCountEquals(2)
            marks[1].performScrollTo().performClick()
            awaitText("„Schnell“ hat „Essen“ verstanden.")
            compose.onNodeWithContentDescription("Hinweis schließen").performClick()
            awaitUi { !exists("„Schnell“ hat „Essen“ verstanden.") }
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun tappingADifferencePlaysItAndKeepsSayingWhatQuickUnderstood() {
        val accurate = words("Ich habe eine Dose gekauft und komme dann zu dir")
        stored(quick = words("Ich habe eine Hose gekauft und komme dann zu dir"), accurate = accurate)
        inApp {
            awaitText("Genaue Fassung · 1 Unterschied")
            val text = accurate.joinToString(" ") { it.text }
            val node = compose.onAllNodesWithText(text)[1]
            node.performScrollTo()
            val layouts = mutableListOf<TextLayoutResult>()
            node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            node.performTouchInput { down(layouts.single().getBoundingBox(text.indexOf("Dose") + 1).center); up() }
            awaitText("„Schnell“ hat „Hose“ verstanden.")
            compose.onNodeWithText("„Dose“").assertIsDisplayed()
            // The snippet is over soon; what it was about stays until it is closed.
            awaitUi { compose.onAllNodes(hasContentDescription("Noch einmal abspielen")).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("„Schnell“ hat „Hose“ verstanden.").assertIsDisplayed()
            compose.onNodeWithText("Schnelle anzeigen").performClick()
            awaitUi { !exists("„Schnell“ hat „Hose“ verstanden.") }
        }
    }

    /** A long note, scrolled to its middle: the same moment stays at the same height in both directions. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun switchingKeepsTheReadingPlace() {
        // Without digits, or they would show up as numbers to check.
        fun word(i: Int) = "wort" + "$i".map { 'a' + (it - '0') }.joinToString("")
        val accurate = (0 until 900).map { TranscriptWord(word(it) + if (it % 12 == 11) "." else "", it * 400L, it * 400L + 300, 0.95f) }
        // "Schnell" left out every seventh word of the first half, so everything after it stands higher up.
        stored(quick = accurate.filterIndexed { i, _ -> i > 450 || i % 7 != 3 }, accurate = accurate)
        inApp {
            awaitUi { exists("Genaue Fassung ·") }
            compose.onNodeWithText("Ganz anzeigen").performScrollTo().performClick()
            compose.waitForIdle()
            val page = compose.onNode(hasScrollAction())
            fun scrolled() = page.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
            fun heightOf(word: String): Float {
                val node = compose.onAllNodes(hasText("$word ", substring = true)).fetchSemanticsNodes().maxBy { it.size.height }
                val layouts = mutableListOf<TextLayoutResult>()
                node.config[SemanticsActions.GetTextLayoutResult].action!!(layouts)
                val offset = layouts.single().layoutInput.text.text.indexOf("$word ")
                return node.positionInRoot.y + layouts.single().getLineTop(layouts.single().getLineForOffset(offset))
            }
            val bar = compose.onNodeWithText("Schnelle anzeigen").fetchSemanticsNode().boundsInRoot.bottom
            page.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, heightOf(word(600)) - bar - 40f) }
            awaitUi { abs(heightOf(word(600)) - bar - 40f) < 2f }
            val before = scrolled()
            val line = compose.onNodeWithText("Schnelle anzeigen").fetchSemanticsNode().size.height

            compose.onNodeWithText("Schnelle anzeigen").performClick()
            awaitText("Genaue Fassung anzeigen")
            awaitUi { scrolled() != before }
            compose.waitForIdle()
            assertTrue("the word is at ${heightOf(word(600))}, was at ${bar + 40f}", abs(heightOf(word(600)) - bar - 40f) <= 1.5f * line)
            compose.onNodeWithText("Genaue Fassung anzeigen").performClick()
            awaitUi { exists("Genaue Fassung ·") && abs(scrolled() - before) <= 1.5f * line }
        }
    }

    // --- Settings, setup, start screen ---

    private fun openSettings() {
        awaitText("So geht's")
        compose.onNodeWithContentDescription("Einstellungen").performClick()
        awaitText("Dein Handy")
    }

    private val switch = hasText("Automatisch genau prüfen") and isToggleable()

    @Test
    fun theSwitchIsThereOnlyWithBothAndBothAreNamedAsInUse() {
        inApp {
            awaitText("Schnell + Genau · bereit")
            openSettings()
            compose.onNode(switch).assertIsOn()
            assertTrue(exists("Aktiv · 39 MB") && exists("Prüft danach · 335 MB"))
            compose.onNodeWithText("Tempo mit „Schnell“").assertExists()
            compose.onNodeWithText("Tempo mit „Genau“").assertExists()
            compose.onNodeWithText("Modell löschen").performScrollTo().performClick()
            compose.onNodeWithText("Beide Modelle löschen?").assertIsDisplayed()
            assertTrue(exists("Soll nur „Genau“ weg, schalte vorher „Automatisch genau prüfen“ aus."))
            compose.onAllNodesWithText("Abbrechen")[0].performClick()

            compose.onNode(switch).performScrollTo().performClick()
            compose.onNode(switch).assertIsOff()
            assertFalse(engine.models.value.autoCheck)
            compose.onNodeWithText("Ungenutzte löschen").performScrollTo().performClick()
            compose.onNodeWithText("„Genau“ wird gelöscht, das macht 335 MB frei. „Schnell“ bleibt.").assertIsDisplayed()
            compose.onNodeWithText("Löschen").performClick()
            awaitUi { compose.onAllNodes(switch).fetchSemanticsNodes().isEmpty() }
        }
    }

    @Test
    fun accurateIsOfferedOnceQuickIsThereAndOnlyOnALargePhone() {
        removeModel(CohereNano)
        killProcess()
        inApp {
            awaitText("Schnell · bereit")
            compose.onNodeWithText("Dazu passt: Genau").assertExists()
            assertTrue(exists("am besten über WLAN"))
            compose.onNodeWithText("Laden · 335 MB").performScrollTo().assertExists()
            assertNull(engine.models.value.download)
            compose.onNodeWithText("Nicht jetzt").performScrollTo().performClick()
            compose.onNodeWithText("Dazu passt: Genau").assertDoesNotExist()
        }
        app.getSharedPreferences("tldh_settings", 0).edit().remove("accurate_offer_dismissed").commit()
        phone(ramGb = 3.6, freeMb = 2_000)
        killProcess()
        inApp {
            awaitText("Schnell · bereit")
            compose.onNodeWithText("Dazu passt: Genau").assertDoesNotExist()
        }
    }

    @Test
    fun whisperIsNoLongerOfferedToNewUsersUntilQuickFails() {
        removeModel(CohereNano)
        killProcess()
        inApp {
            openSettings()
            assertTrue(exists("Genau") && !exists("Ausgewogen") && !exists("Gründlich"))
        }
        TestResults(app.getSharedPreferences("tldh_settings", 0)).put(TinyAsrGerman, TestResult(TestOutcome.CRASHED))
        killProcess()
        inApp {
            openSettings()
            assertTrue(exists("Ausgewogen") && exists("Gründlich"))
        }
    }

    @Test
    fun theFirstSetupOffersOnlyQuickAndAFailureOffersEverythingElse() {
        removeModel(TinyAsrGerman)
        removeModel(CohereNano)
        killProcess()
        storedJob(JobStatus.READY)
        inApp {
            awaitText("Einmal einrichten")
            assertTrue(exists("Laden und loslegen · 34 MB"))
            assertFalse(exists("Ausgewogen") || exists("Cohere"))
        }
        installModel(TinyAsrGerman)
        whisper("crashed")
        killProcess()
        inApp {
            awaitText("Andere Erkennung wählen")
            compose.onNodeWithText("Andere Erkennung wählen").performClick()
            awaitUi { exists("Ausgewogen") }
            assertTrue(exists("Genau") && exists("Gründlich"))
        }
    }

    @Test
    fun whisperUsersKeepTheirModelInTheList() {
        installModel(WhisperModelCatalog.base)
        killProcess()
        inApp {
            openSettings()
            compose.onNode(hasText("Ausgewogen") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
            awaitUi { engine.models.value.active == WhisperModelCatalog.base }
            compose.onNode(switch).assertIsOff()
            assertFalse("The one that is not on the phone", exists("Gründlich"))
        }
    }
}
