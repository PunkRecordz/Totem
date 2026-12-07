package org.punkrecordz.totem.io.inspect

import org.punkrecordz.totem.Totem
import org.punkrecordz.totem.io.allocateUninitialized
import org.punkrecordz.totem.io.compression.CompressionType
import org.punkrecordz.totem.io.memory.OffHeapScratchBuffer
import org.punkrecordz.totem.tag.CompoundTag
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.nio.channels.FileChannel
import java.nio.file.Path
import java.nio.file.StandardOpenOption

internal object NbtHeaderInspector {

    fun inspect(
        path: Path,
        arena: Arena,
        maxUncompressedBytes: Long,
    ): Pair<String, CompoundTag> = FileChannel.open(path, StandardOpenOption.READ).use { activeChannel ->
        val fileSize = activeChannel.size()
        require(fileSize >= 3L) { "File size is too small to be valid NBT: $fileSize bytes" }

        // read a lightweight 16 kb prefix initially to avoid os mmap/unmap overhead
        val initialReadLength = minOf(fileSize, 16 * 1024L)
        val prefixSegment = OffHeapScratchBuffer.getCompressionBuffer().acquire(initialReadLength)
        val actualPrefixBytes = GzipPrefixInspector.readChannelSlice(activeChannel, 0L, prefixSegment)

        inspectFromSource(
            sourceSegment = prefixSegment.asSlice(0L, actualPrefixBytes),
            sourceChannel = activeChannel,
            sourceTotalSize = fileSize,
            arena = arena,
            maxUncompressedBytes = maxUncompressedBytes,
        )
    }

    fun inspect(
        segment: MemorySegment,
        arena: Arena,
        maxUncompressedBytes: Long,
    ): Pair<String, CompoundTag> {
        require(segment.byteSize() >= 3L) {
            "Segment size is too small to be valid NBT: ${segment.byteSize()} bytes"
        }

        return inspectFromSource(segment, null, segment.byteSize(), arena, maxUncompressedBytes)
    }

    private fun inspectFromSource(
        sourceSegment: MemorySegment,
        sourceChannel: FileChannel?,
        sourceTotalSize: Long,
        arena: Arena,
        maxUncompressedBytes: Long,
    ): Pair<String, CompoundTag> {
        val activeCompression = Totem.detectCompression(sourceSegment)
        val scratchOutputSegment = OffHeapScratchBuffer.getSerializationBuffer().acquire(maxUncompressedBytes)
        val initialTargetBytes = minOf(1024L, maxUncompressedBytes)

        val initialBytesRead = if (activeCompression === CompressionType.NONE) {
            val copyLength = minOf(sourceSegment.byteSize(), initialTargetBytes)
            MemorySegment.copy(sourceSegment, 0L, scratchOutputSegment, 0L, copyLength)
            copyLength
        } else {
            GzipPrefixInspector.inflateGzipPrefixOffHeap(
                inputSegment = sourceSegment,
                startCompressedOffset = 0L,
                outputSegment = scratchOutputSegment,
                outputOffset = 0L,
                maxBytesToWrite = initialTargetBytes,
            )
        }

        if (initialBytesRead < 3L) {
            throw IllegalArgumentException("Stream contained insufficient data for NBT header: $initialBytesRead bytes")
        }

        val reader = NbtInspectReader(
            sourceSegment = sourceSegment,
            sourceChannel = sourceChannel,
            sourceTotalSize = sourceTotalSize,
            isGzip = activeCompression !== CompressionType.NONE,
            outputSegment = scratchOutputSegment,
            initialBytesRead = initialBytesRead,
            maxUncompressedBytes = maxUncompressedBytes,
        )

        val sanitizedBytes = reader.use { activeReader ->
            NbtElisionWalker.sanitizeAndElideInspectSegment(activeReader)
        }

        val inspectedSegment = arena.allocateUninitialized(sanitizedBytes)
        MemorySegment.copy(scratchOutputSegment, 0L, inspectedSegment, 0L, sanitizedBytes)

        return Totem.parseRootCompound(inspectedSegment)
    }

}
