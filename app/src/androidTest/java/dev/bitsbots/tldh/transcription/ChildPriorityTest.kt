package dev.bitsbots.tldh.transcription

import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.bitsbots.tldh.device.DeviceLimits
import dev.bitsbots.tldh.engine.PerformanceProbe
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.FutureTask

/**
 * On a real Android: a recognizer's process steps behind the app with all its threads, but stays in the app's
 * CPU group. Only a device can show this; on a computer Android's process functions do nothing.
 */
@RunWith(AndroidJUnit4::class)
class ChildPriorityTest {
    /** Nice values of all threads of a process. */
    private fun nice(pid: Int): Set<Int?> = File("/proc/$pid/task").listFiles()!!
        .map { ProcStat.parse(File(it, "stat").readText())!!.nice }.toSet()

    private fun group(pid: String) = File("/proc/$pid/cpuset").readText().trim()

    /** Starts a process that only waits, and hands over its id. */
    private fun <T> withChild(start: (ProcessBuilder) -> java.lang.Process, look: (Int) -> T): T {
        val program = File("/system/bin/cat")
        val child = start(ProcessBuilder(program.path))
        try {
            return look(PerformanceProbe.pidOf(child, program)!!)
        } finally {
            child.destroy()
        }
    }

    @Test
    fun theChildTakesOverTheNiceValueAndStaysInTheGroup() {
        val before = Process.getThreadPriority(Process.myTid())
        withChild({ CliProcess.startBehindTheApp(it) }) { pid ->
            assertEquals(setOf<Int?>(DeviceLimits.RECOGNIZER_NICE), nice(pid))
            assertEquals(group("self"), group("$pid"))
        }
        assertEquals("The calling thread keeps its own", before, Process.getThreadPriority(Process.myTid()))
    }

    /** The reason for the thread of its own: what counts is the thread that starts the process. */
    @Test
    fun theStartingThreadDecidesNotTheApp() {
        val result = FutureTask {
            Process.setThreadPriority(3)
            withChild({ it.start() }) { pid -> nice(pid) }
        }
        Thread(result).start()
        assertEquals(setOf<Int?>(3), result.get())
    }
}
