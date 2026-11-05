package app.daftar.data.ocr

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** OCR.space Engine 3 fallback. Receives only field crops, never the full cheque. */
@Singleton
class OcrSpaceFallback @Inject constructor(private val settings: OcrSpaceSettingsStore) {
    fun isEnabled(): Boolean = settings.read().let { it.enabled && it.configured }

    suspend fun recognizeAmount(amountCrop: Bitmap): String? = recognizeCrop(amountCrop, "amount.jpg", ::parseAmount)

    suspend fun recognizeDate(dateCrop: Bitmap): String? = recognizeCrop(dateCrop, "date.jpg", ::parseDate)

    private suspend fun recognizeCrop(crop: Bitmap, filename: String, parse: (String) -> String?): String? = withContext(Dispatchers.IO) {
        val config = settings.read()
        val key = config.apiKey?.takeIf { config.enabled && it.isNotBlank() } ?: return@withContext null
        val image = encodeCrop(crop) ?: return@withContext null
        val boundary = "DaftarOCR${System.nanoTime()}"
        var connection: HttpURLConnection? = null
        var requestBody: ByteArray? = null
        try {
            connection = (URL(ENDPOINT).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                doOutput = true
                instanceFollowRedirects = false
                setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
                setRequestProperty("apikey", key)
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Cache-Control", "no-store")
            }
            val body = multipartBody(boundary, image, filename)
            requestBody = body
            connection.outputStream.use { it.write(body) }
            if (connection.responseCode !in 200..299) return@withContext null
            val response = connection.inputStream.bufferedReader(StandardCharsets.UTF_8).use { reader ->
                val body = CharArray(MAX_RESPONSE_CHARS)
                val count = reader.read(body)
                if (count <= 0) "" else String(body, 0, count)
            }
            parse(response)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
            requestBody?.fill(0)
            image.fill(0)
        }
    }

    private fun encodeCrop(bitmap: Bitmap): ByteArray? = ByteArrayOutputStream().use { output ->
        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 92, output)) null else output.toByteArray()
    }

    internal companion object {
        const val ENDPOINT = "https://api.ocr.space/parse/image"
        const val TIMEOUT_MS = 10_000
        const val MAX_RESPONSE_CHARS = 64 * 1024

        internal fun parseAmount(json: String): String? = runCatching {
            val root = JSONObject(json)
            if (root.optBoolean("IsErroredOnProcessing", true)) return null
            val results = root.optJSONArray("ParsedResults") ?: return null
            val text = results.optJSONObject(0)?.optString("ParsedText").orEmpty()
            val cleaned = text.uppercase()
                .replace(Regex("NIS|ILS|JOD|USD|EUR|X|₪"), "")
                .replace(Regex("[^0-9,.\\-]"), "")
            val digits = cleaned.filter(Char::isDigit)
            if (digits.length !in 3..10 || digits.all { it == '0' }) return null
            cleaned.trim(',', '.', '-').takeIf { it.any(Char::isDigit) }
        }.getOrNull()

        internal fun parseDate(json: String): String? = runCatching {
            val root = JSONObject(json)
            if (root.optBoolean("IsErroredOnProcessing", true)) return null
            val results = root.optJSONArray("ParsedResults") ?: return null
            val text = results.optJSONObject(0)?.optString("ParsedText").orEmpty()
            parseDateText(text)
        }.getOrNull()

        internal fun parseDateText(text: String): String? {
            val normalized = buildString(text.length) { text.forEach { c -> append(when (c) {
                in '\u0660'..'\u0669' -> ('0'.code + c.code - '\u0660'.code).toChar()
                in '\u06f0'..'\u06f9' -> ('0'.code + c.code - '\u06f0'.code).toChar()
                else -> c
            }) } }
            return Regex("(?<![0-9])([0-9]{1,2})[/.-]([0-9]{1,2})[/.-]([0-9]{2,4})(?![0-9])")
                .find(normalized)?.value
        }

        internal fun multipartBody(boundary: String, cropJpeg: ByteArray, filename: String = "amount.jpg"): ByteArray = ByteArrayOutputStream().use { bytes ->
            DataOutputStream(bytes).use { out ->
                out.writeTextPart(boundary, "language", "eng")
                out.writeTextPart(boundary, "OCREngine", "3")
                out.writeTextPart(boundary, "isOverlayRequired", "false")
                out.write("--$boundary\r\n".toByteArray(StandardCharsets.UTF_8))
                out.write("Content-Disposition: form-data; name=\"file\"; filename=\"$filename\"\r\n".toByteArray(StandardCharsets.UTF_8))
                out.write("Content-Type: image/jpeg\r\n\r\n".toByteArray(StandardCharsets.UTF_8))
                out.write(cropJpeg)
                out.write("\r\n--$boundary--\r\n".toByteArray(StandardCharsets.UTF_8))
            }
            bytes.toByteArray()
        }

        private fun DataOutputStream.writeTextPart(boundary: String, name: String, value: String) {
            write("--$boundary\r\n".toByteArray(StandardCharsets.UTF_8))
            write("Content-Disposition: form-data; name=\"$name\"\r\n\r\n".toByteArray(StandardCharsets.UTF_8))
            write(value.toByteArray(StandardCharsets.UTF_8))
            write("\r\n".toByteArray(StandardCharsets.UTF_8))
        }
    }
}
