package org.punkrecordz.totem

import org.punkrecordz.totem.codec.CompoundProtocol
import org.punkrecordz.totem.codec.ProtocolRegistry
import org.punkrecordz.totem.impl.native.NativeRootCompoundTag
import org.punkrecordz.totem.io.FileChannelIo
import org.punkrecordz.totem.io.MemoryLayouts
import org.punkrecordz.totem.io.allocateUninitialized
import org.punkrecordz.totem.io.compression.Compression
import org.punkrecordz.totem.io.compression.CompressionScratch
import org.punkrecordz.totem.io.compression.CompressionType
import org.punkrecordz.totem.tag.CompoundTag
import org.punkrecordz.totem.tag.TagType
import org.punkrecordz.totem.tag.contract.Tag
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout
import java.nio.channels.FileChannel
import java.nio.file.Path
import java.nio.file.StandardOpenOption

internal object TotemTagIo {

    fun parseRootCompound(nbtSegment: MemorySegment): Pair<String, CompoundTag> {
        val rootTypeId = nbtSegment.get(MemoryLayouts.BYTE, 0L).toInt()
        require(rootTypeId == TagType.COMPOUND.id) {
            "Expected root Compound tag (${TagType.COMPOUND.id}), but found ID: $rootTypeId"
        }

        val nameLength = nbtSegment.get(MemoryLayouts.SHORT, 1L).toInt() and 0xFFFF
        val headerSize = MemoryLayouts.BYTE.byteSize() + MemoryLayouts.SHORT.byteSize() + nameLength

        require(nbtSegment.byteSize() >= headerSize) {
            "NBT segment size (${nbtSegment.byteSize()}) is smaller than root header ($headerSize)"
        }

        val rootName = MemoryLayouts.readString(nbtSegment, 1L)
        val contentSegment = nbtSegment.asSlice(headerSize)
        val rootTag = CompoundProtocol.read(contentSegment, 0L)

        return rootName to NativeRootCompoundTag(nbtSegment, rootName, rootTag)
    }

    fun detectCompression(segment: MemorySegment): Compression {
        if (segment.byteSize() < 2L) return CompressionType.NONE

        return when (segment.get(MemoryLayouts.SHORT, 0L).toInt() and 0xFFFF) {
            0x1F8B -> CompressionType.GZIP
            0x7801, 0x785E, 0x789C, 0x78DA -> CompressionType.ZLIB
            else -> CompressionType.NONE
        }
    }

    fun loadRootFromFile(
        path: Path,
        arena: Arena,
        compression: Compression?,
    ): Pair<String, CompoundTag> = loadDecompressedFile(path, arena, compression) { nbtSegment ->
        parseRootCompound(nbtSegment)
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : Tag> loadTagFromFile(
        path: Path,
        arena: Arena,
        compression: Compression?,
    ): T = loadDecompressedFile(path, arena, compression) { nbtSegment ->
        val rootTypeId = nbtSegment.get(MemoryLayouts.BYTE, 0L).toInt()
        val protocol = ProtocolRegistry.getOrThrow(rootTypeId)

        protocol.read(nbtSegment, MemoryLayouts.BYTE.byteSize()) as T
    }

    private inline fun <R> loadDecompressedFile(
        path: Path,
        targetArena: Arena,
        compression: Compression?,
        consume: (MemorySegment) -> R,
    ): R {
        FileChannel.open(path, StandardOpenOption.READ).use { readChannel ->
            val fileSize = readChannel.size()
            if (fileSize in 1L..CompressionScratch.MAX_OUTPUT_CAPACITY_BYTES) {
                val readBuffer = CompressionScratch.get().acquireFileReadBuffer(fileSize)
                val bytesRead = FileChannelIo.readSegmentUpTo(readChannel, 0L, readBuffer, fileSize)
                val sourceSegment = readBuffer.asSlice(0L, bytesRead)
                val nbtSegment = decompressLoadedSegment(sourceSegment, targetArena, compression)

                return consume(nbtSegment)
            }

            return Arena.ofConfined().use { mapArena ->
                val mappedSegment = readChannel.map(FileChannel.MapMode.READ_ONLY, 0L, fileSize, mapArena)
                val nbtSegment = decompressLoadedSegment(mappedSegment, targetArena, compression)

                consume(nbtSegment)
            }
        }
    }

    fun writeUncompressedCompound(
        segment: MemorySegment,
        name: String,
        root: CompoundTag,
        precalculatedSize: Long = -1L,
    ) {
        segment.set(MemoryLayouts.BYTE, 0L, TagType.COMPOUND.id.toByte())
        val writtenLength = MemoryLayouts.writeString(segment, MemoryLayouts.BYTE.byteSize(), name)
        CompoundProtocol.write(segment, MemoryLayouts.BYTE.byteSize() + writtenLength, root, precalculatedSize)
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : Tag> loadTag(
        segment: MemorySegment,
        arena: Arena,
        compression: Compression?,
    ): T {
        val activeCompression = compression ?: detectCompression(segment)
        val nbtSegment = activeCompression.decompress(segment, arena)

        val rootTypeId = nbtSegment.get(MemoryLayouts.BYTE, 0L).toInt()
        val protocol = ProtocolRegistry.getOrThrow(rootTypeId)

        return protocol.read(nbtSegment, MemoryLayouts.BYTE.byteSize()) as T
    }

    fun saveTag(
        tag: Tag,
        arena: Arena,
        compression: Compression,
    ): MemorySegment {
        val protocol = ProtocolRegistry.getOrThrow(tag.key.id)
        val totalSize = MemoryLayouts.BYTE.byteSize() + protocol.sizeOf(tag)

        if (compression === CompressionType.NONE) {
            val uncompressedSegment = arena.allocateUninitialized(totalSize)
            writeUncompressedTag(uncompressedSegment, tag)
            return uncompressedSegment
        }

        return Arena.ofConfined().use { temporaryArena ->
            val uncompressedSegment = temporaryArena.allocateUninitialized(totalSize)
            writeUncompressedTag(uncompressedSegment, tag)
            compression.compress(uncompressedSegment, arena)
        }
    }

    fun saveTagToByteArray(
        tag: Tag,
        compression: Compression,
    ): ByteArray = Arena.ofConfined().use { arena ->
        saveTag(tag, arena, compression).toArray(ValueLayout.JAVA_BYTE)
    }

    private fun decompressLoadedSegment(
        sourceSegment: MemorySegment,
        targetArena: Arena,
        compression: Compression?,
    ): MemorySegment {
        val activeCompression = compression ?: detectCompression(sourceSegment)
        val decompressedSegment = activeCompression.decompress(sourceSegment, targetArena)
        if (decompressedSegment !== sourceSegment) {
            return decompressedSegment
        }

        val byteSize = decompressedSegment.byteSize()
        val ownedSegment = targetArena.allocateUninitialized(byteSize)
        if (byteSize > 0L) {
            MemorySegment.copy(decompressedSegment, 0L, ownedSegment, 0L, byteSize)
        }

        return ownedSegment
    }

    private fun writeUncompressedTag(
        segment: MemorySegment,
        tag: Tag,
    ) {
        segment.set(MemoryLayouts.BYTE, 0L, tag.key.id.toByte())
        val protocol = ProtocolRegistry.getOrThrow(tag.key.id)
        protocol.write(segment, MemoryLayouts.BYTE.byteSize(), tag)
    }

}
