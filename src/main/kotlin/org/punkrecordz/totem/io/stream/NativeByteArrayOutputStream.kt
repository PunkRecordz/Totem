package org.punkrecordz.totem.io.stream

import org.punkrecordz.totem.io.MemoryLayouts
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout
import java.nio.channels.FileChannel

class NativeByteArrayOutputStream(
    val arena: Arena,
    channel: FileChannel? = null,
) {

    private val storage = NativeOutputStorage(arena, channel)

    val totalWritten: Long
        get() = storage.totalWritten

    fun writeByte(value: Byte) {
        storage.ensureCapacity(1L)
        storage.currentSegment.set(ValueLayout.JAVA_BYTE, storage.position, value)
        storage.advance(1L)
    }

    fun writeShort(value: Short) {
        storage.ensureCapacity(2L)
        storage.currentSegment.set(MemoryLayouts.SHORT, storage.position, value)
        storage.advance(2L)
    }

    fun writeInt(value: Int) {
        storage.ensureCapacity(4L)
        storage.currentSegment.set(MemoryLayouts.INT, storage.position, value)
        storage.advance(4L)
    }

    fun writeLong(value: Long) {
        storage.ensureCapacity(8L)
        storage.currentSegment.set(MemoryLayouts.LONG, storage.position, value)
        storage.advance(8L)
    }

    fun writeFloat(value: Float) {
        storage.ensureCapacity(4L)
        storage.currentSegment.set(MemoryLayouts.FLOAT, storage.position, value)
        storage.advance(4L)
    }

    fun writeDouble(value: Double) {
        storage.ensureCapacity(8L)
        storage.currentSegment.set(MemoryLayouts.DOUBLE, storage.position, value)
        storage.advance(8L)
    }

    fun writeByteArray(bytes: ByteArray) {
        writeSegment(MemorySegment.ofArray(bytes))
    }

    fun writeByteArray(
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ) {
        require(offset >= 0 && length >= 0 && offset + length <= bytes.size) {
            "Offset ($offset) and length ($length) must be within array bounds of size ${bytes.size}"
        }

        if (length == 0) {
            return
        }

        storage.ensureCapacity(length.toLong())
        MemorySegment.copy(
            bytes,
            offset,
            storage.currentSegment,
            ValueLayout.JAVA_BYTE,
            storage.position,
            length,
        )
        storage.advance(length.toLong())
    }

    fun writeIntArray(elements: IntArray) {
        val size = elements.size
        val byteSize = size.toLong() * 4L

        storage.ensureCapacity(byteSize)
        MemorySegment.copy(elements, 0, storage.currentSegment, MemoryLayouts.INT, storage.position, size)
        storage.advance(byteSize)
    }

    fun writeLongArray(elements: LongArray) {
        val size = elements.size
        val byteSize = size.toLong() * 8L

        storage.ensureCapacity(byteSize)
        MemorySegment.copy(elements, 0, storage.currentSegment, MemoryLayouts.LONG, storage.position, size)
        storage.advance(byteSize)
    }

    fun writeString(text: String) {
        val characterLength = text.length
        if (characterLength > 65535) {
            throw IllegalArgumentException("String character length ($characterLength) exceeds maximum size of 65535 bytes")
        }

        val byteLength = MemoryLayouts.stringByteLength(text)
        val totalNeeded = MemoryLayouts.SHORT.byteSize() + byteLength.toLong()
        storage.ensureCapacity(totalNeeded)

        val writtenBytes = MemoryLayouts.writeString(storage.currentSegment, storage.position, text)
        storage.advance(writtenBytes)
    }

    fun writeSegment(
        segment: MemorySegment,
        length: Long = segment.byteSize(),
    ) {
        require(length >= 0L) {
            "Segment write length ($length) must be non-negative"
        }

        storage.ensureCapacity(length)
        MemorySegment.copy(segment, 0L, storage.currentSegment, storage.position, length)
        storage.advance(length)
    }

    fun toContiguousSegment(targetArena: Arena): MemorySegment =
        storage.toContiguousSegment(targetArena)

    fun toSegmentSlices(): List<MemorySegment> =
        storage.toSegmentSlices()

}
