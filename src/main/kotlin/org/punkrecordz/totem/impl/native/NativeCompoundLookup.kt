package org.punkrecordz.totem.impl.native

import org.punkrecordz.totem.codec.ProtocolRegistry
import org.punkrecordz.totem.ffi.TotemSys
import org.punkrecordz.totem.io.MemoryLayouts
import org.punkrecordz.totem.tag.TagType
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout

internal object NativeCompoundLookup {

    private val asciiKeyThreadLocal = ThreadLocal.withInitial { Arena.ofAuto().allocate(256L) }

    inline fun forEachRawEntry(
        segment: MemorySegment,
        block: (nameOffset: Long, nameLength: Int, typeId: Int, valueOffset: Long) -> Unit,
    ) {
        var offset = 0L
        val byteSize = MemoryLayouts.BYTE.byteSize()
        val shortSize = MemoryLayouts.SHORT.byteSize()
        val segmentByteSize = segment.byteSize()

        while (offset + byteSize <= segmentByteSize) {
            val typeId = segment.get(MemoryLayouts.BYTE, offset).toInt()
            if (typeId == TagType.END.id) {
                break
            }

            val protocol = ProtocolRegistry.getOrThrow(typeId)

            val nameOffset = offset + byteSize
            if (nameOffset + shortSize > segmentByteSize) {
                break
            }

            val nameLength = segment.get(MemoryLayouts.SHORT, nameOffset).toInt() and 0xFFFF
            val valueOffset = nameOffset + shortSize + nameLength

            if (valueOffset > segmentByteSize) {
                break
            }

            val entrySize = try {
                protocol.calculateSize(segment, valueOffset)
            } catch (_: IndexOutOfBoundsException) {
                break
            }

            if (entrySize <= 0) {
                throw IllegalStateException("Calculated non-positive entry size: $entrySize for tag ID $typeId at offset $valueOffset")
            }

            if (valueOffset + entrySize > segmentByteSize) {
                break
            }

            block(nameOffset, nameLength, typeId, valueOffset)

            offset = valueOffset + entrySize
        }
    }

    fun findEntryPacked(
        segment: MemorySegment,
        key: String,
    ): Long {
        val characterLength = key.length
        if (characterLength > 65535) {
            return -1L
        }

        val isPureAscii = MemoryLayouts.isAsciiWithoutNull(key)
        if (isPureAscii && characterLength <= 256) {
            val keyBuffer = asciiKeyThreadLocal.get()
            for (index in 0 until characterLength) {
                keyBuffer.set(ValueLayout.JAVA_BYTE, index.toLong(), key[index].code.toByte())
            }

            return TotemSys.findCompoundEntry(segment, 0L, keyBuffer, characterLength.toShort())
        }

        val keyBytes = if (!isPureAscii) {
            try {
                MemoryLayouts.encodeString(key)
            } catch (_: IllegalArgumentException) {
                return -1L
            }
        } else {
            null
        }

        val expectedLength = keyBytes?.size ?: characterLength
        val shortSize = MemoryLayouts.SHORT.byteSize()

        forEachRawEntry(segment) { nameOffset, nameLength, typeId, valueOffset ->
            if (nameLength == expectedLength) {
                var matches = true

                for (index in 0 until nameLength) {
                    val segmentByte = segment.get(MemoryLayouts.BYTE, nameOffset + shortSize + index)
                    val expectedByte = keyBytes?.get(index) ?: key[index].code.toByte()

                    if (segmentByte != expectedByte) {
                        matches = false
                        break
                    }
                }

                if (matches) {
                    return (typeId.toLong() shl 48) or (valueOffset and 0x0000FFFFFFFFFFFFL)
                }
            }
        }

        return -1L
    }

}
