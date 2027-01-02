package dev.bitsbots.tldh.ui

import android.content.ClipboardManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.os.PowerManager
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
import dev.bitsbots.tldh.job.JobStore
import dev.bitsbots.tldh.transcription.CohereNano
import dev.bitsbots.tldh.transcription.SpeechGap
import dev.bitsbots.tldh.transcription.TestOutcome
import dev.bitsbots.tldh.transcription.TestResult
import dev.bitsbots.tldh.transcription.TestResults
import dev.bitsbots.tldh.transcription.TinyAsrGerman
import dev.bitsbots.tldh.transcription.TranscriptWord
import dev.bitsbots.tldh.transcription.WhisperModelCatalog
import org.junit.Assert.assertArrayEquals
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
import org.robolectric.shadows.ShadowAudioTrack
import java.io.ByteArrayOutputStream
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
    fun aRecognitionThatFailsCanBeReplacedByAnotherOne() {
        installModel(TinyAsrGerman)
        engine.activateModel(TinyAsrGerman)
        killProcess()
        quickOutput(QUICK_WORDS)
        storedJob(JobStatus.READY)
        inApp { activity ->
            awaitText("Erkennung abgebrochen")
            listOf("Erneut versuchen", "Andere Erkennung wählen", "Verwerfen").forEach { compose.onNodeWithText(it).assertIsDisplayed() }
            compose.onNodeWithText("Andere Erkennung wählen").performClick()
            awaitText("Verwenden und loslegen")
            compose.onNode(hasText("Ausgewogen") and isSelected()).assertExists()
            compose.onNodeWithText("Genau").assertExists()
            compose.onNodeWithText("Schnell").assertDoesNotExist()

            // Back leads to the question and deletes nothing.
            activity.back()
            awaitText("Erneut versuchen")
            compose.onNodeWithText("Andere Erkennung wählen").performClick()
            awaitText("Verwenden und loslegen")
            compose.onNodeWithContentDescription("Schließen").performClick()
            awaitText("Erneut versuchen")
            assertEquals(JobStatus.TRANSCRIBING, onDisk().status)

            compose.onNodeWithText("Andere Erkennung wählen").performClick()
            awaitText("Verwenden und loslegen")
            compose.onNodeWithText("Verwenden und loslegen").performClick()
            awaitUi { (state as? TldhUiState.Result)?.transcription?.transcript == "Hallo Welt" }
        }
    }

    @Test
    fun damagedFilesAreNamedAndOfferedForANewDownload() {
        installModel(TinyAsrGerman)
        engine.activateModel(TinyAsrGerman)
        killProcess()
        damageModel(TinyAsrGerman)
        quickOutput(QUICK_DONE)
        storedJob(JobStatus.READY)
        inApp {
            awaitText("Erkennung beschädigt")
            compose.onNodeWithText("Neu laden · 34 MB").assertIsDisplayed()
            compose.onNodeWithText("Andere Erkennung wählen").assertIsDisplayed()
            compose.onNodeWithText("Erneut versuchen").assertDoesNotExist()
        }
    }

    @Test
    fun theSettingsShowAHalfLoadedModelAndDeleteIt() {
        installModel(TinyAsrGerman)
        assertTrue(modelFile(TinyAsrGerman, TinyAsrGerman.voiceActivity).delete())
        inApp {
            awaitText("So geht's")
            compose.onNodeWithContentDescription("Einstellungen").performClick()
            awaitText("Ungenutzte löschen")
            compose.onNodeWithText("Nicht vollständig geladen · 37 MB belegt", substring = true).assertExists()
            compose.onNodeWithText("97 MB").assertExists()
            compose.onNodeWithText("Ungenutzte löschen").performScrollTo().performClick()
            compose.onNodeWithText("„Schnell“ (nicht vollständig geladen) wird gelöscht, das macht 37 MB frei. „Ausgewogen“ bleibt.").assertIsDisplayed()
            compose.onNodeWithText("Löschen").performClick()
            awaitText("Modell löschen")
            compose.onNodeWithText("Nicht geladen · 34 MB Download", substring = true).assertExists()
        }
    }

    @Test
    fun aVoiceNoteThatWaitsForMemoryOffersAllWaysOn() {
        phone(ramGb = 3.6, freeMb = 1_000)
        storedJob(JobStatus.READY)
        inApp {
            awaitText("Gerade ist wenig Arbeitsspeicher frei")
            listOf("„Schnell“ laden · 34 MB", "Erneut versuchen", "Trotzdem versuchen", "Verwerfen").forEach { compose.onNodeWithText(it).assertIsDisplayed() }
            compose.onNodeWithText("Technischer Grund", substring = true).assertDoesNotExist()
            compose.onNodeWithText("Trotzdem versuchen").performClick()
            awaitUi { state is TldhUiState.Result }
            engine.endSession(null)

            // That was the answer for the next ones, too, until it is taken back.
            openSettings()
            compose.onNodeWithText("„Ausgewogen“ startet auch bei wenig Arbeitsspeicher").assertExists()
            compose.onNodeWithText("Wieder fragen").performScrollTo().performClick()
            compose.onNodeWithText("„Ausgewogen“ startet auch bei wenig Arbeitsspeicher").assertDoesNotExist()
            awaitText("Für „Ausgewogen“ ist gerade zu wenig Arbeitsspeicher frei.")
        }
    }

    @Test
    fun withTheQuickRecognitionThereALittleMemoryIsEnough() {
        installModel(TinyAsrGerman)
        engine.activateModel(WhisperModelCatalog.base)
        phone(ramGb = 3.6, freeMb = 1_000)
        killProcess()
        storedJob(JobStatus.READY)
        inApp {
            awaitText("Mit „Schnell“ weitermachen")
            compose.onNodeWithText("Mit „Schnell“ weitermachen").performClick()
            awaitUi { (state as? TldhUiState.Result)?.transcription?.engine == "TinyASR" }
        }
    }

    @Test
    fun aHotPhoneIsNamedAndTheRunCanBeCancelled() {
        phone(heat = PowerManager.THERMAL_STATUS_SEVERE)
        storedJob(JobStatus.READY)
        inApp {
            awaitText("Dein Handy ist zu warm")
            compose.onNodeWithText("Die Erkennung startet von selbst, sobald es abgekühlt ist.").assertIsDisplayed()
            compose.onNodeWithText("wartet").assertExists()
            compose.onNodeWithText("Abbrechen").performClick()
            awaitUi { files().isEmpty() }
            assertEquals(TldhUiState.Idle, state)
        }
    }

    private fun openSettings() {
        awaitText("So geht's")
        compose.onNodeWithContentDescription("Einstellungen").performClick()
        awaitText("Dein Handy")
    }

    @Test
    fun theSettingsShowThePhoneAndItsSpeed() {
        TestResults(app.getSharedPreferences("tldh_settings", 0)).put(WhisperModelCatalog.base, TestResult(TestOutcome.PASSED, 14_900))
        inApp {
            openSettings()
            compose.onNodeWithText("Ausstattung: Voll").assertExists()
            compose.onNodeWithText("8 GB Arbeitsspeicher. Genug für alle Erkennungen von tl;dh.").assertExists()
            compose.onNodeWithText("Tempo mit „Ausgewogen“").assertExists()
            compose.onNodeWithText("Dieses Handy braucht für 1 Minute Audio etwa 15 Sekunden.").assertExists()
            compose.onNodeWithText("gerade", substring = true).assertDoesNotExist()
        }
    }

    @Test
    fun theSettingsOfASmallPhoneSayWhatIsInTheWayAndMeasureOnRequest() {
        installModel(TinyAsrGerman)
        engine.activateModel(TinyAsrGerman)
        phone(ramGb = 2.7, freeMb = 900)
        killProcess()
        inApp {
            openSettings()
            compose.onNodeWithText("Ausstattung: Basis").assertExists()
            compose.onNodeWithText("3 GB Arbeitsspeicher. „Schnell“ passt am besten", substring = true).assertExists()
            compose.onNodeWithText("Für „Ausgewogen“ ist gerade zu wenig Arbeitsspeicher frei.").assertExists()
            compose.onNodeWithText("Noch nicht gemessen.").assertExists()
            selfTestOutput(QUICK_WORDS, QUICK_DONE)
            compose.onNodeWithText("Messen").performScrollTo().performClick()
            awaitText("„Schnell“ hat auf diesem Handy einen einfachen Testsatz nicht verstanden.")
            compose.onNodeWithText("Test nicht bestanden · 39 MB", substring = true).assertExists()
        }
    }

    @Test
    fun theStartScreenLeadsFromAFailedTestToTheOtherRecognitions() {
        installModel(TinyAsrGerman)
        TestResults(app.getSharedPreferences("tldh_settings", 0)).put(TinyAsrGerman, TestResult(TestOutcome.CRASHED))
        engine.activateModel(TinyAsrGerman)
        inApp {
            awaitText("„Schnell“ ist auf diesem Handy bei einem einfachen Testsatz abgebrochen.")
            compose.onNodeWithText("Schnell · Test nicht bestanden").assertExists()
            // Scrolled to, it can lie behind the button at the bottom; a user would scroll on.
            compose.onNodeWithText("„Schnell“ ist auf diesem Handy bei einem einfachen Testsatz abgebrochen.").performSemanticsAction(SemanticsActions.OnClick)
            awaitText("Dein Handy")
            compose.onNode(hasText("Ausgewogen") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
            awaitUi { engine.models.value.active == WhisperModelCatalog.base }
        }
    }

    @Test
    fun aFailedTestOfARecognitionThatIsNotInUseIsNoWarningOnTheStartScreen() {
        installModel(TinyAsrGerman)
        engine.activateModel(WhisperModelCatalog.base)
        killProcess()
        TestResults(app.getSharedPreferences("tldh_settings", 0)).put(TinyAsrGerman, TestResult(TestOutcome.CRASHED))
        inApp {
            awaitText("Ausgewogen · bereit")
            compose.onNodeWithText("Testsatz", substring = true).assertDoesNotExist()
            openSettings()
            compose.onNodeWithText("Test nicht bestanden", substring = true).assertExists()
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
            listOf("Silero VAD ·" to "Copyright (c) 2020-present Silero Team", "transcribe.cpp und ggml ·" to "Copyright (c) 2026 The transcribe.cpp authors", "TinyASR · Apache" to "Apache License").forEach { (component, text) ->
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

    /** A finished result with words only in some of the twelve seconds; every place of the recording sounds different. */
    private fun storedResultWithGaps(vararg gaps: SpeechGap, wordsAt: List<Int>, withAudio: Boolean = true): ByteArray {
        val pcm = ByteArray(12 * 32_000) { (it / 2 * 31 shr (it % 2 * 8)).toByte() }
        val words = wordsAt.map { TranscriptWord(wordAt(it), it * 1_000L, it * 1_000L + 900, 0.95f) }
        val job = storedJob(JobStatus.DONE, attempts = 1, pcm = pcm, withAudio = withAudio)
        JobStore(jobs).write(job.copy(words = words, transcript = words.joinToString(" ") { it.text }, gaps = gaps.toList()))
        return pcm
    }

    /** Without digits, or they would show up as numbers to check. */
    private fun wordAt(second: Int) = "Wort${'A' + second}"

    private fun top(text: String) = compose.onNodeWithText(text).fetchSemanticsNode().positionInRoot.y

    @Test
    fun missingSpeechStandsInItsPlaceAndPlaysExactlyThatPart() {
        val pcm = storedResultWithGaps(SpeechGap(3_000, 9_000), wordsAt = listOf(0, 1, 2, 9, 10, 11))
        val heard = ByteArrayOutputStream()
        val listener = ShadowAudioTrack.OnAudioDataWrittenListener { _, bytes, _ -> heard.write(bytes) }
        ShadowAudioTrack.addAudioDataListener(listener)
        try {
            inApp {
                awaitText("Nicht alles verstanden: Etwa 6 s fehlen. Die Zusammenfassung kann unvollständig sein.")
                assertTrue(top("Nicht alles verstanden: Etwa 6 s fehlen. Die Zusammenfassung kann unvollständig sein.") < top("Kurz gesagt"))
                compose.onNodeWithText("1 Stelle prüfen").assertExists()
                compose.onNodeWithText("Hier wird gesprochen, aber der Text fehlt.").assertExists()
                compose.onNodeWithText("Nicht verstanden").assertExists()
                compose.onNodeWithText("Nichts Kritisches unsicher erkannt").assertDoesNotExist()

                val row = "0:03–0:09 nicht verstanden · anhören"
                assertTrue(top("WortA WortB WortC") < top(row) && top(row) < top("WortJ WortK WortL"))
                compose.onNodeWithText(row).performScrollTo().performClick()
                awaitText("0:03–0:09 nicht verstanden · stoppen")
                assertArrayEquals(pcm.copyOfRange(3 * 32_000, 9 * 32_000), heard.toByteArray())
                compose.onNodeWithText("0:03–0:09 nicht verstanden · stoppen").performClick()
                awaitText(row)

                heard.reset()
                compose.onNode(playButtons).performScrollTo().performClick()
                awaitUi { heard.size() > 0 }
                assertArrayEquals(pcm.copyOfRange(3 * 32_000, 9 * 32_000), heard.toByteArray())
            }
        } finally {
            ShadowAudioTrack.removeAudioDataListener(listener)
        }
    }

    @Test
    fun missingSpeechAtTheStartAndAtTheEndIsShownThereAndCopiedToo() {
        storedResultWithGaps(SpeechGap(0, 2_000), SpeechGap(10_000, 12_000), wordsAt = (2..9).toList())
        inApp { activity ->
            awaitText("2 Stellen prüfen")
            val words = (2..9).joinToString(" ") { wordAt(it) }
            val transcript = compose.onAllNodesWithText(words).fetchSemanticsNodes().maxOf { it.positionInRoot.y }
            assertTrue(top("0:00–0:02 nicht verstanden · anhören") < transcript)
            assertTrue(top("0:10–0:12 nicht verstanden · anhören") > transcript)

            compose.onNodeWithContentDescription("Alles kopieren").performClick()
            var copied = ""
            activity.onActivity { copied = it.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString() }
            assertTrue(copied, copied.contains("Nicht verstanden\n- 0:00–0:02\n- 0:10–0:12\n"))
            assertTrue(copied, copied.contains("Transkript\n[0:00–0:02 nicht verstanden] $words [0:10–0:12 nicht verstanden]\n"))
        }
    }

    @Test
    fun aShortGapInALongNoteIsListedButNotAnnouncedFirst() {
        val job = storedJob(JobStatus.DONE, attempts = 1)
        JobStore(jobs).write(job.copy(gaps = listOf(SpeechGap(1_500, 3_200)), pcmBytes = 300L * 32_000))
        inApp {
            // "nicht" is unsure in this result.
            awaitText("2 Stellen prüfen")
            compose.onNodeWithText("Hier fehlt Text, oder ein wichtiges Wort ist unsicher erkannt.").assertExists()
            compose.onAllNodes(hasText("Nicht alles verstanden", substring = true)).assertCountEquals(0)
        }
    }

    private val possibleGap = hasContentDescription("Hier könnte etwas fehlen", substring = true)

    /** In the line, and nowhere else: not first, not among the places to check, not in what is copied. */
    @Test
    fun whereSomethingMayBeMissingThereIsASmallMarkThatPlaysIt() {
        val pcm = storedResultWithGaps(wordsAt = (0..11).toList())
        JobStore(jobs).write(onDisk().copy(possibleGaps = listOf(SpeechGap(3_900, 5_000), SpeechGap(11_900, 12_000))))
        val heard = ByteArrayOutputStream()
        val listener = ShadowAudioTrack.OnAudioDataWrittenListener { _, bytes, _ -> heard.write(bytes) }
        ShadowAudioTrack.addAudioDataListener(listener)
        try {
            inApp { activity ->
                awaitText("Nichts Kritisches unsicher erkannt")
                compose.onAllNodes(hasText("nicht verstanden", substring = true, ignoreCase = true)).assertCountEquals(0)
                compose.onNodeWithText("…? hier könnte etwas fehlen").assertExists()
                compose.onAllNodes(possibleGap).assertCountEquals(2)
                val mark = compose.onNode(hasContentDescription("Hier könnte etwas fehlen, bei 0:03") and hasClickAction())
                // A screen reader meets it in the flow of the text, too.
                compose.onNodeWithText("WortA WortB WortC WortD [hier könnte etwas fehlen] WortE", substring = true).assertExists()
                mark.performScrollTo().performClick()
                awaitUi { heard.size() > 0 }
                val context = 600 * 32
                assertArrayEquals(pcm.copyOfRange(3_900 * 32 - context, 5_000 * 32 + context), heard.toByteArray())

                compose.onNodeWithContentDescription("Alles kopieren").performClick()
                var copied = ""
                activity.onActivity { copied = it.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString() }
                assertFalse(copied, copied.contains("fehlen") || copied.contains("…?"))
                assertTrue(copied, copied.contains((0..11).joinToString(" ") { wordAt(it) }))
            }
        } finally {
            ShadowAudioTrack.removeAudioDataListener(listener)
        }
    }

    @Test
    fun aPossibleGapDoesNotSplitTheSentence() {
        val words = listOf("Ich", "komme", "am", "Samstag", "um", "acht.").mapIndexed { i, text -> TranscriptWord(text, i * 2_000L, i * 2_000L + 900, 0.95f) }
        val job = storedJob(JobStatus.DONE, attempts = 1, pcm = ByteArray(12 * 32_000))
        JobStore(jobs).write(job.copy(words = words, transcript = words.joinToString(" ") { it.text }, possibleGaps = listOf(SpeechGap(2_950, 3_950))))
        inApp {
            awaitText("Kurz gesagt")
            compose.onNodeWithText("Ich komme am Samstag um acht.").assertExists()
            compose.onNodeWithText("am Samstag um acht").assertExists()
        }
    }

    @Test
    fun withoutTheAudioCopyAPossibleGapIsNamedButCannotBePlayed() {
        storedResultWithGaps(wordsAt = (0..11).toList(), withAudio = false)
        JobStore(jobs).write(onDisk().copy(possibleGaps = listOf(SpeechGap(3_900, 5_000))))
        inApp {
            awaitText("…? hier könnte etwas fehlen")
            compose.onNode(possibleGap).assertExists()
            compose.onNode(possibleGap and hasClickAction()).assertDoesNotExist()
        }
    }

    @Test
    fun onlyTheTextOfQuickSaysThatWordsCanBeMissing() {
        val hint = "Bei „Schnell“ können einzelne Wörter fehlen."
        storedJob(JobStatus.DONE, attempts = 1, modelId = TinyAsrGerman.id)
        inApp {
            awaitText(hint)
            engine.endSession(null)
            awaitUi { files().isEmpty() }
        }
        killProcess()
        storedJob(JobStatus.DONE, attempts = 1, modelId = CohereNano.id)
        inApp {
            awaitText("Transkript")
            compose.onNodeWithText(hint).assertDoesNotExist()
        }
    }

    // --- "Genau" ---

    @Test
    fun theSettingsOfferAccurateOnALargePhoneAndAskBeforeUsingMobileData() {
        network(wifi = false)
        inApp {
            openSettings()
            compose.onNodeWithText("Nicht geladen · 335 MB Download", substring = true).assertExists()
            compose.onNodeWithText("gibt es nur für Handys", substring = true).assertDoesNotExist()
            compose.onNode(hasText("Genau") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
            awaitText("Ohne WLAN laden?")
            compose.onNodeWithText(
                "„Genau“ lädt 335 MB. Dein Handy nutzt mobile Daten oder einen Hotspot, das kann dein Datenvolumen verbrauchen."
            ).assertIsDisplayed()
            assertNull(engine.models.value.download)
            compose.onNodeWithText("Nicht jetzt").performClick()
            compose.onNodeWithText("Ohne WLAN laden?").assertDoesNotExist()
            assertNull(engine.models.value.download)

            compose.onNode(hasText("Genau") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
            awaitText("Trotzdem laden")
            // Without this it would really be loaded.
            installModel(CohereNano)
            compose.onNodeWithText("Trotzdem laden").performClick()
            awaitUi { engine.models.value.active == CohereNano && !engine.models.value.busy }
            compose.onNodeWithText("Aktiv · 335 MB", substring = true).assertExists()
        }
    }

    @Test
    fun theSettingsOfASmallPhoneSayWhyAccurateIsMissing() {
        phone(ramGb = 3.6, freeMb = 3_000)
        killProcess()
        inApp {
            openSettings()
            compose.onNodeWithText("„Genau“ gibt es nur für Handys mit mindestens 6 GB Arbeitsspeicher.").assertExists()
            compose.onNode(hasText("Genau") and hasClickAction()).assertDoesNotExist()
        }
    }

    @Test
    fun inPowerSavingModeAccurateOffersAllWaysOn() {
        installModel(CohereNano)
        engine.activateModel(CohereNano)
        phone(powerSave = true)
        killProcess()
        storedJob(JobStatus.READY)
        inApp {
            awaitText("Energiesparmodus ist an")
            listOf("Erneut versuchen", "Trotzdem versuchen", "Andere Erkennung wählen", "Verwerfen").forEach { compose.onNodeWithText(it).assertIsDisplayed() }
            compose.onNodeWithText("Trotzdem versuchen").performClick()
            awaitUi { state is TldhUiState.Result }
        }
    }

    @Test
    fun withoutTheAudioCopyAGapIsNamedButCannotBePlayed() {
        storedResultWithGaps(SpeechGap(3_000, 9_000), wordsAt = listOf(0, 1, 2, 9, 10, 11), withAudio = false)
        inApp {
            awaitText("0:03–0:09 nicht verstanden")
            compose.onNode(hasText("0:03–0:09 nicht verstanden") and hasClickAction()).assertDoesNotExist()
            compose.onAllNodes(playButtons).assertCountEquals(0)
        }
    }

    @Test
    fun aResultWithoutMissingSpeechSaysNothingAboutIt() {
        storedResultWithGaps(wordsAt = (0..11).toList())
        inApp {
            awaitText("Nichts Kritisches unsicher erkannt")
            compose.onAllNodes(hasText("nicht verstanden", substring = true, ignoreCase = true)).assertCountEquals(0)
            compose.onNodeWithText("Alle Wörter wurden sicher erkannt.").assertExists()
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
