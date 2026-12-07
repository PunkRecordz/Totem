package org.punkrecordz.totem.io

import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout
import java.nio.ByteOrder

object MemoryLayouts {

    val BYTE: ValueLayout.OfByte = ValueLayout.JAVA_BYTE

    val SHORT: ValueLayout.OfShort = ValueLayout.JAVA_SHORT_UNALIGNED
        .withOrder(ByteOrder.BIG_ENDIAN)

    val INT: ValueLayout.OfInt = ValueLayout.JAVA_INT_UNALIGNED
        .withOrder(ByteOrder.BIG_ENDIAN)

    val LONG: ValueLayout.OfLong = ValueLayout.JAVA_LONG_UNALIGNED
        .withOrder(ByteOrder.BIG_ENDIAN)

    val FLOAT: ValueLayout.OfFloat = ValueLayout.JAVA_FLOAT_UNALIGNED
        .withOrder(ByteOrder.BIG_ENDIAN)

    val DOUBLE: ValueLayout.OfDouble = ValueLayout.JAVA_DOUBLE_UNALIGNED
        .withOrder(ByteOrder.BIG_ENDIAN)

    fun readString(
        segment: MemorySegment,
        offset: Long = 0L,
    ): String {
        val length = segment.get(SHORT, offset).toInt() and 0xFFFF
        if (length == 0) return ""

        val bytes = ByteArray(length)
        MemorySegment.copy(segment, BYTE, offset + 2L, bytes, 0, length)
        return decodeString(bytes)
    }

    fun decodeString(bytes: ByteArray): String = ModifiedUtf8Codec.decodeString(bytes)

    fun isAsciiWithoutNull(value: String): Boolean {
        for (element in value) {
            val codePoint = element.code
            if (codePoint == 0 || codePoint >= 128) {
                return false
            }
        }
        return true
    }

    fun encodeString(value: String): ByteArray = ModifiedUtf8Codec.encodeString(value)

    fun stringByteLength(value: String): Int = ModifiedUtf8Codec.stringByteLength(value)

    fun writeString(
        segment: MemorySegment,
        offset: Long,
        value: String,
    ): Long {
        val characterLength = value.length
        if (characterLength > 65535) {
            throw IllegalArgumentException("String character length ($characterLength) exceeds maximum size of 65535 bytes")
        }

        val shortSize = SHORT.byteSize()
        val dataOffset = offset + shortSize

        // fast single-pass path: check ascii and write bytes directly off-heap without heap allocation
        var isPureAscii = true
        for (characterIndex in 0 until characterLength) {
            val codePoint = value[characterIndex].code
            if (codePoint == 0 || codePoint >= 128) {
                isPureAscii = false
                break
            }

            segment.set(BYTE, dataOffset + characterIndex.toLong(), codePoint.toByte())
        }

        if (isPureAscii) {
            segment.set(SHORT, offset, characterLength.toShort())
            return shortSize + characterLength
        }

        val encodedBytes = encodeString(value)
        segment.set(SHORT, offset, encodedBytes.size.toShort())
        MemorySegment.copy(
            encodedBytes,
            0,
            segment,
            BYTE,
            dataOffset,
            encodedBytes.size,
        )

        return shortSize + encodedBytes.size
    }

}
