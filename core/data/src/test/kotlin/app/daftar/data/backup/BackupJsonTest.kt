package app.daftar.data.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupJsonTest {

    @Test
    fun objectRoundTripsThroughWriterAndParser() {
        val value = JsonValue.obj(
            "id" to JsonValue.Str("a1"),
            "amount" to JsonValue.Num(-12345),
            "confidence" to JsonValue.Dec(0.125),
            "flag" to JsonValue.Bool(false),
            "missing" to JsonValue.Null,
            "list" to JsonValue.arr(JsonValue.Num(1), JsonValue.Str("two"), JsonValue.Null),
            "nested" to JsonValue.obj("deep" to JsonValue.Str("x")),
        )
        val text = value.toJson()
        assertEquals(value, JsonReader.parse(text))
    }

    // Arabic text, quotes, backslashes and control characters must survive unescaped/escaped exactly.
    @Test
    fun stringsAreEscapedAndReParsedExactly() {
        val values = listOf(
            "نص عربي مع \"علامات\" وشرطة مائلة \\ ومحرف سطر\nوجدول\t",
            "\u0000\u0001\u001f",
            "emoji \uD83D\uDE00 and \uD83E\uDD1D",
            "",
        )
        for (text in values) {
            val json = JsonValue.Str(text).toJson()
            assertEquals(text, (JsonReader.parse(json) as JsonValue.Str).value)
        }
    }

    @Test
    fun fieldOrderIsPreserved() {
        val text = JsonValue.obj("b" to JsonValue.Num(1), "a" to JsonValue.Num(2)).toJson()
        assertEquals("{\"b\":1,\"a\":2}", text)
    }

    @Test
    fun parseLinesIgnoresBlankLines() {
        val ndjson = "{\"a\":1}\n\n{\"a\":2}\n"
        val rows = JsonReader.parseLines(ndjson)
        assertEquals(2, rows.size)
        assertEquals(2L, rows[1].num("a"))
    }

    @Test
    fun rejectsTrailingContentAndMalformedValues() {
        val bad = listOf(
            "{\"a\":1} extra",
            "{\"a\":}",
            "{a:1}",
            "[1,2,",
            "\"unterminated",
            "tru",
            "01",
            "{\"a\":1,}",
        )
        for (text in bad) {
            try {
                JsonReader.parse(text)
                throw AssertionError("expected rejection of: $text")
            } catch (expected: BackupException) {
                assertEquals(BackupError.AUTH_FAILED, expected.error)
            }
        }
    }

    @Test
    fun jsonNullAndTextNullAreDistinct() {
        val jsonNull = JsonReader.parse("null")
        val textNull = JsonReader.parse("\"null\"")
        assertEquals(JsonValue.Null, jsonNull)
        assertEquals(JsonValue.Str("null"), textNull)
        assertTrue(jsonNull != textNull)
    }
}
