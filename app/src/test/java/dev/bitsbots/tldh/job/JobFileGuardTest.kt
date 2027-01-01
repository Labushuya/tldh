package dev.bitsbots.tldh.job

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class JobFileGuardTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var root: File
    private lateinit var outside: File
    private lateinit var original: File
    private val originalBytes = byteArrayOf(1, 2, 3, 4, 5, 0, -1, 127)

    private fun setUp() {
        root = tmp.newFolder("jobs")
        outside = tmp.newFolder("messenger-media")
        original = File(outside, "VOICE-20270101.opus").apply { writeBytes(originalBytes) }
    }

    private fun jobDir(name: String = "job-1"): File = File(root, name).apply {
        mkdirs()
        File(this, "state.json").writeText("{}")
        File(this, "tldh-transcription-16k-mono.pcm").writeBytes(ByteArray(64))
    }

    private fun assertOriginalUntouched() {
        assertTrue(original.isFile)
        assertArrayEquals(originalBytes, original.readBytes())
    }

    @Test
    fun deletesAJobFolderInsideRoot() {
        setUp()
        val dir = jobDir()
        assertTrue(JobFileGuard.delete(root, dir))
        assertFalse(dir.exists())
        assertOriginalUntouched()
    }

    @Test
    fun deletesASingleFileInsideRoot() {
        setUp()
        val dir = jobDir()
        val pcm = File(dir, "tldh-transcription-16k-mono.pcm")
        assertTrue(JobFileGuard.delete(root, pcm))
        assertFalse(pcm.exists())
        assertTrue(dir.isDirectory)
    }

    @Test
    fun missingTargetCountsAsDone() {
        setUp()
        assertTrue(JobFileGuard.delete(root, File(root, "gibt-es-nicht")))
    }

    @Test
    fun refusesForeignPathAndLeavesOriginalIdentical() {
        setUp()
        assertFalse(JobFileGuard.delete(root, original))
        assertOriginalUntouched()
    }

    @Test
    fun refusesRootItself() {
        setUp()
        jobDir()
        assertFalse(JobFileGuard.delete(root, root))
        assertTrue(root.isDirectory)
    }

    @Test
    fun refusesDotDotTraversal() {
        setUp()
        val dir = jobDir()
        val sneaky = File(dir, "..${File.separator}..${File.separator}messenger-media${File.separator}VOICE-20270101.opus")
        assertFalse(JobFileGuard.delete(root, sneaky))
        assertOriginalUntouched()
        assertTrue(dir.isDirectory)
    }

    @Test
    fun refusesSymbolicLinkAsTargetAndKeepsLinkedFile() {
        setUp()
        val dir = jobDir()
        val link = File(dir, "link.opus")
        symlinkOrSkip(link.toPath(), original.toPath())
        assertFalse(JobFileGuard.delete(root, link))
        assertOriginalUntouched()
    }

    @Test
    fun linkInsideJobFolderIsRemovedWithoutTouchingItsTarget() {
        setUp()
        val dir = jobDir()
        symlinkOrSkip(File(dir, "link.opus").toPath(), original.toPath())
        assertTrue(JobFileGuard.delete(root, dir))
        assertFalse(dir.exists())
        assertOriginalUntouched()
    }

    @Test
    fun refusesWhenAJobFolderItselfIsALink() {
        setUp()
        val linkedDir = File(root, "linked-job")
        symlinkOrSkip(linkedDir.toPath(), outside.toPath())
        assertFalse(JobFileGuard.delete(root, linkedDir))
        assertTrue(outside.isDirectory)
        assertOriginalUntouched()
    }

    @Test
    fun refusesTargetBelowALinkedAncestor() {
        setUp()
        val realInside = tmp.newFolder("real-inside-root")
        val target = File(realInside, "x.pcm").apply { writeBytes(ByteArray(3)) }
        val linkDir = File(root, "via-link")
        symlinkOrSkip(linkDir.toPath(), realInside.toPath())
        assertFalse(JobFileGuard.delete(root, File(linkDir, "x.pcm")))
        assertTrue(target.isFile)
    }

    private fun symlinkOrSkip(link: java.nio.file.Path, target: java.nio.file.Path) {
        try {
            Files.createSymbolicLink(link, target)
        } catch (error: Exception) {
            // Windows needs Developer Mode or a privilege for symbolic links; CI runs on Linux.
            assumeNoException("symbolic links not available here", error)
        }
        assertEquals(true, Files.isSymbolicLink(link))
    }
}
