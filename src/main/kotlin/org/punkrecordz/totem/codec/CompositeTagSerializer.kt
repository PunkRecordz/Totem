package org.punkrecordz.totem.codec

import org.punkrecordz.totem.impl.native.NativeRootCompoundTag
import org.punkrecordz.totem.io.MemoryLayouts
import org.punkrecordz.totem.io.allocateUninitialized
import org.punkrecordz.totem.tag.CompoundTag
import org.punkrecordz.totem.tag.TagType
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.util.IdentityHashMap

object CompositeTagSerializer {

    private const val DEFAULT_LARGE_TAG_THRESHOLD_BYTES: Long = 1024 * 1024L

    fun serialize(
        rootName: String,
        rootCompound: CompoundTag,
        arena: Arena,
        largeTagThresholdBytes: Long = DEFAULT_LARGE_TAG_THRESHOLD_BYTES,
    ): List<MemorySegment> {
        if (rootCompound is NativeRootCompoundTag && rootCompound.rootName == rootName) {
            return listOf(rootCompound.rootSegment)
        }

        val largeCompoundCache = IdentityHashMap<CompoundTag, Boolean>()
        val nativeCompoundSizeCache = HashMap<MemorySegment, Long>()
        val hasLargeNativePayload = NativePayloadScanner.containsLargeNativeSegment(
            rootCompound,
            largeTagThresholdBytes,
            largeCompoundCache,
            nativeCompoundSizeCache,
        )

        if (!hasLargeNativePayload) {
            val headerSize =
                MemoryLayouts.BYTE.byteSize() + MemoryLayouts.SHORT.byteSize() + MemoryLayouts.stringByteLength(rootName)
            val contentSize = CompoundProtocol.sizeOf(rootCompound)
            val contiguousSegment = arena.allocateUninitialized(headerSize + contentSize)

            contiguousSegment.set(MemoryLayouts.BYTE, 0L, TagType.COMPOUND.id.toByte())
            val writtenNameLength = MemoryLayouts.writeString(contiguousSegment, MemoryLayouts.BYTE.byteSize(), rootName)
            CompoundProtocol.write(contiguousSegment, MemoryLayouts.BYTE.byteSize() + writtenNameLength, rootCompound)

            return listOf(contiguousSegment)
        }

        val writer = ChunkedCompoundWriter(
            arena = arena,
            largeTagThresholdBytes = largeTagThresholdBytes,
            largeCompoundCache = largeCompoundCache,
            nativeCompoundSizeCache = nativeCompoundSizeCache,
        )
        return writer.writeRoot(rootName, rootCompound)
    }

}
