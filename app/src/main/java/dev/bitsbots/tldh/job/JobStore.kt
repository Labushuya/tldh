package dev.bitsbots.tldh.job

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/** tl;dh's own files could not be written, e.g. because the storage is full. */
class JobStorageException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** One recovered job and what the app should do with it. */
class Recovery(val record: JobRecord, val action: RecoveryAction)

/**
 * Jobs live in [root], one folder per voice note: a working copy of the audio (PCM), state.json and, while somebody
 * is correcting a place, draft.json.
 * Nothing here reads or writes the original audio; it is only decoded once, when the job starts.
 *
 * Blocking file access: call from Dispatchers.IO. [retire] is the one exception, a single rename
 * that takes the job out of the list so it cannot come back after a crash.
 */
class JobStore(
    private val root: File,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    fun dirOf(id: String): File = File(root, id)

    fun pcmFileOf(id: String): File = File(dirOf(id), PCM_NAME)

    /** Creates the job folder with its first state, or leaves nothing behind and throws. */
    fun create(origin: String, title: String, subtitle: String): JobRecord {
        root.mkdirs()
        val id = UUID.randomUUID().toString()
        if (!dirOf(id).mkdirs()) throw JobStorageException("Auftragsordner konnte nicht angelegt werden.")
        val record = JobRecord(id = id, status = JobStatus.PREPARING, createdAtMs = clock(), origin = origin, title = title, subtitle = subtitle)
        try {
            write(record)
        } catch (error: Exception) {
            discard(id)
            throw error
        }
        return record
    }

    /**
     * Atomic: written to a temporary file, synced, then renamed over state.json. Never creates the
     * job folder, so a job that was already ended cannot be brought back by a late write.
     */
    fun write(record: JobRecord) = write(record.id, STATE_NAME, JobCodec.encode(record))

    /** What somebody is typing right now. An empty [drafts] removes the file. */
    fun writeDrafts(id: String, drafts: Drafts) {
        val text = DraftCodec.encode(drafts)
        if (text != null) write(id, DRAFTS_NAME, text) else JobFileGuard.delete(dirOf(id), File(dirOf(id), DRAFTS_NAME))
    }

    /** Nothing if there is nothing, or if it cannot be read: what was typed is not worth losing the result for. */
    fun readDrafts(id: String): Drafts {
        val file = File(dirOf(id), DRAFTS_NAME)
        if (!file.isFile || file.length() > MAX_STATE_BYTES) return Drafts()
        return runCatching { DraftCodec.decode(whileHeld { file.readText(Charsets.UTF_8) }) }.getOrDefault(Drafts())
    }

    private fun write(id: String, name: String, text: String) {
        val dir = dirOf(id)
        if (!dir.isDirectory) throw JobStorageException("Auftrag ist bereits beendet.")
        val bytes = text.toByteArray(Charsets.UTF_8)
        // It would not be read again, and the last state that was stored is worth more than this one.
        if (bytes.size > MAX_STATE_BYTES) throw JobStorageException("Auftrag ist zu groß.")
        try {
            val tmp = File(dir, "$name.tmp").toPath()
            FileOutputStream(tmp.toFile()).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            val target = File(dir, name).toPath()
            whileHeld {
                try {
                    Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
                }
            }
        } catch (error: IOException) {
            throw JobStorageException("Auftrag konnte nicht gespeichert werden.", error)
        }
    }

    /**
     * Null for a missing, oversized, malformed or unknown state. Throws if the file cannot be read at the
     * moment: that says nothing about the job, so nobody may take it for a damaged one.
     */
    fun read(id: String): JobRecord? {
        val file = File(dirOf(id), STATE_NAME)
        if (!file.isFile || file.length() > MAX_STATE_BYTES) return null
        val record = JobCodec.decode(whileHeld { file.readText(Charsets.UTF_8) }) ?: return null
        return record.takeIf { it.id == id }
    }

    /**
     * Something else can hold a file for a moment, on a PC for example a virus scanner. Tries again for a
     * quarter of a second before that counts as an error.
     */
    private fun <T> whileHeld(access: () -> T): T {
        repeat(HELD_RETRIES) {
            try {
                return access()
            } catch (_: IOException) {
                Thread.sleep(HELD_WAIT_MS)
            }
        }
        return access()
    }

    /** True only if the working copy exists and has exactly the size recorded when it was completed. */
    fun pcmComplete(record: JobRecord): Boolean {
        val expected = record.pcmBytes ?: return false
        val file = pcmFileOf(record.id)
        return file.isFile && file.length() == expected
    }

    /**
     * Ends a job in one rename, so it is gone from the job list even if the app dies right after.
     * Returns false if the rename failed; the caller then deletes the folder with [discard].
     */
    fun retire(id: String): Boolean {
        val dir = dirOf(id)
        if (!dir.exists()) return true
        return dir.renameTo(File(root, "$TRASH_PREFIX$id-${UUID.randomUUID()}"))
    }

    /**
     * Before a run: removes what an earlier one left in the job folder because the app died, whichever
     * recognizer it was. Only the state and the working copy of the audio stay. Blocking.
     */
    fun removeRunFiles(id: String) {
        dirOf(id).listFiles().orEmpty()
            .filter { it.name !in setOf(PCM_NAME, STATE_NAME, STATE_TMP) }
            .forEach { JobFileGuard.delete(dirOf(id), it) }
    }

    /** The ids of all jobs, also of those whose state cannot be read. Blocking. */
    fun ids(): List<String> = root.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith(TRASH_PREFIX) }.map { it.name }

    /** Deletes a job folder through the guard. Blocking. */
    fun discard(id: String): Boolean = JobFileGuard.delete(root, dirOf(id))

    /** Deletes everything [retire] has taken out of the list. Blocking. */
    fun purgeRetired() {
        root.listFiles().orEmpty()
            .filter { it.name.startsWith(TRASH_PREFIX) }
            .forEach { JobFileGuard.delete(root, it) }
    }

    /**
     * Start-up: removes retired, unreadable and non-job entries, keeps only the newest job and
     * decides what to do with it. Throws without deleting a job if its state cannot be read at the
     * moment. Blocking.
     */
    fun recover(nowMs: Long): Recovery? {
        purgeRetired()
        val readable = mutableListOf<Pair<JobRecord, Boolean>>()
        root.listFiles().orEmpty().forEach { entry ->
            val record = try {
                if (entry.isDirectory) read(entry.name) else null
            } catch (unreadable: IOException) {
                // It stays for another try, but like every job not longer than a day.
                if (nowMs - entry.lastModified() < JobRecovery.MAX_AGE_MS) throw unreadable
                null
            }
            if (record == null) {
                JobFileGuard.delete(root, entry)
            } else {
                readable += record to pcmComplete(record)
            }
        }
        val (newest, newestComplete) = readable.maxByOrNull { it.first.createdAtMs } ?: return null
        readable.filter { it.first.id != newest.id }.forEach { discard(it.first.id) }
        val action = JobRecovery.decide(newest, newestComplete, nowMs)
        if (action is RecoveryAction.Discard) discard(newest.id)
        return Recovery(newest, action)
    }

    /** Removes folders from earlier app versions (tldh-session-*). Blocking. */
    fun wipeLegacySessions(roots: List<File>) {
        roots.forEach { legacyRoot ->
            legacyRoot.listFiles().orEmpty()
                .filter { it.isDirectory && it.name.startsWith(LEGACY_PREFIX) }
                .forEach { JobFileGuard.delete(legacyRoot, it) }
        }
    }

    companion object {
        const val PCM_NAME = "tldh-transcription-16k-mono.pcm"
        const val STATE_NAME = "state.json"
        private const val STATE_TMP = "$STATE_NAME.tmp"
        const val DRAFTS_NAME = "draft.json"
        private const val TRASH_PREFIX = ".trash-"
        private const val LEGACY_PREFIX = "tldh-session-"
        private const val MAX_STATE_BYTES = 2L * 1024L * 1024L
        private const val HELD_RETRIES = 5
        private const val HELD_WAIT_MS = 50L
    }
}
