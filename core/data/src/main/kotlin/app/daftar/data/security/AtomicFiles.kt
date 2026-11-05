package app.daftar.data.security

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Crash-safe small-file writes (PIN verifier, wrapped keys): write to a temp file in the same
 * directory, fsync, then atomically rename over the target. A reader sees either the old or the new
 * content, never a partial file. Pure JVM so it is unit-testable.
 */
object AtomicFiles {

    fun write(target: File, bytes: ByteArray): SecureResult<Unit> = try {
        val dir = target.absoluteFile.parentFile ?: throw IOException("no parent")
        if (!dir.exists() && !dir.mkdirs()) throw IOException("mkdirs")
        val temp = File.createTempFile(".${target.name}.", ".tmp", dir)
        try {
            FileOutputStream(temp).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            try {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (e: AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            if (temp.exists()) temp.delete()
        }
        SecureResult.Success(Unit)
    } catch (e: IOException) {
        SecureResult.Failure(SecureStorageError.IO_FAILURE)
    }

    fun read(target: File): SecureResult<ByteArray?> = try {
        SecureResult.Success(if (target.exists()) target.readBytes() else null)
    } catch (e: IOException) {
        SecureResult.Failure(SecureStorageError.IO_FAILURE)
    }

    /** Removes temp files left behind by a write interrupted before its rename. */
    fun cleanupStaleTemps(dir: File) {
        dir.listFiles { f -> f.name.startsWith(".") && f.name.endsWith(".tmp") }?.forEach { it.delete() }
    }
}
