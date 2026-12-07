package org.punkrecordz.totem.anvil

import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout
import java.nio.ByteOrder

internal class AnvilSectorTable {

    val offsets: IntArray = IntArray(CHUNK_COUNT)
    val timestamps: IntArray = IntArray(CHUNK_COUNT)

    private val allocator = AnvilSectorAllocator()

    fun loadFromSegment(
        segment: MemorySegment?,
        loadForWrite: Boolean = true,
    ) {
        if (segment == null || segment.byteSize() < HEADER_SIZE.toLong()) {
            return
        }

        MemorySegment.copy(segment, BIG_ENDIAN_INT, 0L, offsets, 0, CHUNK_COUNT)

        if (loadForWrite) {
            MemorySegment.copy(segment, BIG_ENDIAN_INT, SECTOR_SIZE.toLong(), timestamps, 0, CHUNK_COUNT)
            allocator.recalculate(offsets)
        }
    }

    fun writeHeadersToSegment(segment: MemorySegment) {
        MemorySegment.copy(offsets, 0, segment, BIG_ENDIAN_INT, 0L, CHUNK_COUNT)
        MemorySegment.copy(timestamps, 0, segment, BIG_ENDIAN_INT, SECTOR_SIZE.toLong(), CHUNK_COUNT)
    }

    fun listPresentChunks(): List<ChunkCoordinate> {
        val chunks = ArrayList<ChunkCoordinate>()
        offsets.forEachIndexed { index, entry ->
            if (entry != 0) {
                chunks.add(
                    ChunkCoordinate(
                        x = index and 31,
                        z = index ushr 5,
                    ),
                )
            }
        }

        return chunks
    }

    fun hasAnyChunk(
        firstChunkIndex: Int,
        chunkCount: Int,
    ): Boolean {
        val endIndex = minOf(CHUNK_COUNT, firstChunkIndex + chunkCount)
        for (chunkIndex in firstChunkIndex until endIndex) {
            if (offsets[chunkIndex] != 0) {
                return true
            }
        }

        return false
    }

    fun countPresentChunks(
        firstChunkIndex: Int,
        chunkCount: Int,
    ): Int {
        val endIndex = minOf(CHUNK_COUNT, firstChunkIndex + chunkCount)
        var count = 0
        for (chunkIndex in firstChunkIndex until endIndex) {
            if (offsets[chunkIndex] != 0) {
                count += 1
            }
        }

        return count
    }

    fun sumSectorBytes(
        firstChunkIndex: Int,
        chunkCount: Int,
    ): Long {
        val endIndex = minOf(CHUNK_COUNT, firstChunkIndex + chunkCount)
        var totalSectors = 0L
        for (chunkIndex in firstChunkIndex until endIndex) {
            val entry = offsets[chunkIndex]
            if (entry != 0) {
                totalSectors += (entry and 0xFF).toLong()
            }
        }

        return totalSectors * SECTOR_SIZE.toLong()
    }

    fun setChunkEntrySequential(
        chunkIndex: Int,
        sectorOffset: Int,
        requiredSectors: Int,
        timestampSeconds: Int = currentEpochSeconds(),
    ) {
        check(sectorOffset in HEADER_SECTORS..MAX_SECTOR_OFFSET) {
            "Sequential sector offset $sectorOffset is out of valid Anvil range"
        }

        offsets[chunkIndex] = (sectorOffset shl 8) or requiredSectors
        timestamps[chunkIndex] = timestampSeconds
    }

    fun allocateChunkSectors(
        chunkIndex: Int,
        requiredSectors: Int,
    ): Int {
        allocator.releasePrevious(offsets[chunkIndex])

        val newSectorOffset = allocator.allocate(requiredSectors)
        check(newSectorOffset <= MAX_SECTOR_OFFSET) {
            "Allocated sector offset $newSectorOffset exceeds 24-bit Anvil sector limit"
        }

        offsets[chunkIndex] = (newSectorOffset shl 8) or requiredSectors
        timestamps[chunkIndex] = currentEpochSeconds()

        return newSectorOffset
    }

    internal fun currentEpochSeconds(): Int = (System.currentTimeMillis() / 1000L).toInt()

    companion object {

        const val SECTOR_SIZE: Int = 4096
        const val HEADER_SECTORS: Int = 2
        const val HEADER_SIZE: Int = SECTOR_SIZE * HEADER_SECTORS
        const val CHUNK_COUNT: Int = 1024
        const val COMPRESSION_GZIP: Int = CompressedChunkPayload.COMPRESSION_GZIP
        const val COMPRESSION_DEFLATE: Int = CompressedChunkPayload.COMPRESSION_ZLIB
        const val COMPRESSION_NONE: Int = CompressedChunkPayload.COMPRESSION_NONE

        private const val MAX_SECTOR_OFFSET: Int = 0xFFFFFF

        val BIG_ENDIAN_INT: ValueLayout.OfInt =
            ValueLayout.JAVA_INT_UNALIGNED.withOrder(ByteOrder.BIG_ENDIAN)

        fun getChunkIndex(
            chunkX: Int,
            chunkZ: Int,
        ): Int {
            val localX = chunkX and 31
            val localZ = chunkZ and 31
            return localX or (localZ shl 5)
        }

    }

}
