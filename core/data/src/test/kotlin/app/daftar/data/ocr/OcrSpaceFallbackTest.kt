package app.daftar.data.ocr

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test

class OcrSpaceFallbackTest {
    @Test fun multipartRequestContainsOnlyTheAmountCropAndEngineThreeFields() {
        val cropBytes = byteArrayOf(0x11, 0x22, 0x33)
        val body = OcrSpaceFallback.multipartBody("test-boundary", cropBytes)
        val text = body.toString(Charsets.ISO_8859_1)

        assertTrue(text.contains("name=\"language\"") && text.contains("eng"))
        assertTrue(text.contains("name=\"OCREngine\"") && text.contains("3"))
        assertTrue(text.contains("filename=\"amount.jpg\""))
        assertTrue(text.contains("Content-Type: image/jpeg"))
        assertArrayEquals(cropBytes, body.copyOfRange(body.indexOfSubsequence(cropBytes), body.indexOfSubsequence(cropBytes) + cropBytes.size))
        assertTrue(!text.contains("full-check.jpg"))
    }

    @Test fun dateResponseKeepsOnlyARecognizableDateAndDateUploadIsASeparateCrop() {
        assertEquals("15/12/2026", OcrSpaceFallback.parseDateText("text 15/12/2026"))
        assertEquals("15/12/2026", OcrSpaceFallback.parseDateText("١٥/١٢/٢٠٢٦"))
        assertEquals(null, OcrSpaceFallback.parseDateText("No date found"))

        val crop = byteArrayOf(7, 8, 9)
        val body = OcrSpaceFallback.multipartBody("date-boundary", crop, "date.jpg")
        val text = body.toString(Charsets.ISO_8859_1)
        assertTrue(text.contains("filename=\"date.jpg\""))
        assertTrue(!text.contains("full-check.jpg"))
    }

    private fun ByteArray.indexOfSubsequence(part: ByteArray): Int = indices.first { start ->
        start + part.size <= size && part.indices.all { this[start + it] == part[it] }
    }
}
