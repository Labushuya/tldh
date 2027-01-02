package dev.bitsbots.tldh.transcription

import dev.bitsbots.tldh.ui.ModelDownload
import dev.bitsbots.tldh.ui.ModelUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class RecognitionModelsTest {
    private val profile = DeviceProfile(16L shl 30, CpuFeatures(dotProd = true, fp16 = true), arm64 = true)

    @Test
    fun quickComesFromAPinnedRevisionAndNamesItsSize() {
        TinyAsrGerman.files.forEach { file ->
            assertTrue(file.url.startsWith("https://huggingface.co/TelegramMessenger/TinyASR/resolve/0b8ad96c026b90e3d47e20fa2b3d7b0c87a68239/models/"))
            assertEquals(64, file.sha256.length)
            assertEquals(64, file.packed!!.sha256.length)
        }
        assertEquals("34 MB", TinyAsrGerman.downloadLabel)
        assertEquals("39 MB", TinyAsrGerman.storageLabel)
        assertEquals("60 MB", WhisperModelCatalog.base.downloadLabel)
    }

    @Test
    fun accurateComesFromAPinnedRevisionAndOnlyForLargePhones() {
        val file = CohereNano.files.single()
        assertTrue(file.url.matches(Regex("""https://huggingface\.co/handy-computer/cohere-transcribe-2\.0-nano-gguf/resolve/[0-9a-f]{40}/${Regex.escape(file.fileName)}""")))
        assertEquals(64, file.sha256.length)
        assertNull("Large files go on where they stopped only if they are not packed", file.packed)
        assertEquals("335 MB", CohereNano.downloadLabel)
        assertTrue(CohereNano.needs.fullTier && CohereNano.needs.asksInPowerSaveMode)
        assertEquals("Each name stands for one recognition", RecognitionModels.all.size, RecognitionModels.all.map { it.qualityLabel }.toSet().size)
    }

    /** Stored in settings and open jobs on people's phones. */
    @Test
    fun idsStayAsTheyAre() {
        assertEquals(listOf("tinyasr-fr-de", "cohere-transcribe-2-nano", "base-q5_1", "small-q5_1"), RecognitionModels.all.map { it.id })
        assertSame(TinyAsrGerman, RecognitionModels.byId("tinyasr-fr-de"))
        assertNull(RecognitionModels.byId("something-else"))
        assertNull(RecognitionModels.byId(null))
    }

    @Test
    fun quickIsRecommendedOnEveryPhoneThatHasIt() {
        assertSame(TinyAsrGerman, RecognitionModels.recommendedFor(RecognitionModels.all, profile))
        assertSame(TinyAsrGerman, RecognitionModels.recommendedFor(RecognitionModels.all, profile.copy(totalRamBytes = 2L shl 30)))
        assertEquals(WhisperModelCatalog.small, RecognitionModels.recommendedFor(WhisperModelCatalog.models, profile))
    }

    private fun state(active: RecognitionModel?, vararg installed: RecognitionModel) =
        ModelUiState(RecognitionModels.all, TinyAsrGerman, installed.toList(), active, download = null, error = null)

    @Test
    fun onlyWhisperUsersWithoutQuickGetItSuggested() {
        val base = WhisperModelCatalog.base
        assertTrue(state(base, base).suggestsQuick)
        assertFalse("new installation", state(null).suggestsQuick)
        assertFalse("went back to Whisper", state(base, TinyAsrGerman, base).suggestsQuick)
        assertFalse(state(TinyAsrGerman, TinyAsrGerman, base).suggestsQuick)
        assertFalse(state(base, base).copy(download = ModelDownload(TinyAsrGerman, 0f)).suggestsQuick)
        assertFalse("not in this build", state(base, base).copy(offered = WhisperModelCatalog.models).suggestsQuick)
    }

    @Test
    fun unusedModelsAreTheInstalledOnesExceptTheActive() {
        assertEquals(WhisperModelCatalog.models, state(TinyAsrGerman, TinyAsrGerman, WhisperModelCatalog.base, WhisperModelCatalog.small).unused)
        assertTrue(state(TinyAsrGerman, TinyAsrGerman).unused.isEmpty())
    }

    @Test
    fun aSetupStartsWithWhatNeedsNoDownload() {
        val (base, small) = WhisperModelCatalog.models
        assertSame(TinyAsrGerman, state(null).suggestion)
        assertSame(small, state(small, base, small).suggestion)
        // "Schnell" has failed: the others are left.
        fun without(state: ModelUiState) = state.copy(offered = state.offered - TinyAsrGerman)
        assertSame(small, without(state(TinyAsrGerman, TinyAsrGerman, small)).suggestion)
        assertSame(base, without(state(TinyAsrGerman, TinyAsrGerman)).suggestion)
        // What did not pass its test here comes last.
        val failed = TestResult(TestOutcome.WRONG)
        assertSame(small, state(base, base, small).copy(tests = mapOf(base to failed)).suggestion)
        assertSame(TinyAsrGerman, state(base, base).copy(tests = mapOf(base to failed)).suggestion)
        assertSame(base, state(base, base).copy(offered = listOf(base), tests = mapOf(base to failed)).suggestion)
    }

    @Test
    fun aSmallRestIsNotShownAsNothing() {
        assertEquals("1 MB", megabytes(1))
        assertEquals("1 MB", megabytes(1_400_000))
        assertEquals("39 MB", megabytes(39_217_393))
    }
}
