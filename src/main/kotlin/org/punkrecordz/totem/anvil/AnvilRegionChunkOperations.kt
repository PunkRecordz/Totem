package org.punkrecordz.totem.anvil

import org.punkrecordz.totem.Totem
import org.punkrecordz.totem.io.allocateUninitialized
import org.punkrecordz.totem.io.compression.CompressionType
import org.punkrecordz.totem.tag.CompoundTag
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment

internal object AnvilRegionChunkOperations {

    fun readChunk(
        access: AnvilRegionAccess,
        sectorTable: AnvilSectorTable,
        globalX: Int,
        globalZ: Int,
        targetArena: Arena,
    ): Pair<String, CompoundTag>? = access.read { activeState ->
        val validatedPayload = readValidatedChunkPayload(activeState, sectorTable, globalX, globalZ)
            ?: return@read null
        val payloadSlice = validatedPayload.payload

        val ownedNbtSegment = when (validatedPayload.compressionCode) {
            CompressedChunkPayload.COMPRESSION_GZIP -> CompressionType.GZIP.decompress(payloadSlice, targetArena)
            CompressedChunkPayload.COMPRESSION_ZLIB -> CompressionType.ZLIB.decompress(payloadSlice, targetArena)
            // copied so the returned view never aliases a recycled pooled region buffer
            else -> targetArena.allocateUninitialized(payloadSlice.byteSize()).copyFrom(payloadSlice)
        }

        Totem.parseRootCompound(ownedNbtSegment)
    }

    fun readCompressedChunk(
        access: AnvilRegionAccess,
        sectorTable: AnvilSectorTable,
        chunkX: Int,
        chunkZ: Int,
        targetArena: Arena,
    ): CompressedChunkPayload? = access.read { activeState ->
        readValidatedChunkPayload(activeState, sectorTable, chunkX, chunkZ)?.let { transientPayload ->
            val payloadBytes = transientPayload.payload.byteSize()
            val ownedPayload = targetArena.allocateUninitialized(payloadBytes)
            if (payloadBytes > 0L) {
                MemorySegment.copy(transientPayload.payload, 0L, ownedPayload, 0L, payloadBytes)
            }

            CompressedChunkPayload(transientPayload.compressionCode, ownedPayload)
        }
    }

    fun writeChunk(
        access: AnvilRegionAccess,
        globalX: Int,
        globalZ: Int,
        rootName: String,
        tag: CompoundTag,
        compressionLevel: Int,
    ) {
        val chunkIndex = AnvilSectorTable.getChunkIndex(globalX, globalZ)
        val rawNbt = AnvilChunkEncodeScratch.get().serializeCompound(rootName, tag)

        when (access.isStaging) {
            true -> access.stageRawChunk(chunkIndex, rawNbt)
            false -> access.commitRawChunkNbt(chunkIndex, rawNbt, compressionLevel)
        }
    }

    fun writeRawChunkNbt(
        access: AnvilRegionAccess,
        chunkX: Int,
        chunkZ: Int,
        uncompressedNbt: MemorySegment,
        compressionLevel: Int,
    ) {
        val chunkIndex = AnvilSectorTable.getChunkIndex(chunkX, chunkZ)

        when (access.isStaging) {
            true -> access.stageRawChunk(chunkIndex, uncompressedNbt)
            false -> access.commitRawChunkNbt(chunkIndex, uncompressedNbt, compressionLevel)
        }
    }

    fun writeCompressedChunk(
        access: AnvilRegionAccess,
        chunkX: Int,
        chunkZ: Int,
        compressedChunk: CompressedChunkPayload,
    ) = access.commitCompressedChunk(AnvilSectorTable.getChunkIndex(chunkX, chunkZ), compressedChunk)

    fun writeFramedChunkSectors(
        access: AnvilRegionAccess,
        chunkX: Int,
        chunkZ: Int,
        framedSectors: MemorySegment,
    ) {
        val byteSize = framedSectors.byteSize()
        require(byteSize > 0L && byteSize % AnvilSectorTable.SECTOR_SIZE.toLong() == 0L) {
            "Framed chunk sectors size ($byteSize bytes) must be a positive multiple of ${AnvilSectorTable.SECTOR_SIZE}."
        }

        val requiredSectors = (byteSize / AnvilSectorTable.SECTOR_SIZE.toLong()).toInt()
        require(requiredSectors <= AnvilChunkEncodeScratch.MAX_CHUNK_SECTORS) {
            "Framed chunk sectors count ($requiredSectors) exceeds maximum limit of ${AnvilChunkEncodeScratch.MAX_CHUNK_SECTORS} sectors."
        }

        access.commitFramedSectors(AnvilSectorTable.getChunkIndex(chunkX, chunkZ), framedSectors)
    }

    fun readValidatedChunkPayload(
        activeState: AnvilRegionState,
        sectorTable: AnvilSectorTable,
        chunkX: Int,
        chunkZ: Int,
    ): CompressedChunkPayload? {
        val chunkIndex = AnvilSectorTable.getChunkIndex(chunkX, chunkZ)
        return AnvilChunkReader.readValidatedPayload(activeState, sectorTable.offsets[chunkIndex])
    }

}
