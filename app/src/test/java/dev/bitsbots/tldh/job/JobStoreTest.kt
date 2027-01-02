package dev.bitsbots.tldh.job

import dev.bitsbots.tldh.analysis.TextPlace
import dev.bitsbots.tldh.analysis.WordRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread

class JobStoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private var now = 1_800_000_000_000L
    private val hour = 60L * 60L * 1000L
    private lateinit var root: File
    private lateinit var store: JobStore

    private fun setUp() {
        root = File(tmp.root, "jobs")
        store = JobStore(root) { now }
    }

    private fun meta() = JobMeta("VOICE.opus", 10L, "audio/ogg", "opus", 4_000L, "OGG_OPUS", emptyList())

    /** Creates a job as the engine does: folder, working copy, then READY. */
    private fun readyJob(bytes: Int = 320, createdAt: Long = now): JobRecord {
        val created = store.create("SHARE", "Sprachnachricht", "VOICE.opus")
        File(store.dirOf(created.id), JobStore.PCM_NAME).writeBytes(ByteArray(bytes))
        val ready = created.copy(status = JobStatus.READY, meta = meta(), pcmBytes = bytes.toLong(), createdAtMs = createdAt)
        store.write(ready)
        return ready
    }

    @Test
    fun writeAndReadRoundTrip() {
        setUp()
        val record = readyJob()
        assertEquals(record, store.read(record.id))
        assertTrue(store.pcmComplete(record))
    }

    @Test
    fun failedCreateLeavesNoFolderBehind() {
        setUp()
        // The clock is read between creating the folder and storing the state; a folder in the place of
        // the temporary file makes storing fail, like a full disk.
        val failing = JobStore(root) {
            File(root.listFiles()!!.single(), "state.json.tmp").mkdirs()
            now
        }
        try {
            failing.create("SHARE", "t", "s")
            fail("create must fail")
        } catch (_: JobStorageException) {
            // expected
        }
        assertEquals(emptyList<String>(), root.list()!!.toList())
    }

    /** A file larger than that is not read again, so the last one that is must stay. */
    @Test
    fun aStateThatIsTooLargeDoesNotReplaceTheLastOne() {
        setUp()
        val record = readyJob()
        try {
            store.write(record.copy(title = "x".repeat(2 * 1024 * 1024)))
            fail("must not be written")
        } catch (_: JobStorageException) {
            // expected
        }
        assertEquals(record, store.read(record.id))
    }

    @Test
    fun whatIsBeingTypedHasAFileOfItsOwnThatGoesWhenItIsDone() {
        setUp()
        val record = readyJob()
        assertEquals(Drafts(), store.readDrafts(record.id))
        val drafts = Drafts(quick = Draft(TextPlace(WordRange(1, 2), null), typed = "fünf"))
        store.writeDrafts(record.id, drafts)
        assertEquals(drafts, store.readDrafts(record.id))
        store.writeDrafts(record.id, Drafts())
        assertFalse(File(store.dirOf(record.id), JobStore.DRAFTS_NAME).exists())
        assertEquals(record, store.read(record.id))
        // It never brings back a job that has ended.
        assertTrue(store.retire(record.id))
        try {
            store.writeDrafts(record.id, drafts)
            fail("must not be written")
        } catch (_: JobStorageException) {
            // expected
        }
        assertFalse(store.dirOf(record.id).exists())
    }

    @Test
    fun leftoverTemporaryFileDoesNotBreakReading() {
        setUp()
        val record = readyJob()
        File(store.dirOf(record.id), "state.json.tmp").writeText("{ half written")
        assertEquals(record, store.read(record.id))
    }

    @Test
    fun corruptStateIsReadAsNullAndRecoveryDeletesTheFolder() {
        setUp()
        val record = readyJob()
        File(store.dirOf(record.id), JobStore.STATE_NAME).writeText("garbage")
        assertNull(store.read(record.id))
        assertNull(store.recover(now))
        assertFalse(store.dirOf(record.id).exists())
    }

    /** Runs [action] and lets go of [held] only after a moment. */
    private fun <T> releasedAfter(ms: Long, held: () -> Unit, action: () -> T): T {
        val release = thread { Thread.sleep(ms); held() }
        return action().also { release.join() }
    }

    @Test
    fun aStateThatIsHeldForAMomentIsReadAndWrittenAnyway() {
        setUp()
        val record = readyJob()
        val state = File(store.dirOf(record.id), JobStore.STATE_NAME)
        val held = HeldFile(state)
        assertEquals(record, releasedAfter(80, { held.close() }) { store.read(record.id) })

        // Nothing can replace a folder that is not empty.
        assertTrue(state.delete())
        File(state, "in the way").apply { mkdirs() }
        releasedAfter(80, { state.deleteRecursively() }) { store.write(record.copy(attempts = 1)) }
        assertEquals(1, store.read(record.id)!!.attempts)
    }

    @Test
    fun aStateThatCannotBeReadIsNotTakenForADamagedOne() {
        setUp()
        val record = readyJob()
        assertTrue(store.dirOf(record.id).setLastModified(now))
        HeldFile(File(store.dirOf(record.id), JobStore.STATE_NAME)).use {
            try {
                store.recover(now)
                fail("recover must say that it could not read the job")
            } catch (_: IOException) {
                // expected
            }
            assertEquals(listOf(record.id), store.ids())
        }
        assertEquals(record, store.recover(now)!!.record)
    }

    @Test
    fun aStateThatCannotBeReadForADayIsDeleted() {
        setUp()
        val record = readyJob()
        val dir = store.dirOf(record.id)
        HeldFile(File(dir, JobStore.STATE_NAME)).use {
            assertTrue(dir.setLastModified(now - 24 * hour))
            assertNull(store.recover(now))
        }
        // Windows does not delete a file that is in use.
        if (!System.getProperty("os.name").orEmpty().startsWith("Windows")) assertFalse(dir.exists())
    }

    @Test
    fun stateOfAnotherJobIsRejected() {
        setUp()
        val a = readyJob()
        val b = readyJob()
        File(store.dirOf(b.id), JobStore.STATE_NAME).writeBytes(store.dirOf(a.id).resolve(JobStore.STATE_NAME).readBytes())
        assertNull(store.read(b.id))
    }

    @Test
    fun incompletePcmIsNotComplete() {
        setUp()
        val record = readyJob(bytes = 320)
        File(store.dirOf(record.id), JobStore.PCM_NAME).writeBytes(ByteArray(100))
        assertFalse(store.pcmComplete(record))
    }

    @Test
    fun writeNeverRecreatesAnEndedJob() {
        setUp()
        val record = readyJob()
        assertTrue(store.retire(record.id))
        try {
            store.write(record.copy(status = JobStatus.DONE))
            fail("write after retire must fail")
        } catch (_: IOException) {
            // expected: a late write from a cancelled run must not bring the job back
        }
        assertFalse(store.dirOf(record.id).exists())
    }

    @Test
    fun retiredJobIsGoneAfterPurge() {
        setUp()
        val record = readyJob()
        assertTrue(store.retire(record.id))
        assertNull(store.read(record.id))
        store.purgeRetired()
        assertEquals(emptyList<String>(), root.list()!!.toList())
    }

    @Test
    fun recoverKeepsOnlyTheNewestJob() {
        setUp()
        val older = readyJob(createdAt = now - hour)
        val newer = readyJob(createdAt = now)
        val recovered = store.recover(now)!!
        assertEquals(newer.id, recovered.record.id)
        assertFalse(store.dirOf(older.id).exists())
        assertTrue(store.dirOf(newer.id).isDirectory)
    }

    @Test
    fun recoverRestoresReadyJobForResume() {
        setUp()
        val record = readyJob()
        val recovered = store.recover(now)!!
        assertEquals(RecoveryAction.Resume, recovered.action)
        assertEquals(record, recovered.record)
    }

    @Test
    fun recoverDropsIncompleteJobWithReason() {
        setUp()
        val created = store.create("SHARE", "t", "s")
        File(store.dirOf(created.id), JobStore.PCM_NAME).writeBytes(ByteArray(10))
        val recovered = store.recover(now)!!
        assertEquals(RecoveryAction.Discard(DiscardReason.INCOMPLETE), recovered.action)
        assertFalse(store.dirOf(created.id).exists())
    }

    @Test
    fun recoverDropsExpiredJobAfter24Hours() {
        setUp()
        val record = readyJob(createdAt = now)
        now += 24 * hour
        val recovered = store.recover(now)!!
        assertEquals(RecoveryAction.Discard(DiscardReason.EXPIRED), recovered.action)
        assertFalse(store.dirOf(record.id).exists())
        assertNull(store.recover(now))
    }

    @Test
    fun recoverRemovesStrayFilesAndRetiredFolders() {
        setUp()
        root.mkdirs()
        File(root, "stray.txt").writeText("x")
        val retired = readyJob()
        store.retire(retired.id)
        assertNull(store.recover(now))
        assertEquals(emptyList<String>(), root.list()!!.toList())
    }

    @Test
    fun legacySessionFoldersAreRemovedAndOtherFoldersKept() {
        setUp()
        val cache = tmp.newFolder("cache")
        val legacy = File(cache, "tldh-session-1234").apply { mkdirs(); File(this, "audio.opus").writeText("x") }
        val other = File(cache, "glide-cache").apply { mkdirs() }
        store.wipeLegacySessions(listOf(cache))
        assertFalse(legacy.exists())
        assertTrue(other.isDirectory)
    }

    @Test
    fun attemptsAreCountedInTheStoredState() {
        setUp()
        val record = readyJob()
        store.write(record.copy(status = JobStatus.TRANSCRIBING, attempts = record.attempts + 1))
        assertEquals(1, store.read(record.id)!!.attempts)
        assertEquals(RecoveryAction.Resume, store.recover(now)!!.action)
    }
}
