package dev.bitsbots.tldh.device

import android.os.PowerManager

/**
 * Every limit that decides what tl;dh does on which phone, in one place. Unless a comment says "measured", a
 * limit is reasoned: check it on real phones and change it here.
 *
 * The idea behind all of them: what counts is what is free at the moment, not the data sheet. Android, its
 * user interface and the other apps always keep enough for themselves.
 */
object DeviceLimits {
    private const val MB = 1024L * 1024L
    private const val GB = 1024L * MB

    // --- What kind of phone ---

    /**
     * "Voll" means a phone sold with 6 GB or more. Android reports less, because the kernel, the modem and the
     * graphics keep a part: assumed are about 5.3 to 5.8 GB of 6, and 3.5 to 3.9 of 4. This lies between the two.
     */
    const val FULL_TIER_MIN_RAM = 5L * GB

    // --- Memory ---

    /** About what a recognition takes at its peak, measured. */
    const val TINYASR_MEMORY = 150L * MB
    const val WHISPER_BASE_MEMORY = 285L * MB
    const val WHISPER_SMALL_MEMORY = 490L * MB

    /** "Genau" (Cohere). Measured at about 645 MB, a good half of it the model file, which Android can page out. */
    val ACCURATE_NEEDS = PhoneNeeds(memory = 650L * MB, fullTier = true, asksInPowerSaveMode = true)

    /**
     * What must stay free once a large recognition is loaded: both of these. Generous on purpose, so that
     * Android does not have to end the apps in the background, or slow down the one in front, to make room. The
     * share counts on phones with more than 7.5 GB: there more apps stay open.
     */
    const val LARGE_KEEPS_FREE = 1_536L * MB
    const val LARGE_KEEPS_FREE_SHARE = 0.20

    /**
     * TinyASR is smaller than most apps and done in seconds, so it only waits for real scarcity: Android says so
     * itself, or would after loading it. Android's own limit differs from phone to phone; where it is very low or
     * missing, this much has to stay free.
     */
    const val SMALL_KEEPS_FREE = 200L * MB

    // --- Processor ---

    /** Cores that never get a thread, so that scrolling, calls and other apps have somewhere to run. */
    const val FREE_CORES = 2

    /** Measured with a note of 4:46 min: 2 threads took 8 s, 5 threads 6 s. More only makes the phone warm. */
    const val TINYASR_MAX_THREADS = 3

    /** Measured with the same note: 33 to 43 s with 5 threads, 68 s with 6 and 87 s with 4, each on another phone. */
    const val COHERE_MAX_THREADS = 6

    /** As before: Whisper gains from every fast core, up to this many. */
    const val WHISPER_MAX_THREADS = 6

    /** A core counts as fast from this share of the highest clock on. Threads on slow cores hold up the others. */
    const val FAST_CORE_SHARE = 0.7

    const val MIN_THREADS = 2

    /** If the phone does not say how fast its cores are. */
    const val DEFAULT_THREADS = 4

    /**
     * Nice value of the recognizer's process; the app and its user interface run at 0 or below. Steps behind
     * them if there is not enough for both, without losing speed otherwise. It must stay below 10
     * ([android.os.Process.THREAD_PRIORITY_BACKGROUND]): from there on, Android 10 also puts a thread into the
     * background group (Android 16 no longer does), and many phones keep that group on their slow cores.
     */
    const val RECOGNIZER_NICE = 5

    // --- Heat, as Android rates it ---

    /** From here on with half the threads. "Moderate": Android slows the phone down a little, hardly noticeable. */
    const val WARM = PowerManager.THERMAL_STATUS_MODERATE

    /** From here on a new run waits. "Severe": Android slows the phone down so much that the user feels it. */
    const val HOT = PowerManager.THERMAL_STATUS_SEVERE

    /** Android tells when the phone cools down. In case that gets lost, a waiting run also looks by itself. */
    const val LOOK_AGAIN_MS = 30_000L

    /** A phone that is still hot after this time stays so for another reason (sun, charging, a game): then the user decides. */
    const val HOT_WAIT_MAX_MS = 15L * 60_000L

    // --- Download ---

    /** On mobile data or a hotspot, a download from this size on starts only after an explicit yes. */
    const val ASK_ON_METERED_FROM_BYTES = 100_000_000L

    // --- Self-test after loading a recognition ---

    /** The sentence is played this often: long enough to measure the speed, short enough to wait for. */
    const val TEST_REPEATS = 3
    const val TEST_PAUSE_MS = 500L

    /** How many of its four main words must be understood. One can be misheard. */
    const val TEST_MIN_WORDS = 3

    /** A waiting voice note starts after this time at the latest. The test then ends without a verdict. */
    const val TEST_MAX_MS_WITH_VOICE_NOTE = 8_000L

    /**
     * Without one there is more time. Whisper works on 30 s at once, so reaching this means at least two minutes
     * for one minute of audio: too slow to be of use.
     */
    const val TEST_MAX_MS = 60_000L

    /** A real voice note measures better than the test, if it is at least this long. */
    const val MEASURE_FROM_AUDIO_MS = 30_000L
}
