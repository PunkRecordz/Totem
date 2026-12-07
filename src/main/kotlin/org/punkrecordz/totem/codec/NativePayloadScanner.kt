package org.punkrecordz.totem.codec

import org.punkrecordz.totem.impl.native.NativeByteArrayTag
import org.punkrecordz.totem.impl.native.NativeCompoundTag
import org.punkrecordz.totem.impl.native.NativeIntArrayTag
import org.punkrecordz.totem.impl.native.NativeLongArrayTag
import org.punkrecordz.totem.tag.CompoundTag
import org.punkrecordz.totem.tag.contract.Tag
import java.lang.foreign.MemorySegment
import java.util.IdentityHashMap

internal object NativePayloadScanner {

    fun containsLargeNativeSegment(
        tag: Tag,
        thresholdBytes: Long,
        cache: IdentityHashMap<CompoundTag, Boolean>,
        nativeCompoundSizeCache: HashMap<MemorySegment, Long>,
        depth: Int = 0,
    ): Boolean {
        if (depth > CompoundProtocol.MAX_NBT_DEPTH) {
            throw IllegalArgumentException("NBT nesting depth exceeds maximum limit of ${CompoundProtocol.MAX_NBT_DEPTH}")
        }

        if (findLargeNativeSegment(tag, thresholdBytes, nativeCompoundSizeCache) != null) {
            return true
        }

        if (tag is CompoundTag && tag !is NativeCompoundTag) {
            return cache.getOrPut(tag) {
                tag.any { (_, childTag) ->
                    containsLargeNativeSegment(childTag, thresholdBytes, cache, nativeCompoundSizeCache, depth + 1)
                }
            }
        }

        return false
    }

    fun findLargeNativeSegment(
        tag: Tag,
        thresholdBytes: Long,
        nativeCompoundSizeCache: HashMap<MemorySegment, Long>,
    ): MemorySegment? = when (tag) {
        is NativeByteArrayTag -> tag.segment.asSlice(0L, tag.sizeInBytes).takeIf { tag.sizeInBytes >= thresholdBytes }
        is NativeIntArrayTag -> tag.segment.asSlice(0L, tag.sizeInBytes).takeIf { tag.sizeInBytes >= thresholdBytes }
        is NativeLongArrayTag -> tag.segment.asSlice(0L, tag.sizeInBytes).takeIf { tag.sizeInBytes >= thresholdBytes }
        is NativeCompoundTag -> {
            if (tag.segment.byteSize() < thresholdBytes) {
                null
            } else {
                val exactSize = nativeCompoundSizeCache.getOrPut(tag.segment) { CompoundProtocol.sizeOf(tag) }
                if (exactSize >= thresholdBytes) tag.segment.asSlice(0L, exactSize) else null
            }
        }
        else -> null
    }

}
