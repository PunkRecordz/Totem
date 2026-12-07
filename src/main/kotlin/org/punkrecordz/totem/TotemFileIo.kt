package org.punkrecordz.totem

import org.punkrecordz.totem.codec.CompositeTagSerializer
import org.punkrecordz.totem.impl.native.NativeRootCompoundTag
import org.punkrecordz.totem.io.FileChannelIo
import org.punkrecordz.totem.io.compression.Compression
import org.punkrecordz.totem.io.compression.CompressionType
import org.punkrecordz.totem.io.compression.GzipCompression
import org.punkrecordz.totem.io.stream.BinaryTagWriter
import org.punkrecordz.totem.io.stream.NativeBinaryTagWriter
import org.punkrecordz.totem.io.stream.NativeByteArrayOutputStream
import org.punkrecordz.totem.tag.CompoundTag
import org.punkrecordz.totem.tag.TagType
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.ref.Reference
import java.nio.channels.FileChannel
import java.nio.file.Path
import java.nio.file.StandardOpenOption

internal object TotemFileIo {

    fun saveCompoundToPath(
        name: String,
        root: CompoundTag,
        path: Path,
        compression: Compression,
    ) {
        if (compression is GzipCompression) {
            if (root is NativeRootCompoundTag && root.rootName == name) {
                val transientCompressed = compression.compressTransient(root.rootSegment)
                try {
                    writeSegmentToFile(path, transientCompressed)
                } finally {
                    Reference.reachabilityFence(transientCompressed)
                    Reference.reachabilityFence(root)
                    compression.trimTransientResultIfOversized(transientCompressed.byteSize())
                }
                return
            }

            Arena.ofConfined().use { temporaryArena ->
                val slices = CompositeTagSerializer.serialize(name, root, temporaryArena)
                val transientCompressed = compression.compressTransient(slices)
                try {
                    writeSegmentToFile(path, transientCompressed)
                } finally {
                    Reference.reachabilityFence(transientCompressed)
                    Reference.reachabilityFence(slices)
                    compression.trimTransientResultIfOversized(transientCompressed.byteSize())
                }
            }
            return
        }

        Arena.ofConfined().use { arena ->
            val segment = Totem.save(name, root, arena, compression)
            writeSegmentToFile(path, segment)
        }
    }

    fun writeDsl(
        path: Path,
        rootName: String?,
        compression: Compression,
        block: BinaryTagWriter.() -> Unit,
    ) {
        if (compression === CompressionType.NONE) {
            val channel = FileChannel.open(
                path,
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
                StandardOpenOption.READ,
                StandardOpenOption.TRUNCATE_EXISTING,
            )

            channel.use { activeChannel ->
                val totalWritten = Arena.ofConfined().use { temporaryArena ->
                    val outputStream = NativeByteArrayOutputStream(temporaryArena, activeChannel)
                    buildDsl(outputStream, rootName, block)
                    outputStream.totalWritten
                }
                activeChannel.truncate(totalWritten)
            }
            return
        }

        Arena.ofConfined().use { temporaryArena ->
            val outputStream = NativeByteArrayOutputStream(temporaryArena, null)
            buildDsl(outputStream, rootName, block)

            val slices = outputStream.toSegmentSlices()
            if (compression is GzipCompression) {
                val compressedTransient = compression.compressTransient(slices)
                try {
                    writeSegmentToFile(path, compressedTransient)
                } finally {
                    Reference.reachabilityFence(compressedTransient)
                    Reference.reachabilityFence(slices)
                    compression.trimTransientResultIfOversized(compressedTransient.byteSize())
                }
            } else {
                val compressedSegment = compression.compress(slices, temporaryArena)
                writeSegmentToFile(path, compressedSegment)
            }
        }
    }

    fun writeSegmentToFile(
        path: Path,
        segment: MemorySegment,
    ) {
        FileChannel.open(
            path,
            StandardOpenOption.CREATE,
            StandardOpenOption.WRITE,
            StandardOpenOption.TRUNCATE_EXISTING,
        ).use { activeChannel ->
            FileChannelIo.writeSegmentFullyAt(
                fileChannel = activeChannel,
                fileOffset = 0L,
                sourceSegment = segment,
                bufferOffset = 0L,
                byteCount = segment.byteSize(),
                description = "NBT file payload",
            )
        }
    }

    fun mapFileReadOnly(
        path: Path,
        arena: Arena,
    ): MemorySegment = FileChannel.open(path, StandardOpenOption.READ).use { activeChannel ->
        activeChannel.map(FileChannel.MapMode.READ_ONLY, 0L, activeChannel.size(), arena)
    }

    private inline fun buildDsl(
        outputStream: NativeByteArrayOutputStream,
        rootName: String?,
        block: BinaryTagWriter.() -> Unit,
    ) {
        val writer = NativeBinaryTagWriter(outputStream)

        outputStream.writeByte(TagType.COMPOUND.id.toByte())
        if (rootName != null) {
            outputStream.writeString(rootName)
        } else {
            outputStream.writeShort(0)
        }
        writer.block()
        outputStream.writeByte(TagType.END.id.toByte())
    }

}
