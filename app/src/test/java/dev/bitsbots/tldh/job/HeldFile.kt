package dev.bitsbots.tldh.job

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile

/**
 * Makes [file] unreadable until it is closed: by taking away the permission (Linux, macOS) and with a lock,
 * which only Windows enforces.
 */
class HeldFile(private val file: File) : Closeable {
    private val access = RandomAccessFile(file, "rw")

    init {
        access.channel.lock()
        file.setReadable(false)
        check(runCatching { file.readBytes() }.isFailure) { "$file is still readable; do the tests run as root?" }
    }

    override fun close() {
        file.setReadable(true)
        access.close()
    }
}
