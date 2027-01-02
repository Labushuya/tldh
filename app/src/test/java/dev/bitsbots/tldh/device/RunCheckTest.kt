package dev.bitsbots.tldh.device

import android.os.PowerManager.THERMAL_STATUS_CRITICAL
import android.os.PowerManager.THERMAL_STATUS_LIGHT
import android.os.PowerManager.THERMAL_STATUS_MODERATE
import android.os.PowerManager.THERMAL_STATUS_NONE
import android.os.PowerManager.THERMAL_STATUS_SEVERE
import dev.bitsbots.tldh.transcription.RecognitionEngine
import dev.bitsbots.tldh.transcription.TinyAsrGerman
import dev.bitsbots.tldh.transcription.WhisperDecoding
import dev.bitsbots.tldh.transcription.WhisperModelCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rules on made-up phones of 3 to 16 GB. What they report for their memory is a little less than on the box. */
class RunCheckTest {
    private val mb = 1024L * 1024L
    private val gb = 1024L * mb

    private fun hardware(ram: Double, cores: Int = 8) = Hardware(totalRam = (ram * gb).toLong(), arm64 = true, lowRamDevice = false, cores = cores)

    private val phone3 = hardware(2.7)
    private val phone4 = hardware(3.6)
    private val phone6 = hardware(5.4)
    private val phone8 = hardware(7.3)
    private val phone16 = hardware(15.1)

    private fun Hardware.with(freeMb: Long, low: Boolean = false, heat: Int = THERMAL_STATUS_NONE, powerSave: Boolean = false) =
        PhoneState(totalRam, freeMb * mb, low, lowMemoryLimit = 216 * mb, thermalStatus = heat, powerSaveMode = powerSave)

    private val quick = TinyAsrGerman.needs
    private val base = WhisperModelCatalog.base.needs
    private val small = WhisperModelCatalog.small.needs
    private val accurate = DeviceLimits.ACCURATE_NEEDS

    // --- Tier ---

    @Test
    fun fullTierStartsAtPhonesSoldWith6Gb() {
        assertEquals(listOf(3, 4, 6, 8, 16), listOf(phone3, phone4, phone6, phone8, phone16).map { it.soldWithGb })
        assertEquals(DeviceTier.BASE, DeviceTier.of(phone3))
        assertEquals(DeviceTier.BASE, DeviceTier.of(phone4))
        assertEquals(DeviceTier.FULL, DeviceTier.of(phone6))
        assertEquals(DeviceTier.FULL, DeviceTier.of(phone8))
        assertEquals(DeviceTier.FULL, DeviceTier.of(phone16))
    }

    @Test
    fun without64BitOrMarkedAsLowRamAPhoneIsNotFull() {
        assertEquals(DeviceTier.BASE, DeviceTier.of(phone8.copy(arm64 = false)))
        assertEquals(DeviceTier.BASE, DeviceTier.of(phone8.copy(lowRamDevice = true)))
    }

    @Test
    fun onlyTheAccurateRecognitionWillNeedTheFullTier() {
        listOf(quick, base, small).forEach { assertTrue(RunCheck.suits(it, DeviceTier.BASE)) }
        assertFalse(RunCheck.suits(accurate, DeviceTier.BASE))
        assertTrue(RunCheck.suits(accurate, DeviceTier.FULL))
    }

    // --- Memory ---

    @Test
    fun aLargeRecognitionLeavesOneAndAHalfGigabytes() {
        val needed = 285L + 1_536
        assertEquals(RunVerdict.START, RunCheck.decide(base, phone4.with(needed)))
        assertEquals(RunVerdict.TOO_LITTLE_MEMORY, RunCheck.decide(base, phone4.with(needed - 1)))
        assertEquals(RunVerdict.START, RunCheck.decide(small, phone6.with(490L + 1_536)))
        assertEquals(RunVerdict.TOO_LITTLE_MEMORY, RunCheck.decide(small, phone6.with(490L + 1_535)))
    }

    /** A fifth of 15.1 GB is 3 GB: a lot of memory is no reason to fill it. */
    @Test
    fun onAPhoneWithMuchMemoryAFifthStaysFree() {
        val fifth = (15.1 * 1024 * 0.2).toLong() + 1
        assertEquals(RunVerdict.START, RunCheck.decide(small, phone16.with(490 + fifth)))
        assertEquals(RunVerdict.TOO_LITTLE_MEMORY, RunCheck.decide(small, phone16.with(490 + fifth - 2)))
        assertEquals(RunVerdict.TOO_LITTLE_MEMORY, RunCheck.decide(accurate, phone16.with(3_600)))
        assertEquals(RunVerdict.START, RunCheck.decide(accurate, phone16.with(3_800)))
    }

    @Test
    fun quickRunsOnEveryPhoneUntilMemoryIsReallyShort() {
        listOf(phone3, phone4, phone6, phone8, phone16).forEach { phone ->
            assertEquals(RunVerdict.START, RunCheck.decide(quick, phone.with(700)))
            assertEquals(RunVerdict.START, RunCheck.decide(quick, phone.with(150L + 216)))
            assertEquals(RunVerdict.TOO_LITTLE_MEMORY, RunCheck.decide(quick, phone.with(150L + 215)))
            assertEquals(RunVerdict.TOO_LITTLE_MEMORY, RunCheck.decide(quick, phone.with(2_000, low = true)))
        }
    }

    @Test
    fun aPhoneWithoutALimitOfItsOwnKeepsALittleFree() {
        val silent = phone4.with(150L + 200).copy(lowMemoryLimit = 0)
        assertEquals(RunVerdict.START, RunCheck.decide(quick, silent))
        assertEquals(RunVerdict.TOO_LITTLE_MEMORY, RunCheck.decide(quick, silent.copy(freeRam = silent.freeRam - 1)))
    }

