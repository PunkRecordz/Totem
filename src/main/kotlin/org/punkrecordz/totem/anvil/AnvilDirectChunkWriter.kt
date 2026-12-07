package org.punkrecordz.totem.anvil

import org.punkrecordz.totem.ffi.TotemAnvilCodecSys
import org.punkrecordz.totem.ffi.TotemCodecSys
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout
import java.lang.ref.Reference

internal object AnvilDirectChunkWriter {

    fun writeRawNbt(
        state: AnvilRegionState.SequentialBufferedWrite,
        sectorTable: AnvilSectorTable,
        chunkIndex: Int,
        uncompressedNbt: MemorySegment,
        compressionLevel: Int,
    ) {
        val uncompressedBytes = uncompressedNbt.byteSize()
        require(uncompressedBytes >= 3L && uncompressedBytes <= Int.MAX_VALUE.toLong()) {
            "Uncompressed chunk NBT size ($uncompressedBytes bytes) must be in 3..${Int.MAX_VALUE}"
        }

        val scratch = AnvilChunkEncodeScratch.get()
        val nativeSource = when {
            uncompressedNbt.isNative &&
                uncompressedNbt.address() != 0L &&
                !aliasesBuffer(uncompressedNbt, state.pooledBuffer.segment) -> uncompressedNbt
            else -> scratch.stageNativeSource(uncompressedNbt)
        }

        val frameBound = TotemAnvilCodecSys.frameBound(uncompressedBytes)
        if (frameBound > state.pooledBuffer.capacityBytes) {
            val framedSectors = scratch.encodeRawNbtToFramedSectors(nativeSource, compressionLevel)
            AnvilChunkCommitter.commit(state, sectorTable, chunkIndex, framedSectors)
            return
        }

        if (state.bufferWritePosition + frameBound > state.pooledBuffer.capacityBytes) {
            state.flushCurrentBlock(sectorTable)
        }

        val destinationSlice = state.pooledBuffer.segment.asSlice(state.bufferWritePosition, frameBound)
        val paddedBytes = try {
            TotemAnvilCodecSys.frameChunk(compressionLevel, nativeSource, destinationSlice)
        } finally {
            Reference.reachabilityFence(uncompressedNbt)
            Reference.reachabilityFence(nativeSource)
            Reference.reachabilityFence(state.pooledBuffer)
        }

        when {
            paddedBytes > 0L -> state.recordDirectFramedWrite(sectorTable, chunkIndex, paddedBytes)
            paddedBytes == TotemCodecSys.STATUS_CHUNK_TOO_LARGE -> throw IllegalArgumentException(
                "Chunk of $uncompressedBytes raw NBT bytes compresses beyond the Anvil limit of " +
                    "${AnvilChunkEncodeScratch.MAX_CHUNK_SECTORS} sectors.",
            )
            else -> throw IllegalStateException(
                "Failed to ZLIB-frame chunk payload of $uncompressedBytes bytes (native status $paddedBytes)",
            )
        }
    }

    fun writeCompressed(
        state: AnvilRegionState.SequentialBufferedWrite,
        sectorTable: AnvilSectorTable,
        chunkIndex: Int,
        compressionCode: Int,
        compressedPayload: MemorySegment,
    ) {
        val payloadBytes = compressedPayload.byteSize()
        val framedBytes = AnvilChunkEncodeScratch.CHUNK_HEADER_BYTES.toLong() + payloadBytes
        val sectorSize = AnvilSectorTable.SECTOR_SIZE.toLong()
        val paddedBytes = (framedBytes + sectorSize - 1L) / sectorSize * sectorSize

        require(payloadBytes > 0L && paddedBytes / sectorSize <= AnvilChunkEncodeScratch.MAX_CHUNK_SECTORS) {
            "Compressed chunk payload of $payloadBytes bytes must be non-empty and fit in " +
                "${AnvilChunkEncodeScratch.MAX_CHUNK_SECTORS} sectors."
        }

        if (
            aliasesBuffer(compressedPayload, state.pooledBuffer.segment) ||
            paddedBytes > state.pooledBuffer.capacityBytes
        ) {
            val framedSectors = AnvilChunkEncodeScratch.get()
                .encodeCompressedToFramedSectors(compressionCode, compressedPayload)
            AnvilChunkCommitter.commit(state, sectorTable, chunkIndex, framedSectors)
            return
        }

        if (state.bufferWritePosition + paddedBytes > state.pooledBuffer.capacityBytes) {
            state.flushCurrentBlock(sectorTable)
        }

        val writeOffset = state.bufferWritePosition
        val targetSegment = state.pooledBuffer.segment
        targetSegment.set(AnvilSectorTable.BIG_ENDIAN_INT, writeOffset, (payloadBytes + 1L).toInt())
        targetSegment.set(ValueLayout.JAVA_BYTE, writeOffset + 4L, compressionCode.toByte())
        MemorySegment.copy(
            compressedPayload,
            0L,
            targetSegment,
            writeOffset + AnvilChunkEncodeScratch.CHUNK_HEADER_BYTES.toLong(),
            payloadBytes,
        )
        targetSegment.asSlice(writeOffset + framedBytes, paddedBytes - framedBytes).fill(0.toByte())

        state.recordDirectFramedWrite(sectorTable, chunkIndex, paddedBytes)
    }

    private fun aliasesBuffer(
        segment: MemorySegment,
        bufferSegment: MemorySegment,
    ): Boolean {
        if (!segment.isNative) {
            return false
        }

        val address = segment.address()
        val base = bufferSegment.address()
        return address >= base && address < base + bufferSegment.byteSize()
    }

}
