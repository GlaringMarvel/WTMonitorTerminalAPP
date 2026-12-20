package com.fishfy.wtmonitorterminal.settings

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

const val MAX_CONFIG_BYTES = 64 * 1024
const val MAX_PROFILE_BYTES = MAX_CONFIG_BYTES
internal const val MAX_CONFIG_DEPTH = 12

internal data class JsonNumber(val text: String)
internal typealias ConfigObject = Map<String, Any?>

/** Bounded UTF-8 input. The caller owns the stream. Decoder failures never expose input. */
fun readConfigText(input: InputStream): String {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(4096)
    try {
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (count == 0) {
                val byte = input.read()
                if (byte < 0) break
                require(output.size() < MAX_CONFIG_BYTES) { "配置不能超过 64 KB" }
                output.write(byte)
            } else {
                require(output.size() + count <= MAX_CONFIG_BYTES) { "配置不能超过 64 KB" }
                output.write(buffer, 0, count)
            }
        }
    } catch (_: java.io.IOException) {
        throw IllegalArgumentException("无法读取配置文件")
    }
    return decodeConfigText(output.toByteArray())
}

internal fun decodeConfigText(bytes: ByteArray): String {
    require(bytes.size in 1..MAX_CONFIG_BYTES) { "配置应为非空且不超过 64 KB 的 JSON" }
    return try {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: java.nio.charset.CharacterCodingException) {
        throw IllegalArgumentException("配置必须使用有效的 UTF-8 编码")
    }
}

@Suppress("UNCHECKED_CAST")
internal fun parseConfigRoot(text: String): ConfigObject {
    require(text.length in 1..MAX_CONFIG_BYTES && text.toByteArray(Charsets.UTF_8).size <= MAX_CONFIG_BYTES) {
        "配置应为非空且不超过 64 KB 的 JSON"
    }
    return StrictJson(text).read() as? ConfigObject
        ?: throw IllegalArgumentException("配置最外层必须为 JSON 对象")
}

/** Shared map-manifest/index syntax guard. Validation performs no I/O. */
internal fun validateMapJson(text: String) {
    val limit = 2 * 1024 * 1024
    require(text.length in 1..limit && text.toByteArray(Charsets.UTF_8).size <= limit) {
        "地图 JSON 应为非空且不超过 2 MiB"
    }
    StrictJson(text, maxDepth = 48, maxNodes = 180000).read()
}

/** Small RFC 8259 reader shared by Android and ordinary JVM tests. No lenient JSON fallback. */
private class StrictJson(
    private val source: String,
    private val maxDepth: Int = MAX_CONFIG_DEPTH,
    private val maxNodes: Int = 8192
) {
    private var offset = if (source.startsWith('\uFEFF')) 1 else 0
    private var nodes = 0

    fun read(): Any? {
        val result = value(0)
        whitespace()
        if (offset != source.length) invalid()
        return result
    }

    private fun value(depth: Int): Any? {
        if (depth > maxDepth || ++nodes > maxNodes) invalid()
        whitespace()
        return when (peek()) {
            '{' -> objectValue(depth)
            '[' -> arrayValue(depth)
            '"' -> stringValue()
            't' -> literal("true", true)
            'f' -> literal("false", false)
            'n' -> literal("null", null)
            '-', in '0'..'9' -> numberValue()
            else -> invalid()
        }
    }

    private fun objectValue(depth: Int): ConfigObject {
        offset++
        whitespace()
        val fields = linkedMapOf<String, Any?>()
        if (consume('}')) return fields
        while (true) {
            whitespace()
            if (peek() != '"') invalid()
            val name = stringValue()
            if (fields.containsKey(name)) invalid()
            whitespace()
            expect(':')
            fields[name] = value(depth + 1)
            whitespace()
            if (consume('}')) return fields
            expect(',')
        }
    }

    private fun arrayValue(depth: Int): List<Any?> {
        offset++
        whitespace()
        val values = mutableListOf<Any?>()
        if (consume(']')) return values
        while (true) {
            values += value(depth + 1)
            whitespace()
            if (consume(']')) return values
            expect(',')
        }
    }

    private fun stringValue(): String {
        expect('"')
        val result = StringBuilder()
        while (offset < source.length) {
            val char = source[offset++]
            when {
                char == '"' -> return result.toString().also(::checkSurrogates)
                char == '\\' -> {
                    if (offset >= source.length) invalid()
                    when (val escaped = source[offset++]) {
                        '"', '\\', '/' -> result.append(escaped)
                        'b' -> result.append('\b')
                        'f' -> result.append('\u000C')
                        'n' -> result.append('\n')
                        'r' -> result.append('\r')
                        't' -> result.append('\t')
                        'u' -> {
                            if (offset + 4 > source.length) invalid()
                            val hex = source.substring(offset, offset + 4)
                            if (!hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) invalid()
                            result.append(hex.toInt(16).toChar())
                            offset += 4
                        }
                        else -> invalid()
                    }
                }
                char < ' ' -> invalid()
                else -> result.append(char)
            }
        }
        invalid()
    }

    private fun checkSurrogates(text: String) {
        var i = 0
        while (i < text.length) {
            val char = text[i++]
            if (char.isHighSurrogate()) {
                if (i == text.length || !text[i++].isLowSurrogate()) invalid()
            } else if (char.isLowSurrogate()) invalid()
        }
    }

    private fun numberValue(): JsonNumber {
        val start = offset
        consume('-')
        if (!consume('0')) digits()
        if (consume('.')) digits()
        if (peek() == 'e' || peek() == 'E') {
            offset++
            if (peek() == '+' || peek() == '-') offset++
            digits()
        }
        return JsonNumber(source.substring(start, offset))
    }

    private fun digits() {
        val start = offset
        while (peek() in '0'..'9') offset++
        if (offset == start) invalid()
    }

    private fun literal(word: String, value: Any?): Any? {
        if (!source.startsWith(word, offset)) invalid()
        offset += word.length
        return value
    }

    private fun whitespace() {
        while (peek() == ' ' || peek() == '\t' || peek() == '\n' || peek() == '\r') offset++
    }

    private fun peek(): Char = source.getOrNull(offset) ?: '\u0000'
    private fun consume(char: Char): Boolean = (peek() == char).also { if (it) offset++ }
    private fun expect(char: Char) { if (!consume(char)) invalid() }
    private fun invalid(): Nothing = throw IllegalArgumentException("JSON 格式无效，或存在重复字段、过深嵌套及过多条目")
}
