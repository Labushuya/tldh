package dev.bitsbots.tldh.device

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.os.PowerManager
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/** What does not change: the hardware. */
data class Hardware(
    /** As Android reports it, less than the phone was sold with. */
    val totalRam: Long,
    val arm64: Boolean,
    /** The maker built it with very little memory and told Android so. */
    val lowRamDevice: Boolean,
    val cores: Int
) {
    /** The size on the box: the next one above what Android reports. */
    val soldWithGb: Int get() = RAM_SIZES_GB.firstOrNull { totalRam <= it * GB } ?: ((totalRam + GB - 1) / GB).toInt()

    private companion object {
        const val GB = 1024L * 1024L * 1024L
        val RAM_SIZES_GB = listOf(1, 2, 3, 4, 6, 8, 12, 16, 18, 24)
    }
}

/** What the phone has left at this moment. */
data class PhoneState(
    val totalRam: Long,
    /** What apps can still get, including what Android would take back from its caches. */
    val freeRam: Long,
    /** Android itself says that memory is short and ends apps in the background. */
    val lowMemory: Boolean,
    /** Below this, Android considers memory short. */
    val lowMemoryLimit: Long,
    /** One of PowerManager.THERMAL_STATUS_*; 0 if it is cool or the phone does not say. */
    val thermalStatus: Int,
    val powerSaveMode: Boolean
)

/** Reads hardware and current state. Needs no permission that Android asks the user for, and no network. */
class Phone(context: Context) {
    private val activityManager = context.getSystemService(ActivityManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    val hardware = Hardware(
        totalRam = memory().totalMem,
        arm64 = "arm64-v8a" in Build.SUPPORTED_ABIS,
        lowRamDevice = activityManager.isLowRamDevice,
        cores = countCores()
    )

    fun state(): PhoneState {
        val memory = memory()
        return PhoneState(
            totalRam = memory.totalMem,
            freeRam = memory.availMem,
            lowMemory = memory.lowMemory,
            lowMemoryLimit = memory.threshold,
            thermalStatus = power.currentThermalStatus,
            powerSaveMode = power.isPowerSaveMode
        )
    }

    /** Mobile data, a hotspot, or a Wi-Fi the user has marked as limited. */
    val onMeteredNetwork: Boolean get() = connectivity.activeNetwork != null && connectivity.isActiveNetworkMetered

    /** Returns once the phone is no longer hot, at once if it is not. */
    suspend fun awaitNotHot() {
        while (power.currentThermalStatus >= DeviceLimits.HOT) {
            withTimeoutOrNull(DeviceLimits.LOOK_AGAIN_MS) { thermalStatus().first { it < DeviceLimits.HOT } }
        }
    }

    private fun thermalStatus(): Flow<Int> = callbackFlow {
        val listener = PowerManager.OnThermalStatusChangedListener { trySendBlocking(it) }
        // Android reports the current status right after this, then every change.
        power.addThermalStatusListener(listener)
        awaitClose { power.removeThermalStatusListener(listener) }
    }.conflate()

    private fun memory() = ActivityManager.MemoryInfo().also { activityManager.getMemoryInfo(it) }

    /** All cores the phone has. The runtime only knows those that are allowed or awake right now. */
    private fun countCores(): Int = maxOf(
        File("/sys/devices/system/cpu").listFiles { file -> file.name.matches(Regex("cpu\\d+")) }.orEmpty().size,
        Runtime.getRuntime().availableProcessors()
    )
}
