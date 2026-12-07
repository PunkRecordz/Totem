package org.punkrecordz.totem.view

import org.punkrecordz.totem.codec.BlockDataCodec
import org.punkrecordz.totem.ffi.TotemBitPackSys
import org.punkrecordz.totem.impl.heap.HeapLongArrayTag
import org.punkrecordz.totem.impl.native.NativeLongArrayTag
import org.punkrecordz.totem.impl.native.NativeShortView
import org.punkrecordz.totem.io.MemoryLayouts
import org.punkrecordz.totem.io.allocateUninitialized
import org.punkrecordz.totem.tag.LongArrayTag
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment

private const val PARALLEL_THRESHOLD_ELEMENTS: Int = 262_144

fun LongView.toBitPackedShortArray(
    expectedSize: Int,
    bitsPerEntry: Int,
    arena: Arena,
    precise: Boolean = false,
): NativeShortView {
    require(expectedSize >= 0) { "expectedSize must be non-negative, but was $expectedSize" }
    require(bitsPerEntry in 1..16) { "bitsPerEntry must be in 1..16, but was $bitsPerEntry" }

    val view = NativeShortView.of(expectedSize, arena)
    if (expectedSize == 0) return view

    val destinationSlice = view.segment.asSlice(MemoryLayouts.INT.byteSize())

    when (this) {
        is NativeLongArrayTag -> {
            val longsCount = this.size
            val sourceSlice = this.segment.asSlice(MemoryLayouts.INT.byteSize())

            if (expectedSize >= PARALLEL_THRESHOLD_ELEMENTS && longsCount > 0) {
                BitPackedParallelOperations.unpackNativeParallel(
                    sourceSlice,
                    longsCount,
                    destinationSlice,
                    expectedSize,
                    bitsPerEntry,
                    precise,
                )
            } else {
                TotemBitPackSys.unpackLongsToShorts(
                    sourceSlice,
                    longsCount.toLong(),
                    destinationSlice,
                    expectedSize.toLong(),
                    bitsPerEntry,
                    precise,
                    bigEndianSource = true,
                )
            }
        }
        is HeapLongArrayTag -> {
            val array = this.array
            TotemBitPackSys.unpackLongsToShorts(
                MemorySegment.ofArray(array),
                array.size.toLong(),
                destinationSlice,
                expectedSize.toLong(),
                bitsPerEntry,
                precise,
                bigEndianSource = false,
            )
        }
        else -> {
            val fallbackArray = LongArray(this.size) { index -> this[index] }
            TotemBitPackSys.unpackLongsToShorts(
                MemorySegment.ofArray(fallbackArray),
                fallbackArray.size.toLong(),
                destinationSlice,
                expectedSize.toLong(),
                bitsPerEntry,
                precise,
                bigEndianSource = false,
            )
        }
    }

    return view
}

fun ShortView.toBitPackedLongArray(
    bitsPerEntry: Int,
    arena: Arena,
    precise: Boolean = false,
): LongArrayTag {
    require(bitsPerEntry in 1..16) { "bitsPerEntry must be in 1..16, but was $bitsPerEntry" }

    val elementCount = this.size
    val longsCount = BlockDataCodec.calculatePackedLongCount(elementCount, bitsPerEntry, precise)
    val headerSize = MemoryLayouts.INT.byteSize()
    val targetSegment = arena.allocateUninitialized(headerSize + (longsCount.toLong() * Long.SIZE_BYTES))
    targetSegment.set(MemoryLayouts.INT, 0L, longsCount)

    if (longsCount == 0) {
        return NativeLongArrayTag(targetSegment)
    }

    val destinationSlice = targetSegment.asSlice(headerSize)

    if (this is NativeShortView) {
        val sourceSlice = this.segment.asSlice(headerSize)

        if (elementCount >= PARALLEL_THRESHOLD_ELEMENTS) {
            BitPackedParallelOperations.packNativeParallel(
                sourceSlice,
                elementCount,
                destinationSlice,
                bitsPerEntry,
                precise,
            )
        } else {
            TotemBitPackSys.packShortsToLongs(
                sourceSlice,
                elementCount.toLong(),
                destinationSlice,
                longsCount.toLong(),
                bitsPerEntry,
                precise,
                bigEndianDestination = true,
            )
        }
    } else {
        val fallbackShorts = ShortArray(elementCount) { index -> this[index] }
        TotemBitPackSys.packShortsToLongs(
            MemorySegment.ofArray(fallbackShorts),
            elementCount.toLong(),
            destinationSlice,
            longsCount.toLong(),
            bitsPerEntry,
            precise,
            bigEndianDestination = true,
        )
    }

    return NativeLongArrayTag(targetSegment)
}
