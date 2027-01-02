package dev.bitsbots.tldh.transcription

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Recognizers that outlived an earlier app process, in a made-up /proc. */
class LeftoverProcessesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val lib = File("lib").absoluteFile
    private val recognizers = listOf("libtinyasr_cli.so", "libcohere_cli.so").map { File(lib, it) }

    private fun process(id: String, vararg arguments: String) =
        File(folder.root, id).apply { mkdirs() }.resolve("cmdline").writeText(arguments.joinToString("") { "$it\u0000" })

    private fun ended() = mutableListOf<Int>().also { ended -> CliProcess.endLeftovers(recognizers, folder.root) { ended += it } }.sorted()

    @Test
    fun everyRecognizerThatIsStillRunningIsEnded() {
        process("4711", recognizers[0].path, "--pcm", "a")
        process("4712", recognizers[1].path, "--pcm", "b")
        process("4713", recognizers[1].path)
        assertEquals(listOf(4711, 4712, 4713), ended())
    }

    @Test
    fun theAppItselfAndOtherProgramsAreLeftAlone() {
        process("100", "dev.bitsbots.tldh")
        process("101", "logcat", recognizers[0].path)
        process("102", recognizers[0].path + ".old")
        process("103")
        process("self", recognizers[0].path)
        // Gone while the list is read.
        File(folder.root, "104").mkdirs()
        assertEquals(emptyList<Int>(), ended())
    }

    @Test
    fun withoutAnyProcessesToSeeNothingHappens() {
        CliProcess.endLeftovers(recognizers, File(folder.root, "missing")) { error("$it") }
    }
}
