package dev.bitsbots.tldh.ui

import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.bitsbots.tldh.analysis.CorrectedText
import dev.bitsbots.tldh.analysis.Correction
import dev.bitsbots.tldh.analysis.ReplyTone
import dev.bitsbots.tldh.analysis.TextComparison
import dev.bitsbots.tldh.analysis.TextPlace
import dev.bitsbots.tldh.analysis.TextVersion
import dev.bitsbots.tldh.audio.AudioFormat
import dev.bitsbots.tldh.audio.AudioMetadata
import dev.bitsbots.tldh.audio.AudioValidation
import dev.bitsbots.tldh.job.Draft
import dev.bitsbots.tldh.job.Drafts
import dev.bitsbots.tldh.summarization.RuleBasedSummaryEngine
import dev.bitsbots.tldh.transcription.SpeechGap
import dev.bitsbots.tldh.transcription.TranscriptWord
import dev.bitsbots.tldh.transcription.TranscriptionOutcome
import dev.bitsbots.tldh.transcription.TranscriptionStatus
import dev.bitsbots.tldh.ui.screens.CheckActions
import dev.bitsbots.tldh.ui.screens.PlaceActions
import dev.bitsbots.tldh.ui.screens.ResultScreen
import dev.bitsbots.tldh.ui.theme.TldhTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** What the engine does when a place is opened and corrected, without storing anything. Only for tests. */
internal class FakeCorrections(private val first: TldhUiState.Result, private val resultOf: (CorrectedText) -> TldhUiState.Result) {
    var result by mutableStateOf(first)
    var drafts by mutableStateOf(Drafts())
    var change by mutableStateOf<TextChange?>(null)
    private var corrections = emptyList<Correction>()

    private fun set(to: List<Correction>) {
        change = TextChange("Geändert", corrections)
        corrections = to
        drafts = Drafts()
        result = resultOf(CorrectedText.of(first.text.recognized, first.transcription.gaps, first.transcription.possibleGaps, to))
    }

    private fun atPlace(action: (TextPlace) -> List<Correction>) = set(action(drafts.quick!!.place))

    val actions = PlaceActions(
        onOpen = { place -> drafts = Drafts(quick = place?.let { Draft(it) }) },
        onType = { typed -> drafts = Drafts(quick = drafts.quick!!.copy(typed = typed)) },
        onCorrect = { said -> atPlace { result.text.correct(corrections, it, said) } },
        onConfirm = { atPlace { result.text.confirm(corrections, it) } },
        onReset = { atPlace { place -> corrections - result.text.unitsIn(place).mapNotNull { it.correction }.toSet() } },
        onAnswer = { _, _ -> },
        onUndo = { change?.let { set(it.before) } },
        onForgetChange = { change = null },
        otherAt = { null }
    )
}

/**
 * The result screen with a long voice note (about 5 minutes, 900 words, many uncertain words)
 * must render and react quickly; Android shows "app isn't responding" after 5 s.
 */
