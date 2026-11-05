package app.daftar.data.backup

/**
 * Minimal strict JSON model for the export container (07 §8.2 NDJSON + manifest). The project has
 * no JSON dependency (00-README pins) and `org.json` is not available to plain-JVM unit tests, so
 * the backup format carries this small, fully unit-tested codec.
 *
 * Values map to SQLite cells as: TEXT -> [Str], INTEGER -> [Num], REAL -> [Dec], NULL -> [Null].
 * Object field order is preserved (LinkedHashMap) so the container bytes are deterministic.
 */
sealed interface JsonValue {

    data class Obj(val fields: Map<String, JsonValue> = LinkedHashMap()) : JsonValue {
        operator fun get(key: String): JsonValue? = fields[key]
        fun str(key: String): String? = (fields[key] as? Str)?.value
        fun num(key: String): Long? = (fields[key] as? Num)?.value
        fun obj(key: String): Obj? = fields[key] as? Obj
        fun arr(key: String): Arr? = fields[key] as? Arr
    }

    data class Arr(val items: List<JsonValue> = emptyList()) : JsonValue

    data class Str(val value: String) : JsonValue

    /** An exact integer (amounts in minor units, timestamps, counts). Never a floating value. */
    data class Num(val value: Long) : JsonValue

    /** REAL columns only (`check_ocr_suggestion.confidence`). */
    data class Dec(val value: Double) : JsonValue

    data class Bool(val value: Boolean) : JsonValue

    data object Null : JsonValue

    companion object {
        fun obj(vararg pairs: Pair<String, JsonValue>): Obj = Obj(linkedMapOf(*pairs))
        fun arr(vararg items: JsonValue): Arr = Arr(items.toList())
        fun of(value: String?): JsonValue = value?.let { Str(it) } ?: Null
        fun of(value: Long?): JsonValue = value?.let { Num(it) } ?: Null
        fun of(value: Double?): JsonValue = value?.let { Dec(it) } ?: Null
        fun of(value: Boolean): JsonValue = Bool(value)

        internal fun writeString(out: StringBuilder, value: String) {
            out.append('"')
            for (c in value) {
                when (c) {
                    '"' -> out.append("\\\"")
                    '\\' -> out.append("\\\\")
                    '\n' -> out.append("\\n")
                    '\r' -> out.append("\\r")
                    '\t' -> out.append("\\t")
                    '\b' -> out.append("\\b")
                    '\u000C' -> out.append("\\f")
                    else -> if (c < ' ') out.append("\\u%04x".format(c.code)) else out.append(c)
                }
            }
            out.append('"')
        }

        /** `Double.toString` is locale-independent and round-trips exactly. */
        internal fun formatDouble(value: Double): String {
            if (value.isNaN() || value.isInfinite()) throw IllegalArgumentException("non-finite REAL")
            return value.toString()
        }
    }

    /** Compact, escaped, single-line form (the NDJSON line / manifest body). */
    fun toJson(): String = buildString { writeTo(this) }

    fun writeTo(out: StringBuilder) {
        when (this) {
            is Obj -> {
                out.append('{')
                var first = true
                for ((key, value) in fields) {
                    if (!first) out.append(',')
                    first = false
                    writeString(out, key)
                    out.append(':')
                    value.writeTo(out)
                }
                out.append('}')
            }
            is Arr -> {
                out.append('[')
                items.forEachIndexed { index, value ->
                    if (index > 0) out.append(',')
                    value.writeTo(out)
                }
                out.append(']')
            }
            is Str -> writeString(out, value)
            is Num -> out.append(value.toString())
            is Dec -> out.append(formatDouble(value))
            is Bool -> out.append(if (value) "true" else "false")
            Null -> out.append("null")
        }
    }
}

/** Strict recursive-descent JSON parser for the container (no trailing content, no extensions). */
object JsonReader {

    fun parse(text: String): JsonValue {
        val cursor = Cursor(text)
        val value = cursor.value()
        cursor.skipWhitespace()
        if (!cursor.done()) throw BackupException(BackupError.AUTH_FAILED)
        return value
    }

    /** Parses a whole NDJSON document: one object per line, blank lines ignored. */
    fun parseLines(text: String): List<JsonValue.Obj> {
        val rows = ArrayList<JsonValue.Obj>()
        for (line in text.lineSequence()) {
            if (line.isBlank()) continue
            val value = parse(line)
            rows += value as? JsonValue.Obj ?: throw BackupException(BackupError.AUTH_FAILED)
        }
        return rows
    }

