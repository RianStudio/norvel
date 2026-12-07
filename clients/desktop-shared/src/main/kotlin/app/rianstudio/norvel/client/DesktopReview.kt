package app.rianstudio.norvel.client

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.ConcurrentHashMap

internal class DesktopReview(file: Path = reviewFile()) {
    private val file = file.toAbsolutePath().normalize()

    companion object {
        fun accountDevice(id: java.util.UUID) = DesktopReview(reviewFile().resolveSibling("account-memory").resolve(id.toString()))
    }

    fun isRequired(): Boolean = try {
        val attributes = Files.readAttributes(file, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        !attributes.isRegularFile || attributes.size() != 0L
    } catch (_: NoSuchFileException) {
        false
    } catch (_: IOException) {
        true
    } catch (_: SecurityException) {
        true
    }

    fun open(): Handle {
        if (!openMarkers.add(file)) throw IOException("Review marker is in use")
        try {
            Files.createDirectories(file.parent)
            try {
                if (!Files.readAttributes(file, BasicFileAttributes::class.java, NOFOLLOW_LINKS).isRegularFile) {
                    throw IOException("Invalid review marker")
                }
            } catch (_: NoSuchFileException) {
                // A missing marker starts in the clear state.
            }
            val channel = FileChannel.open(file, CREATE, READ, WRITE, NOFOLLOW_LINKS)
            try {
                if (channel.tryLock() == null) throw IOException("Review marker is in use")
                return Handle(file, channel)
            } catch (failure: Exception) {
                channel.close()
                if (failure is OverlappingFileLockException) throw IOException("Review marker is in use", failure)
                throw failure
            }
        } catch (failure: Exception) {
            openMarkers.remove(file)
            throw failure
        }
    }

    internal class Handle(private val file: Path, private val channel: FileChannel) : AutoCloseable {
        fun isRequired() = channel.size() != 0L

        fun record() {
            val written = channel.write(ByteBuffer.wrap(byteArrayOf(1)), 0)
            if (written != 1) throw IOException("Incomplete review marker")
            channel.force(true)
        }

        fun clear() {
            channel.truncate(0)
            channel.force(true)
        }

        @Synchronized
        override fun close() {
            if (!channel.isOpen) return
            try {
                channel.close()
            } finally {
                openMarkers.remove(file)
            }
        }
    }
}

// Avoid opening a second descriptor for the same lock from this JVM.
private val openMarkers = ConcurrentHashMap.newKeySet<Path>()

private fun reviewFile(): Path {
    val home = Path.of(System.getProperty("user.home"))
    val windows = System.getProperty("os.name").startsWith("Windows")
    val variable = if (windows) "LOCALAPPDATA" else "XDG_STATE_HOME"
    val directory = System.getenv(variable)?.takeIf(String::isNotBlank)?.let(Path::of)?.takeIf(Path::isAbsolute)
        ?: if (windows) home.resolve("AppData/Local") else home.resolve(".local/state")
    return directory.resolve("norvel").resolve("memory-review")
}
