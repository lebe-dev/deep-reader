package ru.tinyops.deepreader.core.ingest

import java.io.ByteArrayOutputStream
import ru.tinyops.deepreader.core.text.lowercaseCodePoints

private const val UPPER_HEX = "0123456789ABCDEF"
private const val PERCENT = '%'.code
private const val PLUS = '+'.code
private const val SPACE = ' '.code

/** Characters the server leaves untouched in an already encoded path. */
private val ESCAPED_PATH_SAFE: Set<Char> = "!$&'()*+,;=:@[]/".toSet()

/** Characters the server does not escape when it has to encode a path itself. */
private val PATH_SAFE: Set<Char> = "$&+,/:;=@".toSet()

/** Characters the server leaves unescaped in a host. */
private val HOST_SAFE: Set<Char> = "!$&'()*+,;=:[]<>\"".toSet()

/** Encodes URL components with the same escaping rules as the server. */
internal object UrlEncoder {
    fun encodeQuery(parameters: List<QueryParameter>): String {
        if (parameters.isEmpty()) return ""
        val grouped = LinkedHashMap<String, MutableList<ByteArray>>()
        for (parameter in parameters) {
            grouped.getOrPut(String(parameter.key, Charsets.ISO_8859_1)) { ArrayList() }.add(parameter.value)
        }
        val out = StringBuilder()
        for (key in grouped.keys.sortedWith(::compareDecodedBytes)) {
            val encodedKey = encodeQueryComponent(key.toByteArray(Charsets.ISO_8859_1))
            for (value in grouped.getValue(key)) {
                if (out.isNotEmpty()) out.append('&')
                out.append(encodedKey).append('=').append(encodeQueryComponent(value))
            }
        }
        return out.toString()
    }

    /** Decodes percent escapes in a host, validating the ones a host may contain. */
    fun decodeHost(rawHost: String): String = String(decodeHostBytes(rawHost), Charsets.UTF_8)

    fun canonicalHost(rawHost: String): String {
        val lower = lowercaseCodePoints(decodeHost(rawHost))
        return escapeBytes(lower.toByteArray(Charsets.UTF_8), spaceAsPlus = false) { isHostSafe(it) }
    }

    fun canonicalPath(rawPath: String): String {
        if (rawPath.isEmpty()) return rawPath
        if (isValidEscapedPath(rawPath)) return rawPath
        return reencodePath(rawPath)
    }

    /** Decodes percent escapes and, for query components, plus signs to spaces. */
    fun percentDecodeBytes(input: String, plusAsSpace: Boolean): ByteArray? {
        val bytes = input.toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream(bytes.size)
        var index = 0
        while (index < bytes.size) {
            val byte = bytes[index].toInt() and 0xFF
            when {
                byte == PERCENT -> {
                    if (index + 2 >= bytes.size) return null
                    val high = hexValue(bytes[index + 1].toInt() and 0xFF)
                    val low = hexValue(bytes[index + 2].toInt() and 0xFF)
                    if (high < 0 || low < 0) return null
                    out.write((high shl 4) or low)
                    index += 3
                }
                plusAsSpace && byte == PLUS -> {
                    out.write(SPACE)
                    index++
                }
                else -> {
                    out.write(byte)
                    index++
                }
            }
        }
        return out.toByteArray()
    }

    private fun encodeQueryComponent(value: ByteArray): String =
        escapeBytes(value, spaceAsPlus = true) { isUnreserved(it) }

    private fun isValidEscapedPath(path: String): Boolean {
        val bytes = path.toByteArray(Charsets.UTF_8)
        var index = 0
        var valid = true
        while (index < bytes.size && valid) {
            val byte = bytes[index].toInt() and 0xFF
            valid = if (byte == PERCENT) {
                index + 2 < bytes.size &&
                    hexValue(bytes[index + 1].toInt() and 0xFF) >= 0 &&
                    hexValue(bytes[index + 2].toInt() and 0xFF) >= 0
            } else {
                isValidEscapedPathByte(byte)
            }
            index += if (byte == PERCENT) 3 else 1
        }
        return valid
    }

