package com.senzaproject.createapp.core.git

/**
 * Pembaca JSON kecil (objek, larik, string, angka, boolean, null) tanpa dependensi, supaya modul ini
 * tetap murni JVM dan bisa diuji. Hanya untuk membaca respons API GitHub; ada batas kedalaman dan ukuran.
 */
internal object MiniJson {
    class JsonException(message: String) : Exception(message)

    private const val MAX_DEPTH = 32
    private const val MAX_CHARS = 8 * 1024 * 1024

    fun parse(text: String): Any? {
        if (text.length > MAX_CHARS) throw JsonException("JSON terlalu besar")
        val reader = Reader(text)
        reader.skipWs()
        val value = reader.value(0)
        reader.skipWs()
        if (!reader.atEnd()) throw JsonException("Data berlebih setelah JSON")
        return value
    }

    private class Reader(private val s: String) {
        private var i = 0

        fun atEnd() = i >= s.length

        fun skipWs() {
            while (i < s.length && (s[i] == ' ' || s[i] == '\n' || s[i] == '\r' || s[i] == '\t')) i++
        }

        fun value(depth: Int): Any? {
            if (depth > MAX_DEPTH) throw JsonException("JSON terlalu dalam")
            if (atEnd()) throw JsonException("JSON terpotong")
            return when (val c = s[i]) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> str()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                else -> if (c == '-' || c.isDigit()) num() else throw JsonException("Karakter tak terduga di $i")
            }
        }

        private fun literal(word: String, v: Any?): Any? {
            if (!s.startsWith(word, i)) throw JsonException("Literal tidak valid di $i")
            i += word.length
            return v
        }

        private fun obj(depth: Int): Map<String, Any?> {
            i++ // {
            val map = LinkedHashMap<String, Any?>()
            skipWs()
            if (peek() == '}') { i++; return map }
            while (true) {
                skipWs()
                if (peek() != '"') throw JsonException("Kunci objek harus string di $i")
                val key = str()
                skipWs()
                if (peek() != ':') throw JsonException("Titik dua diharapkan di $i")
                i++
                skipWs()
                map[key] = value(depth + 1)
                skipWs()
                when (peek()) {
                    ',' -> i++
                    '}' -> { i++; return map }
                    else -> throw JsonException("Koma atau } diharapkan di $i")
                }
            }
        }

        private fun arr(depth: Int): List<Any?> {
            i++ // [
            val list = ArrayList<Any?>()
            skipWs()
            if (peek() == ']') { i++; return list }
            while (true) {
                skipWs()
                list.add(value(depth + 1))
                skipWs()
                when (peek()) {
                    ',' -> i++
                    ']' -> { i++; return list }
                    else -> throw JsonException("Koma atau ] diharapkan di $i")
                }
            }
        }

        private fun str(): String {
            i++ // "
            val sb = StringBuilder()
            while (true) {
                if (atEnd()) throw JsonException("String tidak ditutup")
                val c = s[i++]
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' -> {
                        if (atEnd()) throw JsonException("Escape terpotong")
                        when (val e = s[i++]) {
                            '"', '\\', '/' -> sb.append(e)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) throw JsonException("Escape unicode terpotong")
                                val hex = s.substring(i, i + 4)
                                sb.append(hex.toIntOrNull(16)?.toChar() ?: throw JsonException("Escape unicode tidak valid"))
                                i += 4
                            }
                            else -> throw JsonException("Escape tidak dikenal")
                        }
                    }
                    c < ' ' -> throw JsonException("Karakter kontrol dalam string")
                    else -> sb.append(c)
                }
            }
        }

        private fun num(): Any {
            val start = i
            if (peek() == '-') i++
            while (i < s.length && (s[i].isDigit() || s[i] == '.' || s[i] == 'e' || s[i] == 'E' || s[i] == '+' || s[i] == '-')) i++
            val text = s.substring(start, i)
            return text.toLongOrNull() ?: text.toDoubleOrNull() ?: throw JsonException("Angka tidak valid")
        }

        private fun peek(): Char = if (atEnd()) '\u0000' else s[i]
    }
}
