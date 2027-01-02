package dev.bitsbots.tldh.ui

import android.content.ClipboardManager
import android.os.Looper
import android.view.accessibility.AccessibilityManager
import android.view.inputmethod.EditorInfo
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import dev.bitsbots.tldh.MainActivity
import dev.bitsbots.tldh.engine.EngineTestBase
import dev.bitsbots.tldh.job.CheckRecord
import dev.bitsbots.tldh.job.CheckResult
import dev.bitsbots.tldh.job.CheckStatus
import dev.bitsbots.tldh.job.JobStatus
import dev.bitsbots.tldh.job.JobStore
import dev.bitsbots.tldh.transcription.CohereNano
import dev.bitsbots.tldh.transcription.SpeechGap
import dev.bitsbots.tldh.transcription.TinyAsrGerman
import dev.bitsbots.tldh.transcription.TranscriptWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAudioTrack
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** Listening to a place and correcting it, through the real activity. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CorrectionScreenTest : EngineTestBase() {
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

    private fun awaitUi(condition: () -> Boolean) = compose.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
        condition()
    }

    private fun exists(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun awaitText(text: String) = awaitUi { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun words(text: String, unsure: Set<String> = emptySet()) = text.split(" ").mapIndexed { i, word ->
        TranscriptWord(word, i * 400L, i * 400L + 300, if (word in unsure) 0.5f else 0.95f)
    }

    private fun stored(quick: List<TranscriptWord>, accurate: List<TranscriptWord>? = null, gaps: List<SpeechGap> = emptyList()) {
        val job = storedJob(JobStatus.DONE, attempts = 1, modelId = TinyAsrGerman.id, pcm = ByteArray(20 * 32_000) { (it % 11).toByte() })
        fun text(words: List<TranscriptWord>) = words.joinToString(" ") { it.text }
        val check = accurate?.let { CheckRecord(CheckStatus.DONE, 1, result = CheckResult(text(it), it, modelId = CohereNano.id, modelName = "Genau", elapsedMs = 30_000)) }
        JobStore(jobs).write(job.copy(words = quick, transcript = text(quick), gaps = gaps, elapsedMs = 8_000, check = check))
    }

    /** The transcript; the same sentence also stands above it. */
    private fun transcript(): SemanticsNode = compose.onAllNodes(hasText(engine.shown.split(" ").first(), substring = true)).fetchSemanticsNodes()
        .filter { SemanticsActions.GetTextLayoutResult in it.config && it.config[SemanticsProperties.Text].singleOrNull()?.text?.startsWith(engine.shown.take(12)) == true }
        .maxBy { it.positionInRoot.y }

    private val dev.bitsbots.tldh.engine.TldhEngine.shown get() = (flow.value as TldhUiState.Result).transcription.transcript!!

    private fun layoutOf(node: SemanticsNode): TextLayoutResult = mutableListOf<TextLayoutResult>().also { node.config[SemanticsActions.GetTextLayoutResult].action!!(it) }.single()

    /** Where [word] is on the screen: its upper and lower edge, and its middle. */
    private fun boxOf(word: String): Rect {
        val node = transcript()
        val at = Regex("(^| )" + Regex.escape(word) + "($| )").find(layoutOf(node).layoutInput.text.text)!!.range.first + 2
        return layoutOf(node).getBoundingBox(at).translate(node.positionInRoot)
    }

    private val page get() = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))[0]

    /** Brings a word of the transcript to about the same height every time, if the page is long enough for it. */
    private fun scrollTo(word: String, height: Float = compose.onRoot().fetchSemanticsNode().size.height * 0.4f) {
        awaitStill()
        page.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, boxOf(word).top - height) }
        awaitStill()
    }

    private fun touch(word: String) {
        val box = boxOf(word)
        compose.onRoot().performTouchInput { down(box.center); up() }
        awaitStill()
    }

    /** Touches a word and waits for the pane. */
    private fun tap(word: String) {
        touch(word)
        awaitUi { compose.onAllNodes(hasContentDescription("Stelle schließen")).fetchSemanticsNodes().isNotEmpty() }
        awaitStill()
    }

    /** What the engine says arrives through the main thread, and then things move for a moment. */
    private fun awaitStill() = repeat(3) {
        shadowOf(Looper.getMainLooper()).idleFor(200, TimeUnit.MILLISECONDS)
        compose.waitForIdle()
    }

    private fun SemanticsNodeInteraction.press() {
        performClick()
        awaitStill()
    }

    private fun keyboard(activity: ActivityScenario<MainActivity>, height: Int) = activity.onActivity {
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, height))
            .setVisible(WindowInsetsCompat.Type.ime(), height > 0)
            .build()
        it.window.decorView.dispatchApplyWindowInsets(insets.toWindowInsets()!!)
    }

    /** The words of the open place. While something is typed, the pane shows them among the words around them. */
    private fun opened(): String = (state as TldhUiState.Result).text.let { text -> text.wordsIn(engine.drafts.value.of(text.version)!!.place).joinToString(" ") { it.text } }

    private val field: SemanticsNodeInteraction get() = compose.onNode(hasSetTextAction())

    private fun copied(activity: ActivityScenario<MainActivity>): String {
        compose.onNodeWithContentDescription("Alles kopieren").performClick()
        var text = ""
        activity.onActivity { text = it.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString() }
        return text
    }

    // --- From the word to the correction and back ---

    @Test
    fun anyWordCanBeHeardTypedOverTakenBackAndReset() {
        stored(words("Ich habe gestern eine Hose gekauft"))
        val heard = ByteArrayOutputStream()
        val listener = ShadowAudioTrack.OnAudioDataWrittenListener { _, bytes, _ -> heard.write(bytes) }
        ShadowAudioTrack.addAudioDataListener(listener)
        try {
            inApp { activity ->
                awaitText("Antippen spielt ein Wort ab. Dann kannst du es berichtigen.")
                scrollTo(engine.shown.substringBefore(' '))
                tap("Hose")
                compose.onNodeWithText("„Hose“").assertIsDisplayed()
                compose.onNodeWithText("0:01").assertIsDisplayed()
                awaitUi { heard.size() > 0 }
                assertFalse("It was recognized for sure, so there is nothing to confirm", exists("Stimmt so"))
                heard.reset()
                awaitUi { compose.onAllNodes(hasContentDescription("Noch einmal abspielen")).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithContentDescription("Noch einmal abspielen").press()
                awaitUi { heard.size() > 0 }

                compose.onNodeWithText("Selbst tippen").press()
                awaitUi { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
                assertEquals("Hose", field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
                assertEquals("In the summary, in the transcript and next to the field", 3, compose.onAllNodesWithText("Ich habe gestern eine Hose gekauft").fetchSemanticsNodes().size)
                field.performTextReplacement("rote Dose")
                compose.onNodeWithText("Übernehmen").press()
                awaitText("„Hose“ ist jetzt „rote Dose“.")
                awaitUi { "rote Dose" in engine.shown }
                awaitStill()
                assertTrue(exists("Ich habe gestern eine rote Dose gekauft"))
                compose.onNodeWithText("unterstrichen von dir").assertExists()
                val text = copied(activity)
                assertTrue(text, "Transkript\nIch habe gestern eine rote Dose gekauft" in text)

                tap("Dose")
                compose.onNodeWithText("„rote Dose“").assertIsDisplayed()
                compose.onNodeWithText("von dir").assertIsDisplayed()
                compose.onNodeWithText("Von dir geändert. Erkannt wurde „Hose“.").assertIsDisplayed()
                compose.onNodeWithText("Zurücksetzen").press()
                awaitText("Hier steht wieder „Hose“.")
                awaitUi { "Hose" in engine.shown }
                compose.onNodeWithText("Rückgängig").press()
                awaitUi { "rote Dose" in engine.shown }
                compose.onNodeWithText("Rückgängig").assertDoesNotExist()
            }
        } finally {
            ShadowAudioTrack.removeAudioDataListener(listener)
        }
    }

    @Test
    fun aRemovedWordLeavesASmallMarkThatSaysWhatWasThere() {
        stored(words("Ich komme also äh morgen"))
        inApp { activity ->
            awaitText("Transkript")
            scrollTo(engine.shown.substringBefore(' '))
            tap("also")
            compose.onNodeWithText("Entfernen").press()
            awaitText("„also“ ist entfernt.")
            awaitUi { engine.shown == "Ich komme äh morgen" }
            awaitStill()
            assertFalse("[von dir entfernt]" in copied(activity))
            compose.onNodeWithContentDescription("Hier hast du „also“ entfernt").press()
            compose.onNodeWithText("Entfernt").assertIsDisplayed()
            compose.onNodeWithText("Von dir entfernt. Erkannt wurde „also“.").assertIsDisplayed()
            compose.onNodeWithText("Zurücksetzen").press()
            awaitUi { engine.shown == "Ich komme also äh morgen" }
        }
    }

    @Test
    fun whatTheOtherRecognitionUnderstoodCanBeTakenOverInBothTexts() {
        stored(words("Ich habe eine Hose und fahre"), words("Ich habe eine Dose und Jahre"))
        inApp {
            awaitText("Genaue Fassung · 2 Unterschiede")
            scrollTo(engine.shown.substringBefore(' '))
            tap("Jahre")
            compose.onNodeWithText("„Schnell“ hat „fahre“ verstanden.").assertIsDisplayed()
            compose.onNodeWithText("„fahre“ übernehmen").press()
            awaitText("Genaue Fassung · 1 Unterschied")
            tap("Dose")
            compose.onNodeWithText("Stimmt so").press()
            awaitText("Als richtig gemerkt.")
            awaitText("Genaue Fassung · Keine Unterschiede")

            compose.onNodeWithText("Schnelle anzeigen").press()
            awaitUi { engine.shown.startsWith("Ich habe eine Hose") }
            awaitStill()
            scrollTo(engine.shown.substringBefore(' '))
            tap("Hose")
            // "Stimmt so" was about the word of "Genau"; here another one stands, so the user is asked.
            assertEquals("In the list and in the pane", 2, compose.onAllNodesWithText("Von dir bestätigt: „Dose“, übernehmen?").fetchSemanticsNodes().size)
        }
    }

    // --- The selection ---

    @Test
    fun theSelectionGrowsAndShrinksUntilTheEndsOfTheText() {
        stored(words("eins zwei drei vier"))
        inApp {
            awaitText("Transkript")
            scrollTo(engine.shown.substringBefore(' '))
            tap("zwei")
            compose.onNodeWithContentDescription("Das erste Wort weglassen").assertIsNotEnabled()
            compose.onNodeWithContentDescription("Ein Wort davor dazunehmen").press()
            compose.onNodeWithText("„eins zwei“").assertIsDisplayed()
            compose.onNodeWithContentDescription("Ein Wort davor dazunehmen").assertIsNotEnabled()
            compose.onNodeWithContentDescription("Ein Wort danach dazunehmen").press()
            compose.onNodeWithText("„eins zwei drei“").assertIsDisplayed()
            compose.onNodeWithContentDescription("Das erste Wort weglassen").press()
            compose.onNodeWithContentDescription("Das letzte Wort weglassen").assertIsEnabled().press()
            compose.onNodeWithText("„zwei“").assertIsDisplayed()
            compose.onNodeWithText("Selbst tippen").press()
            field.performTextReplacement("zwo")
            field.performImeAction()
            awaitUi { engine.shown == "eins zwo drei vier" }
        }
    }

    // --- "Stellen prüfen" ---

    @Test
    fun whatIsCorrectedOrConfirmedLeavesTheList() {
        val words = words("Ich komme nicht um acht weil ich muss", unsure = setOf("nicht", "acht"))
        stored(words.dropLast(1) + words.last().copy(startMs = 9_000, endMs = 9_300), gaps = listOf(SpeechGap(3_200, 8_900)))
        inApp {
            awaitText("3 Stellen prüfen")
            compose.onNode(hasText("Nicht verstanden") and hasClickAction()).performScrollTo().press()
            compose.onNodeWithText("Hier fehlt Text").assertIsDisplayed()
            compose.onNodeWithText("Selbst tippen").press()
            compose.onNodeWithText("Übernehmen").assertIsNotEnabled()
            field.performTextReplacement("noch arbeiten")
            compose.onNodeWithText("Übernehmen").assertIsEnabled().press()
            awaitText("„noch arbeiten“ ist ergänzt.")
            awaitText("2 Stellen prüfen")
            assertEquals("Ich komme nicht um acht weil ich noch arbeiten muss", engine.shown)
            assertFalse(exists("nicht verstanden · "))

            compose.onNode(hasText("„nicht“") and hasClickAction()).performScrollTo().press()
            compose.onNodeWithText("Stimmt so").press()
            awaitText("1 Stelle prüfen")
            compose.onNode(hasText("„acht“") and hasClickAction()).performScrollTo().press()
            compose.onNodeWithText("Stimmt so").press()
            awaitText("Keine Stelle mehr offen")
            assertFalse(exists("gepunktet"))
        }
    }

    @Test
    fun aCorrectionWithoutACertainPlaceIsAskedAboutAndNeverLost() {
        stored(words("Ich Maus gekauft"), words("Ich habe ein Haus gekauft"))
        inApp { activity ->
            awaitText("Genaue Fassung · 1 Unterschied")
            compose.onNodeWithText("Schnelle anzeigen").press()
            awaitUi { engine.shown == "Ich Maus gekauft" }
            awaitStill()
            scrollTo(engine.shown.substringBefore(' '))
            tap("Maus")
            compose.onNodeWithText("„Genau“ hat „habe ein Haus“ verstanden.").assertIsDisplayed()
            compose.onNodeWithText("Selbst tippen").press()
            field.performTextReplacement("Haus")
            compose.onNodeWithText("Übernehmen").press()
            awaitUi { engine.shown == "Ich Haus gekauft" }
            compose.onNodeWithText("Genaue Fassung anzeigen").press()
            awaitText("Genaue Fassung · 1 Korrektur offen")
            compose.onNodeWithText("Deine Korrektur: „Haus“, übernehmen?").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Hier steht jetzt „habe ein Haus“.").assertExists()
            compose.onNodeWithText("1 Stelle prüfen").assertExists()
            val text = copied(activity)
            assertTrue(text, "Deine Korrekturen, hier noch nicht übernommen\n- „Haus“" in text)
            compose.onNodeWithText("Nicht übernehmen").press()
            awaitText("Nicht übernommen. In der anderen Fassung bleibt sie.")
            awaitText("Genaue Fassung · 1 Unterschied")
            compose.onNodeWithText("Rückgängig").press()
            awaitText("Deine Korrektur: „Haus“, übernehmen?")
            compose.onNodeWithText("Übernehmen").performScrollTo().press()
            awaitUi { engine.shown == "Ich Haus gekauft" }
        }
    }

    // --- Nothing started is lost ---

    @Test
    fun turningThePhoneAndTheEndOfTheAppKeepPlaceAndInput() {
        stored(words("Gruß an Tonas und Mia"))
        inApp { activity ->
            awaitText("Transkript")
            scrollTo(engine.shown.substringBefore(' '))
            tap("Tonas")
            compose.onNodeWithContentDescription("Ein Wort davor dazunehmen").press()
            compose.onNodeWithText("Selbst tippen").press()
            field.performTextReplacement("an Jon")
            activity.recreate()
            awaitUi { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
            assertEquals("an Jon", field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            assertEquals("an Tonas", opened())
            engine.onResultShown()
            awaitUi { onDisk().resultOpens == 0 && files().any { it.endsWith(JobStore.DRAFTS_NAME) } }
        }
        killProcess()
        inApp {
            awaitUi { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
            assertEquals("an Jon", field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            assertEquals("an Tonas", opened())
            field.performTextReplacement("an Jonas")
            compose.onNodeWithText("Übernehmen").press()
            awaitUi { engine.shown == "Gruß an Jonas und Mia" }
        }
    }

    @Test
    fun backLeavesTheFieldThenThePlaceAndOnlyThenTheVoiceNote() {
        stored(words("Gruß an Tonas und Mia"))
        inApp { activity ->
            fun back() {
                activity.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                awaitStill()
            }
            awaitText("Transkript")
            scrollTo(engine.shown.substringBefore(' '))
            tap("Tonas")
            compose.onNodeWithText("Selbst tippen").press()
            awaitStill()
            back()
            compose.onNode(hasSetTextAction()).assertDoesNotExist()
            compose.onNodeWithText("„Tonas“").assertIsDisplayed()
            back()
            awaitUi { !exists("„Tonas“") }
            assertTrue(state is TldhUiState.Result)
            back()
            awaitUi { state == TldhUiState.Idle }
        }
    }

    @Test
    fun aTouchOnAnotherWordDoesNotThrowAwayWhatIsTyped() {
        stored(words("Gruß an Tonas und Mia"))
        inApp {
            awaitText("Transkript")
            scrollTo(engine.shown.substringBefore(' '))
            tap("Tonas")
            tap("Mia")
            compose.onNodeWithText("„Mia“").assertIsDisplayed()
            tap("Tonas")
            compose.onNodeWithText("Selbst tippen").press()
            field.performTextReplacement("Jonas")
            touch("Mia")
            assertEquals("Tonas", opened())
            assertEquals("Jonas", field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        }
    }

    // --- Reading on ---

    /** Without digits, or they would show up as numbers to check. */
    private fun word(i: Int) = "wort" + "$i".map { 'a' + (it - '0') }.joinToString("")

    private fun longText() = (0 until 900).map { i ->
        // Some words that are listed above the transcript.
        val listed = mapOf(300 to "nicht", 420 to "kein", 500 to "nie")[i]
        TranscriptWord((listed ?: word(i)) + if (i % 12 == 11) "." else "", i * 400L, i * 400L + 300, if (listed != null) 0.3f else 0.95f)
    }

    private fun openLongText(at: Int) {
        awaitText("Ganz anzeigen")
        compose.onNodeWithText("Ganz anzeigen").performScrollTo().press()
        awaitStill()
        scrollTo(word(at))
    }

    /** The list above gets shorter with every answer, and the summary can change, too. In no single frame the text moves. */
    @Test
    fun theTextUnderTheEyesDoesNotMoveWhenSomethingAboveItChanges() {
        stored(longText())
        inApp {
            awaitText("3 Stellen prüfen")
            openLongText(at = 425)
            tap("kein")
            val before = boxOf(word(425)).top
            val seen = mutableListOf<Float>()
            compose.mainClock.autoAdvance = false
            compose.onNodeWithText("Stimmt so").performClick()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
            while (!exists("2 Stellen prüfen") && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idleFor(5, TimeUnit.MILLISECONDS)
                compose.mainClock.advanceTimeByFrame()
                seen += boxOf(word(425)).top
            }
            repeat(40) {
                compose.mainClock.advanceTimeByFrame()
                seen += boxOf(word(425)).top
            }
            compose.mainClock.autoAdvance = true
            assertTrue(exists("2 Stellen prüfen"))
            assertEquals("The word moved: ${seen.distinct()}", emptyList<Float>(), seen.filter { abs(it - before) > 1f })
        }
    }

    /** The keyboard takes the lower half. What is being corrected stays visible above the pane, and the field above the keyboard. */
    @Test
    fun theKeyboardCoversNeitherTheFieldNorThePlace() {
        stored(longText())
        inApp { activity ->
            awaitText("3 Stellen prüfen")
            openLongText(at = 700)
            // Close to the lower edge.
            scrollTo(word(700), height = compose.onRoot().fetchSemanticsNode().size.height - 120f)
            tap(word(700))
            compose.onNodeWithText("Selbst tippen").press()
            awaitStill()
            val screen = compose.onRoot().fetchSemanticsNode().size.height
            var keyboard = 0
            activity.onActivity { keyboard = (280 * it.resources.displayMetrics.density).toInt() }
            keyboard(activity, keyboard)
            fun paneTop() = compose.onNodeWithContentDescription("Stelle schließen").fetchSemanticsNode().boundsInRoot.top
            awaitUi { field.fetchSemanticsNode().boundsInRoot.bottom <= screen - keyboard }
            assertTrue(compose.onNodeWithText("Übernehmen").fetchSemanticsNode().boundsInRoot.bottom <= screen - keyboard)
            awaitUi { boxOf(word(700)).bottom <= paneTop() }
            val bar = compose.onNodeWithText("Genauer prüfen").fetchSemanticsNode().boundsInRoot.bottom
            assertTrue("${boxOf(word(700)).top} is below the bar that ends at $bar", boxOf(word(700)).top >= bar)
            // And back again when it goes.
            keyboard(activity, 0)
            awaitUi { field.fetchSemanticsNode().boundsInRoot.bottom > screen - keyboard }
            awaitStill()
            assertTrue(boxOf(word(700)).let { it.top >= bar && it.bottom <= paneTop() })
        }
    }

    /** Names from a private voice note must not turn up in the suggestions of the keyboard. */
    @Test
    fun theKeyboardIsAskedNotToLearnWhatIsTyped() {
        stored(words("Gruß an Tonas"))
        inApp { activity ->
            awaitText("Transkript")
            scrollTo("Gruß")
            tap("Tonas")
            compose.onNodeWithText("Selbst tippen").press()
            val info = EditorInfo()
            activity.onActivity { assertNotNull(it.window.decorView.findFocus().onCreateInputConnection(info)) }
            assertTrue("flags ${info.imeOptions}", info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0)
        }
    }

    // --- For everybody ---

    /** Every button in the pane is large enough for a finger, also with large letters, and can be reached. */
    @Test
    fun withLargeLettersEverythingIsReachableAndLargeEnough() {
        RuntimeEnvironment.setQualifiers("w360dp-h640dp-xhdpi")
        RuntimeEnvironment.setFontScale(2f)
        stored(words("Ich habe eine Hose gekauft", unsure = setOf("Hose")), words("Ich habe eine Dose gekauft", unsure = setOf("Dose")))
        inApp { activity ->
            awaitUi { exists("1 Unterschied") }
            scrollTo(engine.shown.substringBefore(' '))
            tap("Dose")
            val paneTop = compose.onNodeWithContentDescription("Stelle schließen").fetchSemanticsNode().boundsInRoot.top
            assertTrue("The word is still visible above the pane", boxOf("Dose").bottom <= paneTop)
            var minimum = 0f
            activity.onActivity { minimum = 48 * it.resources.displayMetrics.density }
            fun assertLarge(node: SemanticsNodeInteraction, name: String) {
                node.performScrollTo().assertIsDisplayed()
                val size = node.fetchSemanticsNode().size
                assertTrue("$name is $size", size.height >= minimum - 1 && size.width >= minimum - 1)
            }
            listOf("„Hose“ übernehmen", "Selbst tippen", "Stimmt so", "Entfernen").forEach { assertLarge(compose.onNodeWithText(it), it) }
            listOf("Noch einmal abspielen", "Stelle schließen", "Ein Wort davor dazunehmen", "Das erste Wort weglassen", "Das letzte Wort weglassen", "Ein Wort danach dazunehmen").forEach {
                awaitUi { compose.onAllNodes(hasContentDescription(it)).fetchSemanticsNodes().isNotEmpty() }
                assertLarge(compose.onNodeWithContentDescription(it), it)
            }
            compose.onNodeWithText("Selbst tippen").performScrollTo().press()
            awaitStill()
            listOf("Abbrechen", "Übernehmen").forEach { assertLarge(compose.onNodeWithText(it), it) }
        }
    }

    /** Sideways, the keyboard leaves about half of a low screen. Field and buttons fit in there, and so does the place itself. */
    @Test
    fun heldSidewaysTheWholePaneFitsAboveTheKeyboard() {
        RuntimeEnvironment.setQualifiers("w891dp-h411dp-land-xhdpi")
        stored(words("Ich habe eine Hose gekauft"))
        inApp { activity ->
            awaitText("Transkript")
            scrollTo("Ich")
            tap("Hose")
            compose.onNodeWithText("Selbst tippen").performScrollTo().press()
            keyboard(activity, 200 * 2)
            val edge = compose.onRoot().fetchSemanticsNode().size.height - 200 * 2
            awaitUi { field.fetchSemanticsNode().boundsInRoot.bottom <= edge }
            awaitStill()
            listOf("Übernehmen", "Abbrechen").forEach {
                val node = compose.onNodeWithText(it).assertIsDisplayed().fetchSemanticsNode()
                assertEquals("$it is cut off", node.size.height.toFloat(), node.boundsInRoot.height, 1f)
                assertTrue(node.boundsInRoot.bottom <= edge)
            }
            val around = compose.onAllNodesWithText("Ich habe eine Hose gekauft").fetchSemanticsNodes().last()
            assertEquals("The words around the place are cut off", around.size.height.toFloat(), around.boundsInRoot.height, 1f)
        }
    }

    @Test
    fun aSelectionWithAGapInItSaysSo() {
        stored(words("Wir bringen") + words("mit").map { it.copy(startMs = 9_000, endMs = 9_300) }, gaps = listOf(SpeechGap(800, 8_900)))
        inApp {
            awaitText("Transkript")
            compose.onNodeWithText("0:00–0:09 nicht verstanden · anhören").performScrollTo().press()
            compose.onNodeWithContentDescription("Ein Wort danach dazunehmen").press()
            compose.onNodeWithText("„mit“ und die Stelle ohne Text").assertIsDisplayed()
            compose.onNodeWithText("Selbst tippen").press()
            compose.onNodeWithText("Wir bringen \u00A0?\u00A0 mit").assertIsDisplayed()
            field.performTextReplacement("den Kuchen mit")
            compose.onNodeWithText("Übernehmen").press()
            awaitUi { engine.shown == "Wir bringen den Kuchen mit" }
            assertEquals(emptyList<SpeechGap>(), (state as TldhUiState.Result).transcription.gaps)
        }
    }

    /** A word in the middle of a text is nothing a screen reader can point at, but a sentence is. */
    @Test
    fun aScreenReaderOpensSentenceBySentence() {
        shadowOf(app.getSystemService(AccessibilityManager::class.java)).setTouchExplorationEnabled(true)
        stored(words("Hallo Mia. Gruß an Tonas und Ben. Bis dann."))
        inApp {
            awaitText("Antippen spielt einen Satz ab. Dann kannst du ihn berichtigen.")
            val sentence = compose.onNode(hasText("Gruß an Tonas und Ben.") and hasClickAction())
            assertEquals("Anhören und berichtigen", sentence.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
            sentence.performSemanticsAction(SemanticsActions.OnClick)
            awaitStill()
            compose.onNodeWithText("„Gruß an Tonas und Ben“").assertExists()
            compose.onNodeWithContentDescription("Das erste Wort weglassen").press()
            compose.onNodeWithText("„an Tonas und Ben“").assertExists()
            compose.onNodeWithText("Selbst tippen").press()
            field.performTextReplacement("an Jonas und Ben.")
            compose.onNodeWithText("Übernehmen").press()
            awaitUi { engine.shown == "Hallo Mia. Gruß an Jonas und Ben. Bis dann." }
            awaitStill()
            val corrected = compose.onNode(hasText("Gruß an Jonas und Ben.") and hasClickAction()).fetchSemanticsNode()
            assertEquals("Enthält eine Korrektur von dir", corrected.config[SemanticsProperties.StateDescription])
        }
    }

    @Test
    fun withoutTheAudioCopyWordsCanStillBeCorrected() {
        val job = storedJob(JobStatus.DONE, attempts = 1, modelId = TinyAsrGerman.id, withAudio = false)
        JobStore(jobs).write(job.copy(words = words("Gruß an Tonas"), transcript = "Gruß an Tonas"))
        inApp {
            awaitUi { exists("Antippen berichtigt ein Wort.") }
            scrollTo(engine.shown.substringBefore(' '))
            tap("Tonas")
            compose.onNodeWithText("„Tonas“").assertIsDisplayed()
            compose.onNodeWithContentDescription("Noch einmal abspielen").assertDoesNotExist()
            compose.onNodeWithText("Selbst tippen").press()
            field.performTextReplacement("Jonas")
            compose.onNodeWithText("Übernehmen").press()
            awaitUi { engine.shown == "Gruß an Jonas" }
        }
    }
}