    private class Cursor(private val text: String) {
        private var index = 0
        fun done(): Boolean = index >= text.length

        fun skipWhitespace() {
            while (index < text.length && text[index].let { it == ' ' || it == '\t' || it == '\n' || it == '\r' }) index++
        }

        fun value(): JsonValue {
            skipWhitespace()
            if (done()) fail()
            return when (val c = text[index]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> JsonValue.Str(string())
                't' -> literal("true", JsonValue.Bool(true))
                'f' -> literal("false", JsonValue.Bool(false))
                'n' -> literal("null", JsonValue.Null)
                else -> if (c == '-' || c in '0'..'9') number() else fail()
            }
        }

        private fun obj(): JsonValue.Obj {
            expect('{')
            val fields = LinkedHashMap<String, JsonValue>()
            skipWhitespace()
            if (peek() == '}') {
                index++
                return JsonValue.Obj(fields)
            }
            while (true) {
                skipWhitespace()
                val key = string()
                skipWhitespace()
                expect(':')
                fields[key] = value()
                skipWhitespace()
                when (peek()) {
                    ',' -> index++
                    '}' -> {
                        index++
                        return JsonValue.Obj(fields)
                    }
                    else -> fail()
                }
            }
        }

        private fun arr(): JsonValue.Arr {
            expect('[')
            val items = ArrayList<JsonValue>()
            skipWhitespace()
            if (peek() == ']') {
                index++
                return JsonValue.Arr(items)
            }
            while (true) {
                items += value()
                skipWhitespace()
                when (peek()) {
                    ',' -> index++
                    ']' -> {
                        index++
                        return JsonValue.Arr(items)
                    }
                    else -> fail()
                }
            }
        }

        private fun string(): String {
            expect('"')
            val builder = StringBuilder()
            while (true) {
                if (done()) fail()
                when (val c = text[index++]) {
                    '"' -> return builder.toString()
                    '\\' -> {
                        if (done()) fail()
                        when (val escape = text[index++]) {
                            '"' -> builder.append('"')
                            '\\' -> builder.append('\\')
                            '/' -> builder.append('/')
                            'b' -> builder.append('\b')
                            'f' -> builder.append('\u000C')
                            'n' -> builder.append('\n')
                            'r' -> builder.append('\r')
                            't' -> builder.append('\t')
                            'u' -> builder.append(unicode())
                            else -> fail()
                        }
                    }
                    else -> {
                        if (c < ' ') fail()
                        builder.append(c)
                    }
                }
            }
        }

        private fun unicode(): Char {
            if (index + 4 > text.length) fail()
            val hex = text.substring(index, index + 4)
            index += 4
            return hex.toIntOrNull(16)?.toChar() ?: fail()
        }

        private fun number(): JsonValue {
            val start = index
            if (peek() == '-') index++
            // int: '0' alone, or [1-9] digits — a leading zero is not valid JSON.
            if (peek() == '0') {
                index++
            } else if (peek() in '1'..'9') {
                while (!done() && text[index] in '0'..'9') index++
            } else {
                fail()
            }
            var isDecimal = false
            if (!done() && text[index] == '.') {
                isDecimal = true
                index++
                val fractionStart = index
                while (!done() && text[index] in '0'..'9') index++
                if (index == fractionStart) fail()
            }
            if (!done() && (text[index] == 'e' || text[index] == 'E')) {
                isDecimal = true
                index++
                if (!done() && (text[index] == '+' || text[index] == '-')) index++
                val exponentStart = index
                while (!done() && text[index] in '0'..'9') index++
                if (index == exponentStart) fail()
            }
            val token = text.substring(start, index)
            return if (isDecimal) {
                JsonValue.Dec(token.toDoubleOrNull() ?: fail())
            } else {
                JsonValue.Num(token.toLongOrNull() ?: fail())
            }
        }

        private fun <T> literal(token: String, value: T): T {
            if (!text.startsWith(token, index)) fail()
            index += token.length
            return value
        }

        private fun peek(): Char = if (done()) '\u0000' else text[index]

        private fun expect(c: Char) {
            if (done() || text[index] != c) fail()
            index++
        }

        private fun fail(): Nothing = throw BackupException(BackupError.AUTH_FAILED)
    }
}
