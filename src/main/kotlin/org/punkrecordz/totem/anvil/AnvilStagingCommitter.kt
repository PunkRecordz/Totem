package org.punkrecordz.totem.anvil

import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout

internal object AnvilStagingCommitter {

    fun emitFramedChunks(
        stagedCount: Int,
        chunkIndices: IntArray,
        sectorCountSegment: MemorySegment,
        framedSegment: MemorySegment,
        commit: (chunkIndex: Int, framedSectors: MemorySegment) -> Unit,
    ) {
        val oversizedChunks = ArrayList<Int>()
        var frameOffset = 0L

        for (slot in 0 until stagedCount) {
            val sectorCount = sectorCountSegment.getAtIndex(ValueLayout.JAVA_INT, slot.toLong())
            if (sectorCount <= 0) {
                oversizedChunks.add(chunkIndices[slot])
                continue
            }

            val frameBytes = sectorCount.toLong() * AnvilSectorTable.SECTOR_SIZE
            commit(chunkIndices[slot], framedSegment.asSlice(frameOffset, frameBytes))
            frameOffset += frameBytes
        }

        require(oversizedChunks.isEmpty()) {
            val coordinates = oversizedChunks.joinToString { chunkIndex -> "(${chunkIndex and 31}, ${chunkIndex ushr 5})" }
            "Chunks $coordinates compress beyond the Anvil limit of ${AnvilChunkEncodeScratch.MAX_CHUNK_SECTORS} sectors and were not written."
        }
    }

}
