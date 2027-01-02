package dev.bitsbots.tldh.engine

import android.os.Looper
import dev.bitsbots.tldh.analysis.Correction
import dev.bitsbots.tldh.analysis.ReplyTone
import dev.bitsbots.tldh.analysis.TextPlace
import dev.bitsbots.tldh.analysis.TextVersion
import dev.bitsbots.tldh.analysis.WordRange
import dev.bitsbots.tldh.job.CheckRecord
import dev.bitsbots.tldh.job.CheckResult
import dev.bitsbots.tldh.job.CheckStatus
import dev.bitsbots.tldh.job.CheckStop
import dev.bitsbots.tldh.job.JobStatus
import dev.bitsbots.tldh.job.JobStore
import dev.bitsbots.tldh.transcription.CohereNano
import dev.bitsbots.tldh.transcription.SpeechGap
import dev.bitsbots.tldh.transcription.TinyAsrGerman
import dev.bitsbots.tldh.transcription.TranscriptWord
import dev.bitsbots.tldh.transcription.WhisperModelCatalog
import dev.bitsbots.tldh.ui.SecondPass
import dev.bitsbots.tldh.ui.TldhUiState
import dev.bitsbots.tldh.ui.UiText
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.TimeUnit

/** What the user corrects, in the real engine: stored at once, in both texts, and in everything that follows from them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CorrectionTest : EngineTestBase() {
    private val result get() = state as TldhUiState.Result
    private val secondPass get() = engine.secondPass.value
    private val transcript get() = result.transcription.transcript

    @Before
    fun bothAreThere() {
        removeModel()
        installModel(TinyAsrGerman)
        installModel(CohereNano)
        app.getSharedPreferences("tldh_settings", 0).edit().putString("whisper_model_id", TinyAsrGerman.id).commit()
        quickOutput(words("Ich", "komme", "um", "5", "Uhr", "zu", "Tonas."), QUICK_DONE)
        accurateOutput(words("Ich", "komme", "um", "15", "Uhr", "zu", "Tonas."), QUICK_DONE)
        killProcess()
    }

    private fun words(vararg words: String) = """{"type":"words","position":2.0,"words":[""" +
        words.mapIndexed { i, word -> """{"text":"$word","start":${i * 0.3},"end":${i * 0.3 + 0.2},"p":0.95}""" }.joinToString(",") + "]}"

    private fun awaitQuick() = await("quick text") { (state as? TldhUiState.Result)?.transcription?.engine == "TinyASR" }

    private fun awaitChecked() = await("checked") { secondPass is SecondPass.Done }

    private fun awaitText(text: String) = await(text) { (state as? TldhUiState.Result)?.transcription?.transcript == text }

    private fun place(vararg words: String): TextPlace {
        val shown = result.text.words.map { it.text }
        val first = (0..shown.size - words.size).first { shown.subList(it, it + words.size) == words.toList() }
        return result.text.placeOf(WordRange(first, first + words.size))
    }

    private fun correct(vararg words: String, to: String) {
        engine.openPlace(place(*words))
        engine.correctPlace(to)
    }

    /** The app ends after the result has been on the screen for a moment. */
    private fun restart() {
        engine.onResultShown()
        await("shown") { onDisk().resultOpens == 0 }
        killProcess()
    }

    private fun texts(words: String, unsure: Set<String> = emptySet()) = words.split(" ").filter { it.isNotEmpty() }
        .mapIndexed { i, word -> TranscriptWord(word, i * 300L, i * 300L + 200, if (word in unsure) 0.3f else 0.95f) }

    /** A voice note both recognitions are done with, as an earlier run of the app left it. */
    private fun stored(quick: String, accurate: String? = null, unsure: Set<String> = emptySet(), corrections: List<Correction> = emptyList()) {
        val job = storedJob(JobStatus.DONE, modelId = TinyAsrGerman.id)
        val check = accurate?.let {
            CheckRecord(CheckStatus.DONE, 1, result = CheckResult(it, texts(it, unsure), modelId = CohereNano.id, modelName = "Genau", elapsedMs = 30_000))
        }
        JobStore(jobs).write(job.copy(words = texts(quick, unsure), transcript = quick, check = check, corrections = corrections))
    }

    // --- Stored at once, and in everything ---

    @Test
    fun aCorrectionIsStoredAtOnceAndEverythingFollowsIt() {
        stored("Kannst du am Samstag um 5 Uhr kommen? Gruß an Tonas.")
        val original = awaitState<TldhUiState.Result>().text.recognized
        correct("5", to = "15")
        assertEquals("The text on the screen stays until the new one is ready", "Kannst du am Samstag um 5 Uhr kommen? Gruß an Tonas.", transcript)
        awaitText("Kannst du am Samstag um 15 Uhr kommen? Gruß an Tonas.")
        assertEquals("„5“ ist jetzt „15“.", engine.change.value!!.message)
        assertTrue(result.summary.tldr, "um 15 Uhr" in result.summary.tldr)
        assertEquals(listOf("am Samstag um 15 Uhr"), result.summary.datesAndNumbers)
        assertTrue(result.summary.note!!, "15 Uhr" in result.summary.note!! && " 5 Uhr" !in result.summary.note!!)
        assertEquals(result.transcription.transcript, result.summary.transcript)
        assertTrue(result.summary.technicalDetails.toString(), "Von dir geändert oder bestätigt: 1 Stelle" in result.summary.technicalDetails)

        await("stored") { onDisk().corrections.size == 1 }
        assertEquals("What was recognized stays", original, onDisk().words)
        assertEquals("Kannst du am Samstag um 5 Uhr kommen? Gruß an Tonas.", onDisk().transcript)
        restart()
        awaitText("Kannst du am Samstag um 15 Uhr kommen? Gruß an Tonas.")
        assertNull("Taking back is only for right now", engine.change.value)
    }

    @Test
    fun repliesFollowTheCorrectedTextToo() {
        stored("Ich wollte nur sagen: Ich komme leider nicht.")
        awaitState<TldhUiState.Result>()
        val before = result.summary.replies!!.intent
        correct("Ich", "komme", "leider", "nicht.", to = "Kannst du mich anrufen?")
        awaitText("Ich wollte nur sagen: Kannst du mich anrufen?")
        assertFalse(before == result.summary.replies!!.intent)
        assertNotNull(result.summary.replies!!.byTone[ReplyTone.KURZ])
    }

    @Test
    fun undoAndResetBringBackWhatWasThere() {
        stored("Ich komme um 5 Uhr.")
        awaitState<TldhUiState.Result>()
        val before = result.summary
        correct("5", to = "15")
        awaitText("Ich komme um 15 Uhr.")
        correct("komme", to = "gehe")
        awaitText("Ich gehe um 15 Uhr.")
        engine.undoChange()
        awaitText("Ich komme um 15 Uhr.")
        assertNull("Only the last one", engine.change.value)
        engine.undoChange()
        settle()
        assertEquals("Ich komme um 15 Uhr.", transcript)

        engine.openPlace(place("15"))
        engine.resetPlace()
        awaitText("Ich komme um 5 Uhr.")
        assertEquals("Hier steht wieder „5“.", engine.change.value!!.message)
        assertEquals(before, result.summary)
        await("stored") { onDisk().corrections.isEmpty() }
        engine.undoChange()
        awaitText("Ich komme um 15 Uhr.")
    }

    @Test
    fun aConfirmedPlaceIsNoLongerToBeChecked() {
        stored("Ich komme nicht um 5 Uhr.", unsure = setOf("nicht", "5"))
        awaitState<TldhUiState.Result>()
        assertEquals(listOf("nicht", "5"), result.summary.checks.map { it.word.text })
        engine.openPlace(place("nicht"))
        engine.confirmPlace()
        await("one left") { result.summary.checks.map { it.word.text } == listOf("5") }
        assertEquals("Ich komme nicht um 5 Uhr.", transcript)
        assertEquals(UiText.CONFIRMED, engine.change.value!!.message)
        assertNull("The place is closed", engine.drafts.value.quick)
        correct("5", to = "15")
        await("none left") { result.summary.checks.isEmpty() }
        restart()
        awaitText("Ich komme nicht um 15 Uhr.")
        assertEquals(emptyList<Any>(), result.summary.checks)
    }

    @Test
    fun aFilledGapNoLongerCountsAsMissing() {
        val job = storedJob(JobStatus.DONE, modelId = TinyAsrGerman.id, pcm = ByteArray(32_000 * 20))
        val words = listOf(TranscriptWord("Also", 0, 500, 0.95f), TranscriptWord("tschüss.", 15_000, 15_500, 0.95f))
        JobStore(jobs).write(job.copy(words = words, transcript = "Also tschüss.", gaps = listOf(SpeechGap(600, 14_900))))
        awaitState<TldhUiState.Result>()
        assertTrue(result.transcription.muchMissing)
        engine.openPlace(result.text.units.single { it.opening != null }.place)
        engine.correctPlace("wir sehen uns um 17 Uhr,")
        awaitText("Also wir sehen uns um 17 Uhr, tschüss.")
        assertFalse(result.transcription.muchMissing)
        assertEquals(emptyList<SpeechGap>(), result.transcription.gaps)
        assertEquals(listOf("um 17 Uhr"), result.summary.datesAndNumbers)
        assertFalse(result.summary.note!!, "Nicht verstanden" in result.summary.note!!)
    }

    @Test
    fun aTextFromWhisperCanBeCorrectedJustTheSame() {
        installModel(WhisperModelCatalog.base)
        storedJob(JobStatus.DONE, modelId = WhisperModelCatalog.base.id)
        awaitState<TldhUiState.Result>()
        correct("17", to = "18")
        awaitText("Ich komme nicht um 18 Uhr.")
        assertNull(secondPass)
        assertNull(engine.otherAt(place("18")))
    }

    // --- The second pass ---

    @Test
    fun whatIsCorrectedWhileGenauWorksIsInBothTexts() {
        accurate("hold")
        engine.onVisible()
        share(voiceNote())
        awaitQuick()
        await("accurate running") { runs().any { it.startsWith("cohere") } }
        assertNull("Nobody else has understood anything yet", engine.otherAt(place("5")))
        correct("Tonas.", to = "Jonas.")
        awaitText("Ich komme um 5 Uhr zu Jonas.")
        assertTrue("The check goes on", secondPass is SecondPass.Running)
        releaseWhisper()
        awaitChecked()
        assertEquals("Nobody's text changes", "Ich komme um 5 Uhr zu Jonas.", transcript)
        engine.showVersion(accurate = true)
        assertEquals("Ich komme um 15 Uhr zu Jonas.", transcript)
        assertEquals("Only the time is still different", SecondPass.Done(differences = 1, critical = 1), secondPass)
        await("stored") { onDisk().run { corrections.size == 1 && check?.status == CheckStatus.DONE } }
        assertEquals("Tonas.", onDisk().check!!.result!!.words.last().text)

        restart()
        awaitChecked()
        assertEquals("Ich komme um 15 Uhr zu Jonas.", transcript)
        engine.showVersion(accurate = false)
        assertEquals("Ich komme um 5 Uhr zu Jonas.", transcript)
    }

    /** One correction after the other until the check has ended, so that some of them fall into every step of its end. */
    @Test
    fun noCorrectionIsLostInTheMomentTheCheckEnds() {
        accurate("hold")
        engine.onVisible()
        share(voiceNote())
        awaitQuick()
        await("accurate running") { runs().any { it.startsWith("cohere") } }
        releaseWhisper()
        var count = 0
        await("checked") {
            count++
            val name = result.text.units.single { it.range == WordRange(6, 7) }.place
            engine.openPlace(name)
            engine.correctPlace("Jonas$count.")
            secondPass is SecondPass.Done
        }
        awaitText("Ich komme um 5 Uhr zu Jonas$count.")
        engine.showVersion(accurate = true)
        assertEquals("Ich komme um 15 Uhr zu Jonas$count.", transcript)
        await("stored") { onDisk().run { corrections.singleOrNull()?.text == "Jonas$count." && check?.status == CheckStatus.DONE } }
        assertTrue("$count corrections", count > 1)
    }

    @Test
    fun aCheckThatIsCancelledOrFailsCostsNoCorrection() {
        accurate("hold")
        share(voiceNote())
        awaitQuick()
        correct("Tonas.", to = "Jonas.")
        awaitText("Ich komme um 5 Uhr zu Jonas.")
        engine.cancelCheck()
        await("stored") { onDisk().check?.stop == CheckStop.CANCELLED }
        assertEquals("Jonas.", onDisk().corrections.single().text)
        accurate("crashed")
        engine.checkNow()
        await("failed") { secondPass == SecondPass.Stopped(CheckStop.FAILED) }
        assertEquals("Ich komme um 5 Uhr zu Jonas.", transcript)
        accurate("ok")
        engine.checkNow()
        awaitChecked()
        engine.showVersion(accurate = true)
        assertEquals("Ich komme um 15 Uhr zu Jonas.", transcript)
    }

    @Test
    fun aCorrectionGoesAlongInBothDirectionsAndCountsNoLongerAsDifferent() {
        stored(quick = "Ich komme um 5 Uhr zu Tonas", accurate = "Ich komme um 15 Uhr zu Thomas")
        awaitChecked()
        assertEquals(SecondPass.Done(differences = 2, critical = 1), secondPass)
        assertEquals("5", engine.otherAt(place("15"))!!.single().text)
        correct("15", to = "16")
        await("one left") { secondPass == SecondPass.Done(differences = 1, critical = 0) }
        assertEquals(emptyList<Any>(), result.checked!!.critical)
        assertEquals("No chip with a time is unsure any more", emptyMap<String, Any>(), result.summary.unsurePhrases)
        engine.showVersion(accurate = false)
        assertEquals("Ich komme um 16 Uhr zu Tonas", transcript)
        assertEquals("Thomas", engine.otherAt(place("Tonas"))!!.single().text)
        correct("Tonas", to = "Jonas")
        awaitText("Ich komme um 16 Uhr zu Jonas")
        engine.showVersion(accurate = true)
        assertEquals("Ich komme um 16 Uhr zu Jonas", transcript)
        assertEquals(SecondPass.Done(differences = 0, critical = 0), secondPass)
        assertTrue("The comparison itself does not change", result.summary.technicalDetails.any { it.startsWith("Vergleich mit „Schnell“: 2 Unterschiede") })
    }

    @Test
    fun whereThePlaceIsNotCertainTheUserIsAsked() {
        stored(quick = "Ich Maus gekauft", accurate = "Ich habe ein Haus gekauft")
        awaitChecked()
        engine.showVersion(accurate = false)
        correct("Maus", to = "Haus")
        awaitText("Ich Haus gekauft")
        assertEquals(1, (secondPass as SecondPass.Done).questions)
        engine.showVersion(accurate = true)
        assertEquals("Nothing is guessed", "Ich habe ein Haus gekauft", transcript)
        val question = result.text.questions.single()
        engine.answer(question, accept = false)
        await("answered") { result.text.questions.isEmpty() }
        assertEquals("Ich habe ein Haus gekauft", transcript)
        engine.undoChange()
        await("asked again") { result.text.questions.size == 1 }
        // The question survives a restart, and so does the answer.
        await("stored") { !onDisk().corrections.single().declined }
        restart()
        awaitChecked()
        engine.answer(result.text.questions.single(), accept = true)
        awaitText("Ich Haus gekauft")
        await("stored") { onDisk().corrections.single().accurate == WordRange(1, 4) }
        restart()
        awaitChecked()
        assertEquals("Ich Haus gekauft", transcript)
        engine.showVersion(accurate = false)
        assertEquals("Ich Haus gekauft", transcript)
    }

    // --- What is typed right now ---

    @Test
    fun theOpenPlaceAndWhatIsTypedSurviveTheEndOfTheApp() {
        stored(quick = "Ich komme um 5 Uhr", accurate = "Ich komme um 15 Uhr")
        awaitChecked()
        engine.openPlace(place("um", "15"))
        engine.type("um halb")
        engine.type("um halb vier")
        await("stored") { "um halb vier" in draftFile().takeIf { it.isFile }?.readText().orEmpty() }
        restart()
        awaitChecked()
        val draft = engine.drafts.value.accurate!!
        assertEquals("um halb vier", draft.typed)
        assertEquals(listOf("um", "15"), result.text.wordsIn(draft.place).map { it.text })
        engine.correctPlace(draft.typed!!)
        awaitText("Ich komme um halb vier Uhr")
        await("nothing left of it") { !draftFile().exists() }
        assertEquals(setOf(JobStore.STATE_NAME, JobStore.PCM_NAME), jobs.listFiles()!!.single().list()!!.toSet())
    }

    private fun draftFile() = File(jobs.listFiles()!!.single(), JobStore.DRAFTS_NAME)

    @Test
    fun eachTextKeepsWhatIsTypedForIt() {
        stored(quick = "Ich komme um 5 Uhr", accurate = "Ich komme um 15 Uhr")
        awaitChecked()
        engine.openPlace(place("15"))
        engine.type("50")
        engine.showVersion(accurate = false)
        assertNull(engine.drafts.value.of(TextVersion.QUICK))
        engine.openPlace(place("komme"))
        engine.type("gehe")
        engine.showVersion(accurate = true)
        assertEquals("50", engine.drafts.value.of(result.text.version)!!.typed)
        engine.openPlace(null)
        await("stored") { draftFile().takeIf { it.isFile }?.readText().orEmpty().let { "\"gehe\"" in it && "\"50\"" !in it } }
        // Whoever was typing in the quick text comes back to that one.
        restart()
        awaitChecked()
        assertEquals(TextVersion.QUICK, result.text.version)
        assertEquals("gehe", engine.drafts.value.quick!!.typed)
    }

    @Test
    fun answeringAQuestionInTheListCostsNothingThatIsTyped() {
        stored(quick = "Ich Maus gekauft und komme", accurate = "Ich habe ein Haus gekauft und komme", corrections = listOf(Correction(WordRange(1, 2), null, "Haus", null)))
        awaitChecked()
        engine.openPlace(place("komme"))
        engine.type("gehe")
        engine.answer(result.text.questions.single(), accept = true)
        awaitText("Ich Haus gekauft und komme")
        val draft = engine.drafts.value.accurate!!
        assertEquals("gehe", draft.typed)
        assertEquals("komme", result.text.wordsIn(draft.place).single().text)
        engine.correctPlace("gehe")
        awaitText("Ich Haus gekauft und gehe")
    }

    /** They look something up in another app, and the check ends meanwhile. */
    @Test
    fun whoLeavesInTheMiddleOfTypingComesBackToTheSameText() {
        accurate("hold")
        engine.onVisible()
        share(voiceNote())
        awaitQuick()
        engine.openPlace(place("Tonas."))
        engine.type("Jon")
        engine.onHidden()
        releaseWhisper()
        awaitChecked()
        assertEquals("Ich komme um 5 Uhr zu Tonas.", transcript)
        assertEquals("Jon", engine.drafts.value.quick!!.typed)
        engine.correctPlace("Jonas.")
        awaitText("Ich komme um 5 Uhr zu Jonas.")
    }

    @Test
    fun aDamagedDraftCostsNothingButItself() {
        stored("Ich komme um 5 Uhr")
        listOf("{ not json", """{"QUICK":{"words":[40,41],"time":[1,2],"typed":"x"}}""", """{"QUICK":7}""").forEach { damage ->
            draftFile().writeText(damage)
            assertEquals("Ich komme um 5 Uhr", awaitState<TldhUiState.Result>().transcription.transcript)
            assertNull(engine.drafts.value.quick)
            restart()
        }
    }

    // --- Files ---

    /** As version 0.7.6 wrote it: the field for corrections was reserved, and nothing else about them was there. */
    @Test
    fun aVoiceNoteFromTheVersionBeforeOpensAndCanBeCorrected() {
        stored("Ich komme um 5 Uhr")
        val state = File(jobs.listFiles()!!.single(), JobStore.STATE_NAME)
        state.writeText(JSONObject(state.readText()).put("corrections", JSONObject()).toString())
        awaitText("Ich komme um 5 Uhr")
        correct("5", to = "6")
        awaitText("Ich komme um 6 Uhr")
    }

    @Test
    fun correctionsThatCannotBeReadNeverCostTheText() {
        val good = Correction(WordRange(3, 4), null, "15", null)
        stored("Ich komme um 5 Uhr", corrections = listOf(good))
        val state = File(jobs.listFiles()!!.single(), JobStore.STATE_NAME)
        val json = JSONObject(state.readText())
        json.getJSONArray("corrections").put(JSONObject().put("quick", "gone")).put(5)
        state.writeText(json.toString())
        awaitText("Ich komme um 15 Uhr")
        restart()
        state.writeText(json.put("corrections", "gone").toString())
        awaitText("Ich komme um 5 Uhr")
    }

    @Test
    fun ifTheStorageIsFullTheUserIsToldAndTheTextIsCorrectedAllTheSame() {
        stored("Ich komme um 5 Uhr")
        awaitState<TldhUiState.Result>()
        engine.onResultShown()
        settle()
        // A folder in the place of the temporary file makes storing fail, like a full disk.
        val blocked = File(jobs.listFiles()!!.single(), "${JobStore.STATE_NAME}.tmp").apply { mkdirs() }
        correct("5", to = "15")
        awaitText("Ich komme um 15 Uhr")
        await("told") { engine.change.value?.stored == false }
        blocked.delete()
        correct("komme", to = "gehe")
        await("both stored") { onDisk().corrections.size == 2 }
        assertTrue(engine.change.value!!.stored)
    }

    @Test
    fun correctionsEndWithTheVoiceNoteAndTheOriginalIsNeverTouched() {
        val original = voiceNote()
        val bytes = original.readBytes()
        share(original)
        awaitChecked()
        correct("Tonas.", to = "Jonas.")
        awaitText("Ich komme um 15 Uhr zu Jonas.")
        engine.openPlace(place("Jonas."))
        engine.type("Jona")
        await("stored") { draftFile().isFile }
        engine.endSession(TldhEngine.TOAST_SESSION_DELETED)
        awaitNoJobFiles()
        assertNull(engine.drafts.value.accurate)
        assertNull(engine.change.value)
        assertArrayEquals(bytes, original.readBytes())
        // The next one starts without any of it.
        share(voiceNote("PTT-20270102-WA0002.opus"))
        awaitChecked()
        assertEquals("Ich komme um 15 Uhr zu Tonas.", transcript)
        assertEquals(emptyList<Correction>(), onDisk().corrections)
    }

    @Test
    fun after24HoursCorrectionsAreGoneToo() {
        stored("Ich komme um 5 Uhr", corrections = listOf(Correction(WordRange(3, 4), null, "15", null)))
        val record = onDisk()
        JobStore(jobs).write(record.copy(createdAtMs = System.currentTimeMillis() - DAY_MS))
        draftFile().writeText("{}")
        engine.onVisible()
        awaitNoJobFiles()
    }

    // --- Long recordings ---

    /** Fifteen minutes, both texts, hundreds of corrections, and then some more one after the other. */
    @Test
    fun correctingALongTextDoesNotHoldUpTheMainThread() {
        val accurate = (0 until 2_100).map { TranscriptWord("wort${it % 300}" + if (it % 12 == 11) "." else "", it * 400L, it * 400L + 300, if (it % 9 == 0) 0.5f else 0.95f) }
        val quick = accurate.mapIndexed { i, word -> if (i % 15 == 0) word.copy(text = "anders") else word }
        fun text(words: List<TranscriptWord>) = words.joinToString(" ") { it.text }
        val corrections = (0 until 2_100 step 5).map { Correction(WordRange(it, it + 1), null, "neu", TextPlace(WordRange(it, it + 1), null).span) }
        val job = storedJob(JobStatus.DONE, modelId = TinyAsrGerman.id)
        JobStore(jobs).write(
            job.copy(
                words = quick,
                transcript = text(quick),
                corrections = corrections,
                check = CheckRecord(CheckStatus.DONE, 1, result = CheckResult(text(accurate), accurate, modelId = CohereNano.id, modelName = "Genau", elapsedMs = 30_000))
            )
        )
        awaitChecked()
        assertEquals(corrections.size, result.text.checkedByUser + result.text.questions.size)
        var longest = 0L
        fun measured(what: () -> Unit) {
            val started = System.nanoTime()
            what()
            longest = maxOf(longest, (System.nanoTime() - started) / 1_000_000)
        }
        repeat(6) { round ->
            val word = 7 + round * 20
            measured {
                engine.openPlace(result.text.unitOf(word).place)
                engine.otherAt(engine.drafts.value.accurate!!.place)
            }
            measured { engine.type("tipp") }
            measured { engine.correctPlace("getippt$round") }
            await("shown") {
                measured { shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS) }
                "getippt$round" in transcript!!
            }
        }
        assertTrue("main thread was busy for $longest ms", longest < 300)
        await("stored") { onDisk().corrections.size == corrections.size + 6 }
    }
}
