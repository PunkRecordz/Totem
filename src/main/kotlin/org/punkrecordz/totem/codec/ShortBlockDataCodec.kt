package org.punkrecordz.totem.codec

import org.punkrecordz.totem.ffi.TotemBitPackSys
import org.punkrecordz.totem.impl.heap.HeapLongArrayTag
import org.punkrecordz.totem.impl.native.NativeLongArrayTag
import org.punkrecordz.totem.io.MemoryLayouts
import org.punkrecordz.totem.view.LongView
import java.lang.foreign.MemorySegment

internal object ShortBlockDataCodec {

    fun packShorts(
        entries: ShortArray,
        bitsPerEntry: Int,
        precise: Boolean = false,
    ): LongArray {
        require(bitsPerEntry in 1..16) { "bitsPerEntry for ShortArray must be in 1..16, but was $bitsPerEntry" }

        SectionShortBitPacker.tryPackSectionShorts(entries, bitsPerEntry, precise)?.let { fastPacked ->
            return fastPacked
        }

        val longsCount = BlockDataCodec.calculatePackedLongCount(entries.size, bitsPerEntry, precise)
        if (longsCount == 0) return LongArray(0)

        val packed = LongArray(longsCount)
        TotemBitPackSys.packShortsToLongs(
            MemorySegment.ofArray(entries),
            entries.size.toLong(),
            MemorySegment.ofArray(packed),
            longsCount.toLong(),
            bitsPerEntry,
            precise,
            bigEndianDestination = false,
        )

        return packed
    }

    fun unpackShorts(
        longs: LongArray,
        bitsPerEntry: Int,
        count: Int,
        precise: Boolean = false,
    ): ShortArray {
        require(count >= 0) { "count must be non-negative, but was $count" }
        require(bitsPerEntry in 1..16) { "bitsPerEntry for ShortArray must be in 1..16, but was $bitsPerEntry" }

        val unpackedSize = if (precise) count else minOf(longs.size * (64 / bitsPerEntry), count)
        if (unpackedSize <= 0) return ShortArray(0)

        SectionShortBitUnpacker.tryUnpackFromLongArray(longs, bitsPerEntry, count, precise)?.let { fastUnpacked ->
            return fastUnpacked
        }

        val unpacked = ShortArray(unpackedSize)
        TotemBitPackSys.unpackLongsToShorts(
            MemorySegment.ofArray(longs),
            longs.size.toLong(),
            MemorySegment.ofArray(unpacked),
            unpackedSize.toLong(),
            bitsPerEntry,
            precise,
            bigEndianSource = false,
        )

        return unpacked
    }

    fun unpackShorts(
        longs: LongView,
        bitsPerEntry: Int,
        count: Int,
        precise: Boolean = false,
    ): ShortArray = when (longs) {
        is HeapLongArrayTag -> unpackShorts(longs.array, bitsPerEntry, count, precise)
        is NativeLongArrayTag -> {
            require(count >= 0) { "count must be non-negative, but was $count" }
            require(bitsPerEntry in 1..16) { "bitsPerEntry for ShortArray must be in 1..16, but was $bitsPerEntry" }

            val longsCount = longs.size
            val unpackedSize = if (precise) count else minOf(longsCount * (64 / bitsPerEntry), count)
            if (unpackedSize <= 0) {
                ShortArray(0)
            } else {
                val dataSegment = longs.segment.asSlice(MemoryLayouts.INT.byteSize())
                SectionShortBitUnpacker.tryUnpackFromBigEndianSegment(
                    segment = dataSegment,
                    longsCount = longsCount,
                    bitsPerEntry = bitsPerEntry,
                    count = count,
                    precise = precise,
                )?.let { fastUnpacked ->
                    return fastUnpacked
                }

                val unpacked = ShortArray(unpackedSize)
                TotemBitPackSys.unpackLongsToShorts(
                    dataSegment,
                    longsCount.toLong(),
                    MemorySegment.ofArray(unpacked),
                    unpackedSize.toLong(),
                    bitsPerEntry,
                    precise,
                    bigEndianSource = true,
                )
                unpacked
            }
        }
        else -> {
            val fallbackArray = LongArray(longs.size) { index -> longs[index] }
            unpackShorts(fallbackArray, bitsPerEntry, count, precise)
        }
    }

}