    @Test
    fun whisperMayBeStartedAnywayButNothingElse() {
        val short = phone4.with(300, low = true)
        assertEquals(RunVerdict.START, RunCheck.decide(base, short, insisted = true))
        assertEquals(RunVerdict.START, RunCheck.decide(small, short, insisted = true))
        assertEquals(RunVerdict.TOO_LITTLE_MEMORY, RunCheck.decide(quick, short, insisted = true))
        assertEquals(RunVerdict.TOO_LITTLE_MEMORY, RunCheck.decide(accurate, phone8.with(1_000), insisted = true))
        listOf(base to true, small to true, quick to false, accurate to false).forEach { (needs, expected) ->
            assertEquals(expected, RunCheck.mayInsist(needs, RunVerdict.TOO_LITTLE_MEMORY))
        }
    }

    // --- Power saving mode and heat ---

    @Test
    fun inPowerSavingModeOnlyTheAccurateRecognitionAsks() {
        val saving = phone8.with(4_000, powerSave = true)
        listOf(quick, base, small).forEach { assertEquals(RunVerdict.START, RunCheck.decide(it, saving)) }
        assertEquals(RunVerdict.POWER_SAVE_MODE, RunCheck.decide(accurate, saving))
        assertTrue(RunCheck.mayInsist(accurate, RunVerdict.POWER_SAVE_MODE))
        assertEquals(RunVerdict.START, RunCheck.decide(accurate, saving, insisted = true))
    }

    @Test
    fun aHotPhoneWaitsWhateverTheUserWants() {
        listOf(quick, base, small, accurate).forEach { needs ->
            listOf(THERMAL_STATUS_SEVERE, THERMAL_STATUS_CRITICAL).forEach { heat ->
                assertEquals(RunVerdict.WAIT_UNTIL_COOLER, RunCheck.decide(needs, phone8.with(6_000, heat = heat), insisted = true))
            }
            // Cooling down: it goes on as soon as it is only warm.
            listOf(THERMAL_STATUS_MODERATE, THERMAL_STATUS_LIGHT, THERMAL_STATUS_NONE).forEach { heat ->
                assertEquals(RunVerdict.START, RunCheck.decide(needs, phone8.with(6_000, heat = heat)))
            }
        }
    }

    /** Asked after a long time of waiting, see DeviceLimits.HOT_WAIT_MAX_MS. Every other rule still holds. */
    @Test
    fun aPhoneThatStaysHotStartsIfTheUserWantsIt() {
        val hot = phone8.with(6_000, heat = THERMAL_STATUS_SEVERE, powerSave = true)
        listOf(quick, base, small, accurate).forEach { assertTrue(RunCheck.mayInsist(it, RunVerdict.WAIT_UNTIL_COOLER)) }
        assertEquals(RunVerdict.START, RunCheck.decide(quick, hot, evenIfHot = true))
        assertEquals(RunVerdict.POWER_SAVE_MODE, RunCheck.decide(accurate, hot, evenIfHot = true))
        assertEquals(RunVerdict.TOO_LITTLE_MEMORY, RunCheck.decide(accurate, hot.copy(freeRam = 0), insisted = true, evenIfHot = true))
        assertEquals(2, RunCheck.threadsWhen(hot.thermalStatus, 3))
    }

    // --- Processor ---

    private fun threads(engine: RecognitionEngine, vararg khz: Long) =
        RunCheck.threads(WhisperDecoding.threadsFor(khz.toList()), khz.size, engine.maxThreads)

    private val fourEqual = LongArray(4) { 1_800_000 }
    private val twoAndFour = longArrayOf(2_200_000, 2_200_000, 1_500_000, 1_500_000, 1_500_000, 1_500_000)
    private val eightEqual = LongArray(8) { 1_800_000 }

    /** Snapdragon 8 Gen 2: one fastest, four fast and three slow cores. */
    private val fiveAndThree = longArrayOf(2_016_000, 2_016_000, 2_016_000, 2_803_200, 2_803_200, 2_803_200, 2_803_200, 3_187_200)

    @Test
    fun twoCoresStayFreeOnPhonesWithFourSixAndEight() {
        assertEquals(2, threads(RecognitionEngine.TINYASR, *fourEqual))
        assertEquals(2, threads(RecognitionEngine.WHISPER, *fourEqual))
        assertEquals(2, threads(RecognitionEngine.TINYASR, *twoAndFour))
        assertEquals(2, threads(RecognitionEngine.WHISPER, *twoAndFour))
        assertEquals(3, threads(RecognitionEngine.TINYASR, *eightEqual))
        assertEquals(6, threads(RecognitionEngine.WHISPER, *eightEqual))
        assertEquals(3, threads(RecognitionEngine.TINYASR, *fiveAndThree))
        assertEquals(5, threads(RecognitionEngine.WHISPER, *fiveAndThree))
    }

    @Test
    fun withoutCoreSpeedsTheNumberOfCoresStillCounts() {
        fun unknown(cores: Int) = RunCheck.threads(WhisperDecoding.threadsFor(emptyList()), cores, RecognitionEngine.WHISPER.maxThreads)
        assertEquals(listOf(1, 1, 2, 4, 4), listOf(1, 2, 4, 6, 8).map { unknown(it) })
    }

    @Test
    fun aWarmPhoneGetsHalfTheThreadsAndAlwaysOne() {
        fun warm(threads: Int) = RunCheck.threadsWhen(THERMAL_STATUS_MODERATE, threads)
        assertEquals(listOf(1, 1, 2, 2, 3, 3), (1..6).map { warm(it) })
        assertEquals(5, RunCheck.threadsWhen(THERMAL_STATUS_LIGHT, 5))
    }
}
