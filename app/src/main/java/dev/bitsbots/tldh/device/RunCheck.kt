package dev.bitsbots.tldh.device

import dev.bitsbots.tldh.device.DeviceLimits.FREE_CORES
import dev.bitsbots.tldh.device.DeviceLimits.HOT
import dev.bitsbots.tldh.device.DeviceLimits.WARM

/** What a phone is good for, from its hardware alone. */
enum class DeviceTier(val label: String) {
    FULL("Voll"),
    BASE("Basis");

    companion object {
        fun of(hardware: Hardware): DeviceTier =
            if (hardware.arm64 && !hardware.lowRamDevice && hardware.totalRam >= DeviceLimits.FULL_TIER_MIN_RAM) FULL else BASE
    }
}

/** What a recognition asks of the phone. */
data class PhoneNeeds(
    /** At its peak, including the model. */
    val memory: Long,
    /** So small that only real scarcity stops it, see [DeviceLimits.SMALL_KEEPS_FREE]. */
    val small: Boolean = false,
    /** Only for phones of [DeviceTier.FULL]. */
    val fullTier: Boolean = false,
    /** Takes so much power that it starts in power saving mode only if the user says so. */
    val asksInPowerSaveMode: Boolean = false,
    /** The user may start it although memory is short: it was there before this check, nobody is locked out. */
    val triesAnyway: Boolean = false
)

enum class RunVerdict {
    START,

    /** Too hot: wait, then look again. */
    WAIT_UNTIL_COOLER,
    TOO_LITTLE_MEMORY,
    POWER_SAVE_MODE
}

/** Decides, right before a recognition starts, whether and how it may run. Pure rules; the numbers are in [DeviceLimits]. */
object RunCheck {
    /** False if this phone can never run it, whatever is free. */
    fun suits(needs: PhoneNeeds, tier: DeviceTier): Boolean = !needs.fullTier || tier == DeviceTier.FULL

    /**
     * @param insisted the user was told why it does not start and wants it anyway, see [mayInsist].
     * @param evenIfHot the same for a phone that did not cool down for a long time.
     */
    fun decide(needs: PhoneNeeds, state: PhoneState, insisted: Boolean = false, evenIfHot: Boolean = false): RunVerdict = when {
        state.thermalStatus >= HOT && !evenIfHot -> RunVerdict.WAIT_UNTIL_COOLER
        !hasMemoryFor(needs, state) && !(insisted && needs.triesAnyway) -> RunVerdict.TOO_LITTLE_MEMORY
        needs.asksInPowerSaveMode && state.powerSaveMode && !insisted -> RunVerdict.POWER_SAVE_MODE
        else -> RunVerdict.START
    }

    fun mayInsist(needs: PhoneNeeds, verdict: RunVerdict): Boolean = when (verdict) {
        RunVerdict.TOO_LITTLE_MEMORY -> needs.triesAnyway
        RunVerdict.POWER_SAVE_MODE, RunVerdict.WAIT_UNTIL_COOLER -> true
        RunVerdict.START -> false
    }

    private fun hasMemoryFor(needs: PhoneNeeds, state: PhoneState): Boolean {
        val left = state.freeRam - needs.memory
        return if (needs.small) {
            !state.lowMemory && left >= maxOf(state.lowMemoryLimit, DeviceLimits.SMALL_KEEPS_FREE)
        } else {
            !state.lowMemory && left >= DeviceLimits.LARGE_KEEPS_FREE && left >= state.totalRam * DeviceLimits.LARGE_KEEPS_FREE_SHARE
        }
    }

    /**
     * Threads on the fast cores, at most [max], and never so many that fewer than [FREE_CORES] cores are left.
     */
    fun threads(fastCores: Int, cores: Int, max: Int): Int = minOf(fastCores, max, cores - FREE_CORES).coerceAtLeast(1)

    /** A warm phone gets half the threads, rounded up. */
    fun threadsWhen(thermalStatus: Int, threads: Int): Int = if (thermalStatus >= WARM) (threads + 1) / 2 else threads
}
