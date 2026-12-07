package org.punkrecordz.totem.codec

import org.punkrecordz.totem.impl.native.NativeCompoundTag
import org.punkrecordz.totem.io.MemoryLayouts
import org.punkrecordz.totem.io.allocateUninitialized
import org.punkrecordz.totem.tag.CompoundTag
import org.punkrecordz.totem.tag.TagType
import org.punkrecordz.totem.tag.contract.Tag
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.util.IdentityHashMap

internal class ChunkedCompoundWriter(
    private val arena: Arena,
    private val largeTagThresholdBytes: Long,
    private val largeCompoundCache: IdentityHashMap<CompoundTag, Boolean>,
    private val nativeCompoundSizeCache: HashMap<MemorySegment, Long>,
) {

    private val slices = mutableListOf<MemorySegment>()
    private var activeScratchBuffer = arena.allocateUninitialized(INITIAL_SCRATCH_CAPACITY_BYTES)
    private var sliceStartOffset = 0L
    private var currentOffset = 0L

    fun writeRoot(
        rootName: String,
        rootCompound: CompoundTag,
    ): List<MemorySegment> {
        writeEntryHeader(TagType.COMPOUND.id, rootName)
        writeCompoundContent(rootCompound)
        writeEndTag()
        flushActiveScratch()

        return slices
    }

    private fun flushActiveScratch() {
        val sliceLength = currentOffset - sliceStartOffset
        if (sliceLength > 0L) {
            slices.add(activeScratchBuffer.asSlice(sliceStartOffset, sliceLength))
            sliceStartOffset = currentOffset
        }
    }

    private fun ensureScratchCapacity(requiredBytes: Long) {
        if (currentOffset + requiredBytes > activeScratchBuffer.byteSize()) {
            flushActiveScratch()
            val nextCapacity = maxOf(SCRATCH_BUFFER_CAPACITY_BYTES, requiredBytes)
            activeScratchBuffer = arena.allocateUninitialized(nextCapacity)
            sliceStartOffset = 0L
            currentOffset = 0L
        }
    }

    private fun writeEntryHeader(
        typeId: Int,
        tagKey: String,
        additionalPayloadBytes: Long = 0L,
    ) {
        val requiredHeaderSize = MemoryLayouts.BYTE.byteSize() +
            MemoryLayouts.SHORT.byteSize() +
            MemoryLayouts.stringByteLength(tagKey) +
            additionalPayloadBytes

        ensureScratchCapacity(requiredHeaderSize)

        activeScratchBuffer.set(MemoryLayouts.BYTE, currentOffset, typeId.toByte())
        currentOffset += MemoryLayouts.BYTE.byteSize()
        currentOffset += MemoryLayouts.writeString(activeScratchBuffer, currentOffset, tagKey)
    }

    private fun writeEndTag() {
        ensureScratchCapacity(MemoryLayouts.BYTE.byteSize())
        activeScratchBuffer.set(MemoryLayouts.BYTE, currentOffset, TagType.END.id.toByte())
        currentOffset += MemoryLayouts.BYTE.byteSize()
    }

    private fun writeStandardEntry(
        tagKey: String,
        tagValue: Tag,
    ) {
        val protocol = ProtocolRegistry.getOrThrow(tagValue.key.id)
        val payloadSize = if (tagValue is NativeCompoundTag) {
            nativeCompoundSizeCache.getOrPut(tagValue.segment) { CompoundProtocol.sizeOf(tagValue) }
        } else {
            protocol.sizeOf(tagValue)
        }

        writeEntryHeader(tagValue.key.id, tagKey, payloadSize)
        currentOffset += protocol.write(activeScratchBuffer, currentOffset, tagValue, payloadSize)
    }

    private fun writeCompoundContent(compound: CompoundTag) {
        // pass 1a: serialize lightweight scalar tags first so Version/DataVersion/dimensions sit near the header
        for ((tagKey, tagValue) in compound) {
            val typeId = tagValue.key.id
            if (typeId in 1..6 || typeId == 8) {
                writeStandardEntry(tagKey, tagValue)
            }
        }

        // pass 1b: serialize non-scalar metadata tags without large native payloads
        for ((tagKey, tagValue) in compound) {
            val typeId = tagValue.key.id
            if (typeId in 1..6 || typeId == 8) continue

            val hasLargePayload = NativePayloadScanner.containsLargeNativeSegment(
                tagValue,
                largeTagThresholdBytes,
                largeCompoundCache,
                nativeCompoundSizeCache,
            )
            if (!hasLargePayload) {
                writeStandardEntry(tagKey, tagValue)
            }
        }

        // pass 2: emit large zero-copy native payloads and compounds containing them at the end
        for ((tagKey, tagValue) in compound) {
            val largeSegment = NativePayloadScanner.findLargeNativeSegment(
                tagValue,
                largeTagThresholdBytes,
                nativeCompoundSizeCache,
            )

            if (largeSegment != null) {
                writeEntryHeader(tagValue.key.id, tagKey)
                flushActiveScratch()
                slices.add(largeSegment)
            } else if (
                tagValue is CompoundTag &&
                NativePayloadScanner.containsLargeNativeSegment(
                    tagValue,
                    largeTagThresholdBytes,
                    largeCompoundCache,
                    nativeCompoundSizeCache,
                )
            ) {
                writeEntryHeader(TagType.COMPOUND.id, tagKey)
                writeCompoundContent(tagValue)
                writeEndTag()
            }
        }
    }

    companion object {

        private const val INITIAL_SCRATCH_CAPACITY_BYTES: Long = 64 * 1024L
        private const val SCRATCH_BUFFER_CAPACITY_BYTES: Long = 4 * 1024 * 1024L

    }

}
