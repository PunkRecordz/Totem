package org.punkrecordz.totem.io

import java.nio.charset.StandardCharsets

internal object ModifiedUtf8Codec {

    fun decodeString(bytes: ByteArray): String {
        val length = bytes.size
        if (length == 0) return ""

        var isPureAscii = true
        for (index in 0 until length) {
            if (bytes[index] <= 0) {
                isPureAscii = false
                break
            }
        }

        if (isPureAscii) {
            return String(bytes, StandardCharsets.ISO_8859_1)
        }

        val characters = CharArray(length)
        var byteIndex = 0
        var characterIndex = 0

        while (byteIndex < length) {
            val leadingByte = bytes[byteIndex++].toInt() and 0xFF

            when (leadingByte shr 4) {
                in 0..7 -> characters[characterIndex++] = leadingByte.toChar()
                12, 13 -> {
                    if (byteIndex >= length) {
                        throw IllegalArgumentException("Malformed Modified UTF-8: truncated 2-byte sequence at index $byteIndex")
                    }
                    val trailingByte = bytes[byteIndex++].toInt()
                    if ((trailingByte and 0xC0) != 0x80) {
                        throw IllegalArgumentException("Malformed Modified UTF-8: invalid continuation byte at index ${byteIndex - 1}")
                    }
                    characters[characterIndex++] = (((leadingByte and 0x1F) shl 6) or (trailingByte and 0x3F)).toChar()
                }
                14 -> {
                    if (byteIndex + 1 >= length) {
                        throw IllegalArgumentException("Malformed Modified UTF-8: truncated 3-byte sequence at index $byteIndex")
                    }
                    val secondByte = bytes[byteIndex++].toInt()
                    val thirdByte = bytes[byteIndex++].toInt()
                    if ((secondByte and 0xC0) != 0x80 || (thirdByte and 0xC0) != 0x80) {
                        throw IllegalArgumentException("Malformed Modified UTF-8: invalid continuation byte at index ${byteIndex - 2}")
                    }
                    characters[characterIndex++] = (((leadingByte and 0x0F) shl 12) or ((secondByte and 0x3F) shl 6) or (thirdByte and 0x3F)).toChar()
                }
                else -> throw IllegalArgumentException("Malformed Modified UTF-8 at index ${byteIndex - 1}")
            }
        }

        return String(characters, 0, characterIndex)
    }

    fun encodeString(value: String): ByteArray {
        val characterLength = value.length
        if (characterLength > 65535) {
            throw IllegalArgumentException("String character length ($characterLength) exceeds maximum size of 65535 bytes")
        }

        val byteLength = stringByteLength(value)
        val result = ByteArray(byteLength)

        if (byteLength == characterLength) {
            for (characterIndex in 0 until characterLength) {
                result[characterIndex] = value[characterIndex].code.toByte()
            }
            return result
        }

        // encode modified utf-8 directly without stream wrapper overhead
        var byteIndex = 0
        for (characterIndex in 0 until characterLength) {
            val codePoint = value[characterIndex].code
            when {
                codePoint in 1..0x007F -> {
                    result[byteIndex++] = codePoint.toByte()
                }
                codePoint == 0 || codePoint in 0x0080..0x07FF -> {
                    result[byteIndex++] = (0xC0 or ((codePoint shr 6) and 0x1F)).toByte()
                    result[byteIndex++] = (0x80 or (codePoint and 0x3F)).toByte()
                }
                else -> {
                    result[byteIndex++] = (0xE0 or ((codePoint shr 12) and 0x0F)).toByte()
                    result[byteIndex++] = (0x80 or ((codePoint shr 6) and 0x3F)).toByte()
                    result[byteIndex++] = (0x80 or (codePoint and 0x3F)).toByte()
                }
            }
        }

        return result
    }

    fun stringByteLength(value: String): Int {
        val characterLength = value.length
        if (characterLength > 65535) {
            throw IllegalArgumentException("String character length ($characterLength) exceeds maximum size of 65535 bytes")
        }

        var byteLength = characterLength
        for (characterIndex in 0 until characterLength) {
            val codePoint = value[characterIndex].code
            when {
                codePoint == 0 || codePoint in 0x0080..0x07FF -> byteLength += 1
                codePoint >= 0x0800 -> byteLength += 2
            }
        }

        if (byteLength > 65535) {
            throw IllegalArgumentException("Encoded string length ($byteLength bytes) exceeds maximum size of 65535 bytes")
        }

        return byteLength
    }

}
