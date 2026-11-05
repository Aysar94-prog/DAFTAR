package app.daftar.data.backup

import java.io.ByteArrayInputStream
import java.io.InputStream

/**
 * InputStream that concatenates a leading byte array and a following InputStream.
 * Useful for presenting the full content of a backup file after parsing the header without
 * requiring a seekable stream.
 */
class ChainedInputStream(private val first: ByteArray, private val rest: InputStream) : InputStream() {
    private val firstStream = ByteArrayInputStream(first)

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        // Try to read from firstStream first
        val nFirst = firstStream.read(b, off, len)
        if (nFirst > 0) return nFirst
        // firstStream is exhausted; read from rest
        return rest.read(b, off, len)
    }

    override fun read(): Int {
        val b = firstStream.read()
        if (b != -1) return b
        return rest.read()
    }

    override fun close() {
        firstStream.close()
        rest.close()
    }
}