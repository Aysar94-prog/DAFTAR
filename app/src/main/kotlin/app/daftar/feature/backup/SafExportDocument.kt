package app.daftar.feature.backup

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean

/** Owns unstable provider clients for the entire descriptor lifetime. A crashing SAF provider
 * must report an I/O failure, rather than make Android kill our process as a stable dependent.
 */
internal class SafExportDocument(private val resolver: ContentResolver, private val uri: Uri) {
    fun openOutput(): OutputStream {
        val client = resolver.acquireUnstableContentProviderClient(uri) ?: throw IOException("provider unavailable")
        try {
            val descriptor = client.openFile(uri, "wt", null) ?: throw IOException("destination unavailable")
            val stream = ParcelFileDescriptor.AutoCloseOutputStream(descriptor)
            return object : OutputStream() {
                private val closed = AtomicBoolean(false)
                override fun write(value: Int) = stream.write(value)
                override fun write(bytes: ByteArray, offset: Int, length: Int) = stream.write(bytes, offset, length)
                override fun flush() = stream.flush()
                override fun close() {
                    if (closed.compareAndSet(false, true)) try { stream.close() } finally { client.close() }
                }
            }
        } catch (e: Exception) { client.close(); throw e }
    }
    fun openInput(): InputStream {
        val client = resolver.acquireUnstableContentProviderClient(uri) ?: throw IOException("provider unavailable")
        try {
            val descriptor = client.openFile(uri, "r", null) ?: throw IOException("destination unavailable")
            return object : FilterInputStream(ParcelFileDescriptor.AutoCloseInputStream(descriptor)) {
                private val closed = AtomicBoolean(false)
                override fun close() {
                    if (closed.compareAndSet(false, true)) try { super.close() } finally { client.close() }
                }
            }
        } catch (e: Exception) { client.close(); throw e }
    }
    fun displayName(): String? = resolver.acquireUnstableContentProviderClient(uri)?.use { client ->
        client.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }
}
