package org.punkrecordz.totem.anvil

import org.punkrecordz.totem.io.compression.CompressionScratch
import java.lang.foreign.MemorySegment
import java.nio.ByteBuffer

internal class GrowableScratchBuffer(
    initialCapacityBytes: Long,
    private val maxRetainedBytes: Long,
) {

    var retainedSegment: MemorySegment = CompressionScratch.allocateAligned(initialCapacityBytes)
        private set

    var retainedByteBuffer: ByteBuffer = retainedSegment.asByteBuffer()
        private set

    fun acquire(requiredBytes: Long): MemorySegment {
        if (requiredBytes <= retainedSegment.byteSize()) {
            return retainedSegment
        }
        if (requiredBytes > maxRetainedBytes) {
            return CompressionScratch.allocateAligned(requiredBytes)
        }

        var nextCapacity = retainedSegment.byteSize()
        while (nextCapacity < requiredBytes) {
            nextCapacity = minOf(maxRetainedBytes, nextCapacity * 2L)
        }

        val grownSegment = CompressionScratch.allocateAligned(nextCapacity)
        retainedSegment = grownSegment
        retainedByteBuffer = grownSegment.asByteBuffer()

        return grownSegment
    }

}
