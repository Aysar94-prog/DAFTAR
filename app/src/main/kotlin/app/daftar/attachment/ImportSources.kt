package app.daftar.attachment

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import java.io.File
import java.io.InputStream
import java.util.UUID

/**
 * Reads a picker/gallery content [Uri] exactly once as an import source (08 §1.1). The URI is a
 * temporary input: it is never stored, and no persistable permission is taken.
 */
class ContentSource(private val resolver: ContentResolver, private val uri: Uri) {
    /** Size reported by the provider, if any (used only for the up-front space/size check). */
    val declaredSize: Long? = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
        }
    }.getOrNull()

    val declaredMediaType: String? = runCatching { resolver.getType(uri) }.getOrNull()

    fun open(): InputStream? = resolver.openInputStream(uri)
}

/**
 * Camera capture target (ADR-017): `TakePicture` writes into a private file under
 * `files/attachments/capture/` exposed only through this app's FileProvider. The plaintext file
 * exists for seconds — the caller deletes it right after import; start-up recovery removes
 * leftovers older than 10 minutes (07 §3).
 */
class CaptureTarget private constructor(val file: File, val uri: Uri) {
    fun delete() = file.delete()

    companion object {
        fun create(context: Context): CaptureTarget {
            val dir = File(context.filesDir, "attachments/capture").also { it.mkdirs() }
            val file = File(dir, "${UUID.randomUUID()}.jpg")
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
            return CaptureTarget(file, uri)
        }
    }
}
