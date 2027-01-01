package dev.bitsbots.tldh.job

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/**
 * The only code in tl;dh that deletes data from voice notes (working copies, recognizer files, job
 * states). Recognition models and update downloads are deleted elsewhere. A target is removed only
 * if it lies strictly inside [root], is spelled without ".." and has no symbolic link on its way or
 * at its end. Links found inside a removed folder are removed as links and never followed, so
 * nothing outside [root] (for example the original audio in a messenger's media folder) can be
 * touched through them.
 *
 * Returns false when a request is refused, true when the target is gone afterwards.
 */
object JobFileGuard {
    fun delete(root: File, target: File): Boolean {
        val rootPath = root.toPath().toAbsolutePath().normalize()
        val targetPath = target.toPath().toAbsolutePath().normalize()
        if (target.toPath().any { it.toString() == ".." }) return false
        if (targetPath == rootPath || !targetPath.startsWith(rootPath)) return false
        if (!Files.exists(targetPath, LinkOption.NOFOLLOW_LINKS)) return true
        if (Files.isSymbolicLink(targetPath) || !hasNoLinksUpTo(targetPath, rootPath)) return false
        return try {
            val realRoot = rootPath.toRealPath()
            val realParent = targetPath.parent.toRealPath()
            if (!realParent.startsWith(realRoot)) return false
            Files.walkFileTree(targetPath, RemoveWithoutFollowing)
            !Files.exists(targetPath, LinkOption.NOFOLLOW_LINKS)
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    private fun hasNoLinksUpTo(target: Path, root: Path): Boolean {
        var ancestor: Path? = target.parent
        while (ancestor != null && ancestor != root) {
            if (Files.isSymbolicLink(ancestor)) return false
            ancestor = ancestor.parent
        }
        return ancestor == root
    }

    /** Walks without FOLLOW_LINKS: a link is reported as a file and its own entry is removed. */
    internal object RemoveWithoutFollowing : SimpleFileVisitor<Path>() {
        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
            Files.deleteIfExists(file)
            return FileVisitResult.CONTINUE
        }

        /** Gone between listing and visiting, e.g. because two clean-ups overlap: nothing left to do. */
        override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
            if (exc is NoSuchFileException) return FileVisitResult.CONTINUE
            throw exc
        }

        override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
            if (exc != null) throw exc
            Files.deleteIfExists(dir)
            return FileVisitResult.CONTINUE
        }
    }
}
