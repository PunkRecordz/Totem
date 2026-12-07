package org.punkrecordz.totem.io.inspect

import org.punkrecordz.totem.ffi.TotemCodecSys
import org.punkrecordz.totem.ffi.TotemSys
import org.punkrecordz.totem.io.FileChannelIo
import org.punkrecordz.totem.io.compression.CompressionScratch
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout
import java.lang.ref.Reference
import java.nio.ByteOrder
import java.nio.channels.FileChannel

internal class GzipMemberIndex(
    val memberCompressedOffsets: LongArray,
    val memberUncompressedOffsets: LongArray,
    val totalUncompressedSize: Long,
)

internal object GzipPrefixInspector {

    fun inflateGzipPrefixOffHeap(
        inputSegment: MemorySegment,
        startCompressedOffset: Long,
        outputSegment: MemorySegment,
        outputOffset: Long,
        maxBytesToWrite: Long,
        initialBytesToSkip: Long = 0L,
    ): Long {
        if (maxBytesToWrite <= 0L) {
            return 0L
        }

        val scratch = CompressionScratch.get()
        val nativeInput = scratch.nativeSource(inputSegment)
        val destinationSlice = outputSegment.asSlice(outputOffset, maxBytesToWrite)

        return try {
            val producedBytes = TotemCodecSys.inflatePrefix(
                source = nativeInput,
                startOffset = startCompressedOffset,
                destination = destinationSlice,
                maxBytesToWrite = maxBytesToWrite,
                initialBytesToSkip = initialBytesToSkip,
            )

            maxOf(0L, producedBytes)
        } finally {
            Reference.reachabilityFence(inputSegment)
            Reference.reachabilityFence(nativeInput)
            Reference.reachabilityFence(outputSegment)
        }
    }

    fun buildGzipMemberIndex(inputSegment: MemorySegment): GzipMemberIndex? {
        val inputSize = inputSegment.byteSize()
        if (inputSize < 18L) {
            return null
        }

        val lastMemberUncompressedSize = inputSegment.get(
            ValueLayout.JAVA_INT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN),
            inputSize - 4L,
        ).toLong() and 0xFFFFFFFFL

        // individual members in multi-member streams are <= 16 mb; larger trailers indicate a monolithic stream
        if (lastMemberUncompressedSize > 16 * 1024 * 1024L) {
            return null
        }

        val compressedOffsets = TotemSys.scanGzipMemberOffsets(inputSegment)
        val memberCount = compressedOffsets.size
        if (memberCount <= 1) {
            return null
        }

        val uncompressedOffsets = LongArray(memberCount)
        var cumulativeUncompressed = 0L

        for (index in 0 until memberCount) {
            uncompressedOffsets[index] = cumulativeUncompressed
            val memberEnd = if (index + 1 < memberCount) compressedOffsets[index + 1] else inputSize
            val memberUncompressedSize = inputSegment.get(
                ValueLayout.JAVA_INT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN),
                memberEnd - 4L,
            ).toLong() and 0xFFFFFFFFL
            cumulativeUncompressed += memberUncompressedSize
        }

        return GzipMemberIndex(compressedOffsets, uncompressedOffsets, cumulativeUncompressed)
    }

    fun readChannelSlice(
        channel: FileChannel,
        fileOffset: Long,
        targetSlice: MemorySegment,
    ): Long = FileChannelIo.readSegmentUpTo(channel, fileOffset, targetSlice, targetSlice.byteSize())

}