    private fun reencodePath(rawPath: String): String {
        val bytes = rawPath.toByteArray(Charsets.UTF_8)
        val out = StringBuilder(bytes.size)
        var index = 0
        while (index < bytes.size) {
            val byte = bytes[index].toInt() and 0xFF
            if (byte == PERCENT) {
                require(index + 2 < bytes.size) { "invalid URL escape in path: \"$rawPath\"" }
                val high = hexValue(bytes[index + 1].toInt() and 0xFF)
                val low = hexValue(bytes[index + 2].toInt() and 0xFF)
                require(high >= 0 && low >= 0) { "invalid URL escape in path: \"$rawPath\"" }
                appendPathByte(out, (high shl 4) or low)
                index += 3
            } else {
                appendPathByte(out, byte)
                index++
            }
        }
        return out.toString()
    }
}

private fun escapeBytes(bytes: ByteArray, spaceAsPlus: Boolean, isSafe: (Int) -> Boolean): String {
    val out = StringBuilder(bytes.size)
    for (byte in bytes) {
        val value = byte.toInt() and 0xFF
        when {
            isSafe(value) -> out.append(value.toChar())
            spaceAsPlus && value == SPACE -> out.append('+')
            else -> appendEscapedByte(out, value)
        }
    }
    return out.toString()
}

private fun appendPathByte(out: StringBuilder, value: Int) {
    if (isPathSafe(value)) {
        out.append(value.toChar())
    } else {
        appendEscapedByte(out, value)
    }
}

private fun appendEscapedByte(out: StringBuilder, value: Int) {
    out.append('%').append(UPPER_HEX[value ushr 4]).append(UPPER_HEX[value and 0x0F])
}

private fun isUnreserved(byte: Int): Boolean = byte in 'a'.code..'z'.code ||
    byte in 'A'.code..'Z'.code ||
    byte in '0'.code..'9'.code ||
    byte == '-'.code || byte == '_'.code || byte == '.'.code || byte == '~'.code

private fun isPathSafe(byte: Int): Boolean = isUnreserved(byte) || byte.toChar() in PATH_SAFE

private fun isHostSafe(byte: Int): Boolean = isUnreserved(byte) || byte.toChar() in HOST_SAFE

private fun decodeHostBytes(rawHost: String): ByteArray {
    val bytes = rawHost.toByteArray(Charsets.UTF_8)
    val out = ByteArrayOutputStream(bytes.size)
    var index = 0
    while (index < bytes.size) {
        val byte = bytes[index].toInt() and 0xFF
        if (byte == PERCENT) {
            require(index + 2 < bytes.size) { "invalid character in host name: \"$rawHost\"" }
            val high = hexValue(bytes[index + 1].toInt() and 0xFF)
            val low = hexValue(bytes[index + 2].toInt() and 0xFF)
            require(high >= 0 && low >= 0) { "invalid character in host name: \"$rawHost\"" }
            require(high >= 8 || (high == 2 && low == 5)) { "invalid character in host name: \"$rawHost\"" }
            out.write((high shl 4) or low)
            index += 3
        } else {
            out.write(byte)
            index++
        }
    }
    return out.toByteArray()
}

private fun isValidEscapedPathByte(byte: Int): Boolean = isUnreserved(byte) || byte.toChar() in ESCAPED_PATH_SAFE

private fun hexValue(value: Int): Int = when (value) {
    in '0'.code..'9'.code -> value - '0'.code
    in 'a'.code..'f'.code -> value - 'a'.code + 10
    in 'A'.code..'F'.code -> value - 'A'.code + 10
    else -> -1
}

/** Byte order comparison of decoded query keys, the order the server sorts them in. */
private fun compareDecodedBytes(left: String, right: String): Int {
    val leftBytes = left.toByteArray(Charsets.ISO_8859_1)
    val rightBytes = right.toByteArray(Charsets.ISO_8859_1)
    val common = minOf(leftBytes.size, rightBytes.size)
    for (index in 0 until common) {
        val difference = (leftBytes[index].toInt() and 0xFF) - (rightBytes[index].toInt() and 0xFF)
        if (difference != 0) return difference
    }
    return leftBytes.size - rightBytes.size
}
