package dev.bitsbots.tldh.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.bitsbots.tldh.analysis.CorrectedText
import dev.bitsbots.tldh.analysis.ReplyTone
import dev.bitsbots.tldh.audio.AudioFormat
import dev.bitsbots.tldh.audio.AudioMetadata
import dev.bitsbots.tldh.audio.AudioValidation
import dev.bitsbots.tldh.summarization.RuleBasedSummaryEngine
import dev.bitsbots.tldh.transcription.TranscriptWord
import dev.bitsbots.tldh.transcription.TranscriptionOutcome
import dev.bitsbots.tldh.transcription.TranscriptionStatus
import dev.bitsbots.tldh.ui.screens.CheckActions
import dev.bitsbots.tldh.ui.screens.ResultScreen
import dev.bitsbots.tldh.ui.theme.TldhTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Opening, typing and taking back on a real screen with real touches and the phone's own keyboard. */
@RunWith(AndroidJUnit4::class)
class PlacePaneTest {
    @get:Rule
    val compose = createComposeRule()

    private val words = "Gruß an Tonas und Mia".split(" ").mapIndexed { i, word -> TranscriptWord(word, i * 400L, i * 400L + 300, if (word == "Tonas") 0.5f else 0.95f) }

    private fun result(text: CorrectedText): TldhUiState.Result {
        val outcome = TranscriptionOutcome(
            status = TranscriptionStatus.COMPLETED,
            transcript = text.words.joinToString(" ") { it.text },
            message = "Lokal transkribiert.",
            words = text.words
        )
        val metadata = AudioMetadata(
            uriString = "",
            displayName = "PTT-20270101-WA0001.opus",
            mimeType = "audio/ogg",
            sizeBytes = 9_000L,
            durationMs = 2_000L,
            format = AudioFormat.OGG_OPUS,
            headerBytes = ByteArray(0),
            extension = "opus",
            headerProbeBytes = 0,
            validation = AudioValidation(accepted = true, rejectReasons = emptyList(), warnings = emptyList())
        )
        return TldhUiState.Result(RuleBasedSummaryEngine().summarize(metadata, outcome, receivedAtMs = 0), outcome, "Sprachnachricht", "WhatsApp", text = text)
    }

    private val fake = FakeCorrections(result(CorrectedText.of(words)), ::result)

    private fun show(restoration: StateRestorationTester? = null) {
        val content: @Composable () -> Unit = {
            TldhTheme {
                ResultScreen(
                    result = fake.result,
                    secondPass = { null },
                    check = CheckActions(onStart = null, onCancel = {}, onShow = {}),
                    drafts = { fake.drafts },
                    change = { fake.change },
                    places = fake.actions,
                    markUncertain = true,
                    tone = ReplyTone.FREUNDLICH,
                    onToneChange = {},
                    onClose = {}
                )
            }
        }
        if (restoration != null) restoration.setContent(content) else compose.setContent(content)
        compose.waitForIdle()
    }

    private fun tap(word: String) {
        val text = fake.result.text.words.joinToString(" ") { it.text }
        val node = compose.onAllNodesWithText(text)[1].performScrollTo()
        val layouts = mutableListOf<TextLayoutResult>()
        compose.runOnIdle { node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(layouts) }
        node.performTouchInput {
            down(layouts.single().getBoundingBox(text.indexOf(word) + 1).center)
            up()
        }
        compose.waitForIdle()
    }

    @Test
    fun aWordIsOpenedTypedOverTakenBackAndReset() {
        show()
        tap("Tonas")
        compose.onNodeWithText("„Tonas“").assertIsDisplayed()
        compose.onNodeWithText("Selbst tippen").performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("Jonas")
        compose.onNodeWithText("Übernehmen").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals("Gruß an Jonas und Mia", fake.result.transcription.transcript)
        compose.onNodeWithText("Rückgängig").performClick()
        compose.waitForIdle()
        assertEquals("Gruß an Tonas und Mia", fake.result.transcription.transcript)
        tap("Tonas")
        compose.onNodeWithText("Stimmt so").performClick()
        compose.waitForIdle()
        tap("Tonas")
        compose.onNodeWithText("Von dir bestätigt.").assertIsDisplayed()
        compose.onNodeWithText("Zurücksetzen").performClick()
        compose.waitForIdle()
        assertEquals(0, fake.result.text.checkedByUser)
    }

    @Test
    fun turningThePhoneKeepsTheFieldAndWhatIsInIt() {
        val restoration = StateRestorationTester(compose)
        show(restoration)
        tap("Tonas")
        compose.onNodeWithContentDescription("Ein Wort davor dazunehmen").performClick()
        compose.onNodeWithText("Selbst tippen").performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("an Jon")
        restoration.emulateSavedInstanceStateRestore()
        compose.onNode(hasSetTextAction()).assertTextContains("an Jon")
        compose.onNodeWithText("Übernehmen").assertIsDisplayed()
    }
}
