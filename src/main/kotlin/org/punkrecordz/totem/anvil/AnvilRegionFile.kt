package org.punkrecordz.totem.anvil

import org.punkrecordz.totem.Totem
import org.punkrecordz.totem.tag.CompoundTag
import java.io.File
import java.io.Flushable
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment

class AnvilRegionFile(
    file: File,
    val writeMode: Boolean = false,
    val truncateExisting: Boolean = false,
    val compressionLevel: Int = DEFAULT_COMPRESSION_LEVEL,
    val parallelCompression: Boolean = false,
) : AutoCloseable, Flushable {

    @Deprecated("Binary compatibility constructor", level = DeprecationLevel.HIDDEN)
    constructor(
        file: File,
        writeMode: Boolean = false,
    ) : this(
        file = file,
        writeMode = writeMode,
        truncateExisting = false,
    )

    private val sectorTable: AnvilSectorTable = AnvilSectorTable()
    private val access: AnvilRegionAccess

    init {
        require(!truncateExisting || writeMode) {
            "truncateExisting requires writeMode = true."
        }
        require(compressionLevel in MIN_COMPRESSION_LEVEL..MAX_COMPRESSION_LEVEL) {
            "compressionLevel must be in $MIN_COMPRESSION_LEVEL..$MAX_COMPRESSION_LEVEL, but was $compressionLevel"
        }

        access = AnvilRegionAccess(
            file = file,
            writeMode = writeMode,
            truncateExisting = truncateExisting,
            parallelCompression = parallelCompression,
            compressionLevel = compressionLevel,
            sectorTable = sectorTable,
        )
    }

    fun listChunks(): List<ChunkCoordinate> = access.read { sectorTable.listPresentChunks() }

    fun readChunk(
        globalX: Int,
        globalZ: Int,
        targetArena: Arena,
    ): Pair<String, CompoundTag>? =
        AnvilRegionChunkOperations.readChunk(access, sectorTable, globalX, globalZ, targetArena)

    fun readDecompressedChunkSlice(
        chunkX: Int,
        chunkZ: Int,
    ): MemorySegment? = access.read { activeState ->
        AnvilRegionChunkOperations.readValidatedChunkPayload(activeState, sectorTable, chunkX, chunkZ)?.let { payload ->
            AnvilChunkReader.decompressTransient(payload)
        }
    }

    fun readChunkTransient(
        chunkX: Int,
        chunkZ: Int,
    ): Pair<String, CompoundTag>? {
        val transientNbtSlice = readDecompressedChunkSlice(chunkX, chunkZ) ?: return null
        return Totem.parseRootCompound(transientNbtSlice)
    }

    @JvmOverloads
    fun readCompressedChunk(
        chunkX: Int,
        chunkZ: Int,
        targetArena: Arena = Arena.ofAuto(),
    ): CompressedChunkPayload? =
        AnvilRegionChunkOperations.readCompressedChunk(access, sectorTable, chunkX, chunkZ, targetArena)

    fun forEachDecompressedChunk(
        parallel: Boolean = true,
        consumer: ChunkSliceConsumer,
    ) {
        if (!writeMode) {
            access.read { activeState ->
                val loadedState = activeState as AnvilRegionState.ReadOnlyLoaded
                AnvilBatchInflater.forEach(loadedState, sectorTable, parallel, consumer)
            }
            return
        }

        // writable regions release their lock between chunks so consumers may write back safely without deadlocking
        for (coordinate in listChunks()) {
            val uncompressedNbt = readDecompressedChunkSlice(coordinate.x, coordinate.z) ?: continue
            consumer.accept(coordinate.x, coordinate.z, uncompressedNbt)
        }
    }

    fun forEachChunkTransient(
        parallel: Boolean = true,
        consumer: TransientChunkConsumer,
    ) = forEachDecompressedChunk(parallel) { chunkX, chunkZ, uncompressedNbt ->
        val (rootName, compound) = Totem.parseRootCompound(uncompressedNbt)
        consumer.accept(chunkX, chunkZ, rootName, compound)
    }

    fun writeChunk(
        globalX: Int,
        globalZ: Int,
        rootName: String,
        tag: CompoundTag,
    ) {
        ensureWritableBeforeEncode()
        AnvilRegionChunkOperations.writeChunk(access, globalX, globalZ, rootName, tag, compressionLevel)
    }

    fun writeRawChunkNbt(
        chunkX: Int,
        chunkZ: Int,
        uncompressedNbt: MemorySegment,
    ) {
        ensureWritableBeforeEncode()
        AnvilRegionChunkOperations.writeRawChunkNbt(access, chunkX, chunkZ, uncompressedNbt, compressionLevel)
    }

    fun writeCompressedChunk(
        chunkX: Int,
        chunkZ: Int,
        compressedChunk: CompressedChunkPayload,
    ) {
        ensureWritableBeforeEncode()
        AnvilRegionChunkOperations.writeCompressedChunk(access, chunkX, chunkZ, compressedChunk)
    }

    fun copyChunkTo(
        target: AnvilRegionFile,
        chunkX: Int,
        chunkZ: Int,
    ): Boolean {
        target.ensureWritableBeforeEncode()
        val encodeScratch = AnvilChunkEncodeScratch.get()

        // frame into encodeScratch while holding the source read lock, then commit after releasing it (safe if target === this)
        val framedSectors = access.read { activeState ->
            val validatedPayload = AnvilRegionChunkOperations.readValidatedChunkPayload(
                activeState,
                sectorTable,
                chunkX,
                chunkZ,
            ) ?: return@read null
            encodeScratch.encodeCompressedToFramedSectors(validatedPayload.compressionCode, validatedPayload.payload)
        } ?: return false

        target.access.commitFramedSectors(AnvilSectorTable.getChunkIndex(chunkX, chunkZ), framedSectors)
        return true
    }

    fun writeFramedChunkSectors(
        chunkX: Int,
        chunkZ: Int,
        framedSectors: MemorySegment,
    ) {
        ensureWritableBeforeEncode()
        AnvilRegionChunkOperations.writeFramedChunkSectors(access, chunkX, chunkZ, framedSectors)
    }

    override fun flush() = access.flush()

    override fun close() = access.close()

    private fun ensureWritableBeforeEncode() {
        require(writeMode) { "Cannot write chunk on a read-only AnvilRegionFile mapping." }
        access.ensureOpen()
    }

    companion object {

        const val DEFAULT_COMPRESSION_LEVEL: Int = AnvilChunkEncodeScratch.DEFAULT_ZLIB_LEVEL
        const val MIN_COMPRESSION_LEVEL: Int = 0
        const val MAX_COMPRESSION_LEVEL: Int = 12

    }

}
