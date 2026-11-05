package app.daftar.data.attachment

import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID

/**
 * Proves an image decodes (bounds only — no full bitmap in memory) or a PDF opens with at least
 * one page. PdfRenderer needs a seekable file, so the plaintext is written briefly to
 * `cache/render/` and deleted in `finally` (06 T-12); stale files are also cleared at start-up.
 */
class AndroidReadabilityChecker(private val renderCacheDir: File) : ReadabilityChecker {

    override fun check(type: DocumentMediaType, plaintext: () -> InputStream): Readable = try {
        when (type) {
            DocumentMediaType.PDF -> checkPdf(plaintext)
            else -> {
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                plaintext().use { BitmapFactory.decodeStream(it, null, options) }
                if (options.outWidth > 0 && options.outHeight > 0) Readable.Yes(pageCount = null) else Readable.No
            }
        }
    } catch (e: IOException) {
        Readable.No
    } catch (e: SecurityException) {
        Readable.No
    } catch (e: IllegalArgumentException) {
        Readable.No
    }

    private fun checkPdf(plaintext: () -> InputStream): Readable {
        renderCacheDir.mkdirs()
        val temp = File(renderCacheDir, "${UUID.randomUUID()}.pdf")
        try {
            plaintext().use { input -> temp.outputStream().use { input.copyTo(it) } }
            ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                PdfRenderer(fd).use { renderer ->
                    return if (renderer.pageCount > 0) Readable.Yes(renderer.pageCount) else Readable.No
                }
            }
        } finally {
            temp.delete()
        }
    }

    /** Removes render temp files left by a crash (called at start-up). */
    fun clearStale() {
        renderCacheDir.listFiles()?.forEach { it.delete() }
    }
}