@RunWith(AndroidJUnit4::class)
class ResultScreenStressTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun longTranscriptWithManyUncertainWordsStaysResponsive() = assertResponsive(longResult(words = 900), secondPass = null)

    /** Fifteen minutes in the accurate text, with a difference every ten words, while nothing else is going on. */
    @Test
    fun longCheckedTranscriptStaysResponsive() {
        val result = longResult(words = 2_000, version = TextVersion.ACCURATE)
        val words = result.transcription.words
        val quick = words.mapIndexedNotNull { i, word -> if (i % 30 == 9) null else if (i % 10 == 9) word.copy(text = "anders") else word }
        val comparison = TextComparison.of(quick, words)
        assertTrue(comparison.differences.size > 150)
        val checked = CheckedText(comparison, quick, comparison.critical(quick, words, emptyList()))
        assertResponsive(result.copy(checked = checked), SecondPass.Done(comparison.differences.size, checked.critical.size))
    }

    /** Opening a word, typing and correcting it in a text of fifteen minutes in which a lot is corrected already. */
    @Test
    fun correctingInALongTranscriptStaysResponsive() {
        val first = longResult(words = 2_100)
        val corrected = { text: CorrectedText -> resultOf(first.transcription.copy(words = text.words, transcript = text.words.joinToString(" ") { it.text }, gaps = text.gaps, possibleGaps = text.possibleGaps), text) }
        val fake = FakeCorrections(first, corrected)
        (0 until 2_100 step 10).forEach { word ->
            fake.actions.onOpen(fake.result.text.unitOf(word).place)
            fake.actions.onCorrect("berichtigt$word")
        }
        compose.setContent {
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
        compose.onNodeWithText("Ganz anzeigen").performScrollTo().performClick()
        compose.waitForIdle()
        val open = timed("open a word") {
            compose.runOnIdle { fake.actions.onOpen(fake.result.text.unitOf(31).place) }
            compose.waitForIdle()
            compose.onRoot().captureToImage()
        }
        compose.onNodeWithText("Selbst tippen").performClick()
        compose.waitForIdle()
        val typing = timed("type 20 letters") {
            repeat(20) { compose.onNode(hasSetTextAction()).performTextInput("a") }
            compose.waitForIdle()
        }
        val correct = timed("correct it") {
            compose.onNodeWithText("Übernehmen").performClick()
            compose.waitForIdle()
            compose.onRoot().captureToImage()
        }
        assertTrue("opening a word took $open ms", open < LIMIT_MS)
        // Would every letter lay out the transcript again, this would take many times as long.
        assertTrue("20 letters took $typing ms", typing < LIMIT_MS)
        assertTrue("correcting took $correct ms", correct < LIMIT_MS)
    }

    private fun assertResponsive(result: TldhUiState.Result, secondPass: SecondPass?) {
        var generation by mutableIntStateOf(0)
        val cold = timed("first frame (cold, includes Compose start-up)") {
            compose.setContent {
                TldhTheme {
                    key(generation) {
                        ResultScreen(
                            result = result,
                            secondPass = { secondPass },
                            check = CheckActions(onStart = null, onCancel = {}, onShow = {}),
                            drafts = { Drafts() },
                            change = { null },
                            places = FakeCorrections(result) { result }.actions,
                            markUncertain = true,
                            tone = ReplyTone.FREUNDLICH,
                            onToneChange = {},
                            onClose = {}
                        )
                    }
                }
            }
            compose.waitForIdle()
            compose.onRoot().captureToImage()
        }
        // What the user sees when a result arrives: a fresh result screen in a warm app.
        val shown = timed("first frame (warm)") {
            compose.runOnIdle { generation++ }
            compose.waitForIdle()
            compose.onRoot().captureToImage()
        }
        val expand = timed("expand transcript") {
            compose.onNodeWithText("Ganz anzeigen").performScrollTo().performClick()
            compose.waitForIdle()
            compose.onRoot().captureToImage()
        }
        val scroll = timed("scroll 6x") {
            repeat(6) {
                compose.onRoot().performTouchInput { swipeUp() }
                compose.waitForIdle()
                compose.onRoot().captureToImage()
            }
        }
        assertTrue("cold first frame took $cold ms", cold < 2 * LIMIT_MS)
        assertTrue("first frame took $shown ms", shown < LIMIT_MS)
        assertTrue("expanding the transcript took $expand ms", expand < LIMIT_MS)
        assertTrue("six scroll steps took $scroll ms", scroll < 2 * LIMIT_MS)
    }

    private fun timed(label: String, block: () -> Unit): Long {
        val start = SystemClock.uptimeMillis()
        block()
        val ms = SystemClock.uptimeMillis() - start
        Log.i(TAG, "$label: $ms ms")
        return ms
    }

    private fun longResult(words: Int, version: TextVersion = TextVersion.QUICK): TldhUiState.Result {
        val vocabulary = listOf(
            "Hey", "ich", "wollte", "nur", "kurz", "fragen", "wegen", "Samstag", "hast", "du", "um", "17", "Uhr",
            "Zeit", "wir", "würden", "bei", "mir", "grillen", "kannst", "bitte", "die", "Getränke", "mitbringen",
            "so", "für", "20", "Euro", "ich", "komme", "morgen", "nicht", "zum", "Training", "sag", "das", "Jonas"
        )
        val transcriptWords = (0 until words).map { i ->
            val base = vocabulary[i % vocabulary.size]
            val text = if (i % 14 == 13) "$base." else if (i % 23 == 22) "$base?" else base
            val probability = when (i % 5) {
                0 -> 0.32f
                1 -> 0.58f
                else -> 0.93f
            }
            TranscriptWord(text = text, startMs = i * 320L, endMs = i * 320L + 260L, probability = probability)
        }
        val transcript = transcriptWords.joinToString(" ") { it.text }
        val outcome = TranscriptionOutcome(
            status = TranscriptionStatus.COMPLETED,
            transcript = transcript,
            message = "Lokal transkribiert.",
            elapsedMs = 61_000L,
            modelName = "Whisper small",
            words = transcriptWords,
            // Every 45 words, a row of its own.
            gaps = transcriptWords.chunked(45) { SpeechGap(it.last().startMs!! + 10, it.last().endMs!!) },
            // And a small mark in the line every ten, far more than in any real note.
            possibleGaps = transcriptWords.chunked(10) { SpeechGap(it.first().startMs!! + 10, it.first().endMs!!) },
            muchMissing = true
        )
        return resultOf(outcome, CorrectedText.of(outcome.words, outcome.gaps, outcome.possibleGaps, version = version))
    }

    private fun resultOf(outcome: TranscriptionOutcome, text: CorrectedText): TldhUiState.Result {
        val metadata = AudioMetadata(
            uriString = "content://test/voice.opus",
            displayName = "PTT-20261031-WA0001.opus",
            mimeType = "audio/ogg",
            sizeBytes = 900_000L,
            durationMs = 285_000L,
            format = AudioFormat.OGG_OPUS,
            headerBytes = ByteArray(0),
            extension = "opus",
            headerProbeBytes = 0,
            validation = AudioValidation(accepted = true, rejectReasons = emptyList(), warnings = emptyList())
        )
        val summary = RuleBasedSummaryEngine().summarize(metadata, outcome, receivedAtMs = System.currentTimeMillis())
        return TldhUiState.Result(summary, outcome, "Sprachnachricht", "WhatsApp · 4:45 min · in 61 s transkribiert", text = text)
    }

    private companion object {
        const val TAG = "TldhStress"
        const val LIMIT_MS = 2_500L
    }
}
