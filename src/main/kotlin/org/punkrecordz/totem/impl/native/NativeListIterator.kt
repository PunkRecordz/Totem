package org.punkrecordz.totem.impl.native

import org.punkrecordz.totem.codec.TagProtocol
import org.punkrecordz.totem.io.MemoryLayouts
import org.punkrecordz.totem.tag.contract.Tag
import java.lang.foreign.MemorySegment

internal class NativeListIterator<T : Tag>(
    private val segment: MemorySegment,
    private val protocol: TagProtocol<*>,
    count: Int,
    initialCursor: Int,
) : MutableListIterator<T> {

    private val offsets = LongArray(count)
    private var cursor = initialCursor

    init {
        val fixedElementSize = protocol.fixedSize
        var offset = MemoryLayouts.BYTE.byteSize() + MemoryLayouts.INT.byteSize()

        for (elementIndex in 0 until count) {
            offsets[elementIndex] = offset
            offset += fixedElementSize ?: protocol.calculateSize(segment, offset)
        }
    }

    override fun hasNext(): Boolean = cursor < offsets.size

    override fun next(): T {
        if (cursor >= offsets.size) throw NoSuchElementException()
        @Suppress("UNCHECKED_CAST")
        return protocol.read(segment, offsets[cursor++]) as T
    }

    override fun hasPrevious(): Boolean = cursor > 0

    override fun previous(): T {
        if (cursor <= 0) throw NoSuchElementException()
        @Suppress("UNCHECKED_CAST")
        return protocol.read(segment, offsets[--cursor]) as T
    }

    override fun nextIndex(): Int = cursor

    override fun previousIndex(): Int = cursor - 1

    override fun add(element: T): Unit = throw immutableListError()

    override fun remove(): Unit = throw immutableListError()

    override fun set(element: T): Unit = throw immutableListError()

    private fun immutableListError(): UnsupportedOperationException =
        UnsupportedOperationException("NativeListTag is an immutable view over a MemorySegment and cannot be modified.")

}
