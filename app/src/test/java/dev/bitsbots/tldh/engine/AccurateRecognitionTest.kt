package dev.bitsbots.tldh.engine

import dev.bitsbots.tldh.device.DeviceTier
import dev.bitsbots.tldh.job.JobStatus
import dev.bitsbots.tldh.job.JobStore
import dev.bitsbots.tldh.transcription.CohereNano
import dev.bitsbots.tldh.transcription.CohereTranscriber
import dev.bitsbots.tldh.transcription.CpuFeatures
import dev.bitsbots.tldh.transcription.RecognitionModel
import dev.bitsbots.tldh.transcription.TestOutcome
import dev.bitsbots.tldh.transcription.TestSounds
import dev.bitsbots.tldh.transcription.TestSounds.silence
import dev.bitsbots.tldh.transcription.TestSounds.voice
import dev.bitsbots.tldh.transcription.TinyAsrGerman
import dev.bitsbots.tldh.transcription.WhisperModelCatalog
import dev.bitsbots.tldh.ui.MeteredQuestion
import dev.bitsbots.tldh.ui.TldhUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.RandomAccessFile

/** "Genau" (Cohere Transcribe) in the real engine: who gets it, when it starts, and the same safety as with the others. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AccurateRecognitionTest : EngineTestBase() {

    /** As the settings store it, before the app starts. */
    private fun use(model: RecognitionModel) {
        installModel(model)
        app.getSharedPreferences("tldh_settings", 0).edit().putString("whisper_model_id", model.id).commit()
    }

    private fun useAccurate() = use(CohereNano)

    private fun piece(position: Double, vararg words: Pair<String, Double>) = """{"type":"words","position":$position,"words":[""" +
        words.joinToString(",") { (text, start) -> """{"text":"$text","start":$start,"end":${start + 0.5},"p":0.95}""" } + "]}"

    // --- Who gets it ---

    @Test
    fun nothingIsLoadedByItselfAndQuickStaysTheRecommendation() {
        removeModel()
        share(voiceNote())
        await("setup") { state == TldhUiState.NeedsModel }
        settle()
        assertTrue(CohereNano in engine.models.value.offered)
        assertEquals(TinyAsrGerman, engine.models.value.recommended)
        assertNull(engine.models.value.download)
        assertFalse(File(app.filesDir, CohereNano.directory).exists())
    }

    @Test
    fun aSmallPhoneIsNotOfferedItAndAsksForAJobThatWasStartedWithIt() {
        phone(ramGb = 3.6, freeMb = 3_000)
        killProcess()
        // As if restored from another phone; the file alone does not bring it back.
        installModel(CohereNano)
        storedJob(JobStatus.TRANSCRIBING, attempts = 1, modelId = CohereNano.id)
        await("setup") { state == TldhUiState.NeedsModel }
        assertEquals(DeviceTier.BASE, engine.phoneTier)
        val models = engine.models.value
        assertFalse(CohereNano in models.offered + models.installed)
        assertEquals(listOf(CohereNano), models.unsuitable)
        assertEquals("Said where recognitions are chosen, not as a problem of the moment", emptyList<String>(), engine.phoneNotes())
        assertEquals(emptyList<String>(), runs())
        engine.useInstalledModel(WhisperModelCatalog.base)
        assertEquals("whisper.cpp", awaitState<TldhUiState.Result>().transcription.engine)
    }

    @Test
    fun theFastBuildIsTakenOnlyIfEveryCoreCanRunIt() {
        val lib = File(app.applicationInfo.nativeLibraryDir)
        val builds = listOf("libcohere_cli.so", "libcohere_cli_dotprod.so").map { File(lib, it) }
        builds[0].copyTo(builds[1], overwrite = true).setExecutable(true)
        fun taken(dotProd: Boolean, fp16: Boolean) = CohereTranscriber.locate(app, CpuFeatures(dotProd, fp16))?.executable
        assertEquals(builds[1], taken(dotProd = true, fp16 = true))
        assertEquals(builds[0], taken(dotProd = true, fp16 = false))
        assertEquals(builds[0], taken(dotProd = false, fp16 = false))
        builds.forEach { it.delete() }
        assertNull("A build of the app without it", taken(dotProd = true, fp16 = true))
    }

    // --- The result ---

    @Test
    fun resultHasWordTimesMarksAndNamesTheRecognition() {
        useAccurate()
        share(voiceNote())
        val result = awaitState<TldhUiState.Result>()
        assertEquals("Grüße, bis 17:30 Uhr.", result.transcription.transcript)
        val time = result.transcription.words[2]
        assertEquals(600L to 880L, time.startMs to time.endMs)
        assertEquals("An unsure time is to be checked", listOf(time), result.summary.checks.map { it.word })
        assertEquals(setOf("bis 17:30 Uhr"), result.summary.unsurePhrases.keys)
        assertFalse(result.transcription.mayOmitWords)
        val details = result.summary.technicalDetails.single { it.startsWith("Transkription:") }
        assertTrue(details, details.startsWith("Transkription: transcribe.cpp · Cohere Transcribe 2 Nano (Genau) · armv8-a · "))
        assertTrue(details, details.contains("Threads (automatisch)"))
        assertTrue(runs().single(), runs().single().startsWith("cohere "))
        assertEquals("It writes no files", setOf(JobStore.STATE_NAME, JobStore.PCM_NAME), jobs.listFiles()!!.single().list()!!.toSet())
    }

    /** Cut after 29.2 s and after 55 s; the second piece was recognized in two halves. */
    @Test
    fun aLongRecordingIsPutTogetherInOrderWithTimesOfTheWholeRecording() {
        useAccurate()
        accurateOutput(
            """{"type":"ready"}""",
            piece(29.2, "Wir" to 0.5, "treffen" to 1.0, "uns" to 28.4),
            piece(41.0, "am" to 29.4, "Samstag" to 30.0),
            piece(55.0, "um" to 41.5, "acht" to 42.0),
            piece(70.0, "am" to 55.5, "Bahnhof." to 69.0),
            QUICK_DONE
        )
        whisper("hold")
        storedJob(JobStatus.READY, pcm = ByteArray(70 * 32_000))
        fun info() = (state as? TldhUiState.Processing)?.info
        // The fake waits after the first line until it is released.
        await("started") { runs().size == 1 }
        assertEquals(30_000, info()!!.windowMs)
        releaseWhisper()
        val words = awaitState<TldhUiState.Result>().transcription.words
        assertEquals("Wir treffen uns am Samstag um acht am Bahnhof.", words.joinToString(" ") { it.text })
        assertEquals(words.map { it.startMs }.sortedBy { it }, words.map { it.startMs })
        assertEquals(listOf(28_400L, 29_400L, 41_500L, 69_000L), listOf(2, 3, 5, 8).map { words[it].startMs })
        assertEquals(words, onDisk().words)
    }

    @Test
    fun progressFollowsThePiecesOfALongRecording() {
        useAccurate()
        accurateOutput(piece(30.0, "Ich" to 1.0), piece(45.0), QUICK_DONE)
        whisper("hold")
        storedJob(JobStatus.READY, pcm = ByteArray(60 * 32_000))
        await("half") { (state as? TldhUiState.Processing)?.info?.let { it.progress == 50 && it.liveText == "Ich" } == true }
        releaseWhisper()
        awaitState<TldhUiState.Result>()
    }

    /** A piece that loops is left out by cohere-cli; the place is then found like any other. */
    @Test
    fun missingSpeechIsFoundInBothDegrees() {
        useAccurate()
        val words = listOf("Ich" to 0.0, "komme" to 0.5, "heute" to 1.0, "nicht" to 1.5, "mehr" to 6.0, "ins" to 6.5, "Büro" to 7.0, "und" to 7.5, "du" to 9.9, "auch" to 10.4)
        accurateOutput(piece(11.9, *words.toTypedArray()), QUICK_DONE)
        storedJob(JobStatus.READY, pcm = TestSounds.pcm(10_900L to voice(), 1_000L to silence()))
        val result = awaitState<TldhUiState.Result>()
        val gap = result.transcription.gaps.single()
        assertEquals(2_000.0, gap.startMs.toDouble(), 100.0)
        assertEquals(6_000.0, gap.endMs.toDouble(), 100.0)
        val possible = result.transcription.possibleGaps.single()
        assertEquals(8_000.0, possible.startMs.toDouble(), 100.0)
        assertEquals(9_900.0, possible.endMs.toDouble(), 100.0)
        assertTrue(result.summary.technicalDetails.toString(), "Vielleicht fehlt etwas: 1 kurze Stelle" in result.summary.technicalDetails)
        assertEquals(listOf(possible), onDisk().possibleGaps)

        killProcess()
        val restored = awaitState<TldhUiState.Result>()
        assertEquals(result.transcription.possibleGaps, restored.transcription.possibleGaps)
        assertEquals(result.summary, restored.summary)
    }

    // --- Crash safety ---

    @Test
    fun afterACrashTheVoiceNoteGoesOnWithAccurateAlthoughAnotherOneIsInUse() {
        installModel(CohereNano)
        use(TinyAsrGerman)
        storedJob(JobStatus.TRANSCRIBING, attempts = 1, modelId = CohereNano.id)
        val result = awaitState<TldhUiState.Result>()
        assertEquals("transcribe.cpp", result.transcription.engine)
        assertEquals(2, onDisk().attempts)
        assertEquals(TinyAsrGerman, engine.models.value.active)
    }

    @Test
    fun twoCrashesAskBeforeAThirdRun() {
        useAccurate()
        storedJob(JobStatus.READY)
        whisper("hold")
        repeat(2) { run ->
            await("run ${run + 1}") { engine.flow.value is TldhUiState.Processing && runs().size == run + 1 }
            killProcess()
        }
        assertEquals(RunFailures.INTERRUPTED, awaitState<TldhUiState.Interrupted>().problem)
    }

    @Test
    fun cutOffOutputIsAFailureAndNotAShortTranscript() {
        useAccurate()
        listOf(arrayOf(QUICK_WORDS), arrayOf(QUICK_WORDS, QUICK_WORDS.take(90)), arrayOf(QUICK_WORDS.take(90), QUICK_DONE)).forEach { lines ->
            accurateOutput(*lines)
            share(voiceNote())
            val failed = awaitState<TldhUiState.Interrupted>()
            assertEquals("Die Ausgabe der Erkennung ist unvollständig.", failed.problem.detail)
            engine.discardInterrupted()
            awaitNoJobFiles()
        }
    }

    @Test
    fun cancellingEndsTheProcessAndTheJob() {
        useAccurate()
        whisper("hold")
        share(voiceNote())
        await("cohere running") { runs().size == 1 }
        engine.endSession(TldhEngine.TOAST_CANCELLED)
        awaitNoJobFiles()
        releaseWhisper()
        settle(1_000)
        assertFalse("cohere-cli was not stopped", accurateEnded())
        assertEquals(TldhUiState.Idle, state)
    }

    // --- What the phone has left ---

    @Test
    fun inPowerSavingModeItStartsOnlyAfterAnExplicitYes() {
        useAccurate()
        phone(powerSave = true)
        share(voiceNote())
        val waiting = awaitState<TldhUiState.Interrupted>()
        assertEquals("Energiesparmodus ist an", waiting.problem.headline)
        assertTrue(waiting.mayInsist)
        assertEquals(emptyList<String>(), runs())
        assertEquals("No attempt", 0, onDisk().attempts)
        killProcess()
        awaitState<TldhUiState.Interrupted>()
        engine.tryAnyway()
        assertEquals("transcribe.cpp", awaitState<TldhUiState.Result>().transcription.engine)
    }

    @Test
    fun withTooLittleMemoryItWaitsAndQuickHelpsOut() {
        installModel(TinyAsrGerman)
        useAccurate()
        engine.activateModel(CohereNano)
        // 650 MB for it and 1.5 GB that stay free: a little more than this.
        phone(freeMb = 2_100)
        share(voiceNote())
        val waiting = awaitState<TldhUiState.Interrupted>()
        assertEquals("Gerade ist wenig Arbeitsspeicher frei", waiting.problem.headline)
        assertFalse("There is no way around this", waiting.mayInsist)
        assertEquals(emptyList<String>(), runs())
        engine.chooseOtherRecognition()
        engine.useInstalledModel(TinyAsrGerman)
        assertEquals("TinyASR", awaitState<TldhUiState.Result>().transcription.engine)
    }

    // --- Loading. The files are there already where something has to be loaded, so nothing goes over the network. ---

    @Test
    fun afterLoadingItIsTestedAndThenUsed() {
        network(wifi = true)
        installModel(CohereNano)
        engine.downloadModel(CohereNano)
        await("tested") { engine.models.value.tests[CohereNano] != null }
        assertEquals(TestOutcome.PASSED, engine.models.value.tests.getValue(CohereNano).outcome)
        assertEquals(CohereNano, engine.models.value.active)
        assertTrue(runs().single(), runs().single().startsWith("cohere ") && runs().single().contains("self-test"))
    }

    @Test
    fun overMobileDataItIsLoadedOnlyAfterAnExplicitYes() {
        network(wifi = false)
        engine.downloadModel(CohereNano)
        settle()
        assertEquals(MeteredQuestion(CohereNano, 334_728_224L), engine.models.value.meteredQuestion)
        assertNull(engine.models.value.download)
        assertFalse(File(app.filesDir, CohereNano.directory).exists())
        assertEquals("No work either", 0, startedServices())

        engine.declineMetered()
        assertNull(engine.models.value.meteredQuestion)
        assertNull(engine.models.value.download)

        // What is there already does not count.
        val begun = File(modelFile(CohereNano, CohereNano.files.single()).path + ".part")
        begun.parentFile!!.mkdirs()
        RandomAccessFile(begun, "rw").use { it.setLength(134_728_224) }
        engine.downloadModel(CohereNano)
        assertEquals(200_000_000L, engine.models.value.meteredQuestion!!.bytes)
        engine.declineMetered()

        begun.delete()
        engine.downloadModel(CohereNano)
        installModel(CohereNano)
        engine.downloadModel(CohereNano, meteredAllowed = true)
        assertNull(engine.models.value.meteredQuestion)
        await("in use") { engine.models.value.active == CohereNano && !engine.models.value.busy }
    }

    @Test
    fun smallDownloadsAndWifiNeedNoQuestion() {
        network(wifi = false)
        installModel(TinyAsrGerman)
        engine.downloadModel(TinyAsrGerman)
        assertNull(engine.models.value.meteredQuestion)
        await("in use") { engine.models.value.active == TinyAsrGerman && !engine.models.value.busy }
    }

    @Test
    fun aBegunDownloadIsShownWithItsSizeAndCanBeDeleted() {
        val begun = File(modelFile(CohereNano, CohereNano.files.single()).path + ".part")
        begun.parentFile!!.mkdirs()
        begun.writeBytes(ByteArray(1_000))
        killProcess()
        assertEquals(mapOf(CohereNano to 1_000L), engine.models.value.unfinished)
        engine.deleteModels(engine.models.value.unused)
        await("deleted") { engine.models.value.unfinished.isEmpty() }
        assertFalse(begun.exists())
    }
}
