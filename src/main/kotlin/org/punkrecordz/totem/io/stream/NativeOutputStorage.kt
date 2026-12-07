package org.punkrecordz.totem.io.stream

import org.punkrecordz.totem.io.allocateUninitialized
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

internal class NativeOutputStorage(
    val arena: Arena,
    private val channel: FileChannel?,
) {

    private val chunkSize = 4 * 1024 * 1024L
    private val chunks = mutableListOf<MemorySegment>()
    private val initialMapSize = 128 * 1024 * 1024L
    private val singleByte = ByteBuffer.allocate(1)
    private var remapCount = 0

    var currentSegment: MemorySegment
        private set

    var position: Long = 0L
        private set

    var totalWritten: Long = 0L
        private set

    init {
        if (channel != null) {
            singleByte.clear()
            channel.write(singleByte, initialMapSize - 1)
            currentSegment = channel.map(FileChannel.MapMode.READ_WRITE, 0L, initialMapSize, arena)
        } else {
            currentSegment = arena.allocateUninitialized(chunkSize)
        }
    }

    fun advance(byteCount: Long) {
        position += byteCount
        totalWritten += byteCount
    }

    fun ensureCapacity(needed: Long) {
        require(needed >= 0L) {
            "Requested capacity size check ($needed) must be non-negative"
        }

        if (position + needed <= currentSegment.byteSize()) {
            return
        }

        if (channel != null) {
            val currentSize = currentSegment.byteSize()
            val newSize = maxOf(currentSize * 2L, position + needed)

            remapCount++
            if (remapCount > 3) {
                System.err.println(
                    StringBuilder().apply {
                        append("WARNING: NativeByteArrayOutputStream has remapped the memory-mapped file $remapCount times. ")
                        append("This can lead to significant virtual memory fragmentation and performance overhead. ")
                        append("Consider increasing 'initialMapSize' (currently ${initialMapSize / 1024 / 1024}MB) to accommodate large files.")
                    }.toString(),
                )
            }

            singleByte.clear()
            channel.write(singleByte, newSize - 1)
            currentSegment = channel.map(FileChannel.MapMode.READ_WRITE, 0L, newSize, arena)
        } else {
            chunks.add(currentSegment.asSlice(0L, position))
            val nextCapacity = maxOf(chunkSize, needed)
            currentSegment = arena.allocateUninitialized(nextCapacity)
            position = 0L
        }
    }

    fun toContiguousSegment(targetArena: Arena): MemorySegment {
        val result = targetArena.allocateUninitialized(totalWritten)
        var offset = 0L

        for (chunk in chunks) {
            MemorySegment.copy(chunk, 0L, result, offset, chunk.byteSize())
            offset += chunk.byteSize()
        }

        if (position > 0L) {
            MemorySegment.copy(currentSegment, 0L, result, offset, position)
        }

        return result
    }

    fun toSegmentSlices(): List<MemorySegment> {
        if (chunks.isEmpty()) {
            return if (position > 0L) listOf(currentSegment.asSlice(0L, position)) else emptyList()
        }

        val slices = ArrayList<MemorySegment>(chunks.size + 1)
        slices.addAll(chunks)
        if (position > 0L) {
            slices.add(currentSegment.asSlice(0L, position))
        }

        return slices
    }

}
