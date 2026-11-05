package app.daftar.data.attachment

import java.io.InputStream

/** Supported document types (08 §2). Detection uses magic bytes, never the declared MIME alone. */
enum class DocumentMediaType(val mime: String) {
    JPEG("image/jpeg"), PNG("image/png"), WEBP("image/webp"), PDF("application/pdf");

    companion object {
        /** Identifies the type from the first bytes of the plaintext, or null if unsupported. */
        fun sniff(header: ByteArray): DocumentMediaType? {
            fun at(i: Int) = if (i < header.size) header[i].toInt() and 0xFF else -1
            return when {
                at(0) == 0xFF && at(1) == 0xD8 && at(2) == 0xFF -> JPEG
                at(0) == 0x89 && at(1) == 0x50 && at(2) == 0x4E && at(3) == 0x47 -> PNG
                at(0) == 'R'.code && at(1) == 'I'.code && at(2) == 'F'.code && at(3) == 'F'.code &&
                    at(8) == 'W'.code && at(9) == 'E'.code && at(10) == 'B'.code && at(11) == 'P'.code -> WEBP
                at(0) == '%'.code && at(1) == 'P'.code && at(2) == 'D'.code && at(3) == 'F'.code -> PDF
                else -> null
            }
        }
    }
}

/** Result of a readability check: the document can actually be rendered (not just has a header). */
sealed interface Readable {
    data class Yes(val pageCount: Int?) : Readable
    data object No : Readable
}

/** Decodes plaintext to prove it is a usable image/PDF. Android implementation: [AndroidReadabilityChecker]. */
fun interface ReadabilityChecker {
    fun check(type: DocumentMediaType, plaintext: () -> InputStream): Readable
}
