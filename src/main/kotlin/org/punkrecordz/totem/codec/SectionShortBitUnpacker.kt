package org.punkrecordz.totem.codec

import org.punkrecordz.totem.io.MemoryLayouts
import java.lang.foreign.MemorySegment

internal object SectionShortBitUnpacker {

    private const val MAX_FAST_ELEMENTS: Int = SectionShortBitPacker.SECTION_ELEMENT_COUNT

    fun tryUnpackFromLongArray(
        longs: LongArray,
        bitsPerEntry: Int,
        count: Int,
        precise: Boolean,
    ): ShortArray? = unpackCore(longs.size, bitsPerEntry, count, precise) { wordIndex ->
        longs[wordIndex]
    }

    fun tryUnpackFromBigEndianSegment(
        segment: MemorySegment,
        longsCount: Int,
        bitsPerEntry: Int,
        count: Int,
        precise: Boolean,
    ): ShortArray? = unpackCore(longsCount, bitsPerEntry, count, precise) { wordIndex ->
        segment.get(MemoryLayouts.LONG, wordIndex.toLong() shl 3)
    }

    private inline fun unpackCore(
        longsCount: Int,
        bitsPerEntry: Int,
        count: Int,
        precise: Boolean,
        readWord: (Int) -> Long,
    ): ShortArray? {
        if (count <= 0 || longsCount <= 0 || count > MAX_FAST_ELEMENTS) return null
        if (precise && (64 % bitsPerEntry != 0)) return null

        val entriesPerLong = 64 / bitsPerEntry
        val availableEntries = longsCount.toLong() * entriesPerLong.toLong()
        val unpackedSize = if (precise) count else minOf(availableEntries, count.toLong()).toInt()
        if (unpackedSize <= 0) return ShortArray(0)

        val destination = ShortArray(unpackedSize)
        val populatedCount = minOf(availableEntries, unpackedSize.toLong()).toInt()

        if (unpackedSize == MAX_FAST_ELEMENTS && populatedCount == MAX_FAST_ELEMENTS) {
            when (bitsPerEntry) {
                4 -> return unpackSection4Bits(destination, readWord)
                5 -> return SectionShortOddBitUnpackers.unpackSection5Bits(destination, readWord)
                6 -> return SectionShortOddBitUnpackers.unpackSection6Bits(destination, readWord)
                7 -> return SectionShortOddBitUnpackers.unpackSection7Bits(destination, readWord)
                8 -> return unpackSection8Bits(destination, readWord)
            }
        }

        return unpackGeneric(destination, populatedCount, longsCount, bitsPerEntry, entriesPerLong, readWord)
    }

    private inline fun unpackSection4Bits(
        destination: ShortArray,
        readWord: (Int) -> Long,
    ): ShortArray {
        var base = 0
        for (wordIndex in 0 until 256) {
            val word = readWord(wordIndex)
            destination[base] = (word.toInt() and 0xF).toShort()
            destination[base + 1] = ((word ushr 4).toInt() and 0xF).toShort()
            destination[base + 2] = ((word ushr 8).toInt() and 0xF).toShort()
            destination[base + 3] = ((word ushr 12).toInt() and 0xF).toShort()
            destination[base + 4] = ((word ushr 16).toInt() and 0xF).toShort()
            destination[base + 5] = ((word ushr 20).toInt() and 0xF).toShort()
            destination[base + 6] = ((word ushr 24).toInt() and 0xF).toShort()
            destination[base + 7] = ((word ushr 28).toInt() and 0xF).toShort()
            destination[base + 8] = ((word ushr 32).toInt() and 0xF).toShort()
            destination[base + 9] = ((word ushr 36).toInt() and 0xF).toShort()
            destination[base + 10] = ((word ushr 40).toInt() and 0xF).toShort()
            destination[base + 11] = ((word ushr 44).toInt() and 0xF).toShort()
            destination[base + 12] = ((word ushr 48).toInt() and 0xF).toShort()
            destination[base + 13] = ((word ushr 52).toInt() and 0xF).toShort()
            destination[base + 14] = ((word ushr 56).toInt() and 0xF).toShort()
            destination[base + 15] = ((word ushr 60).toInt() and 0xF).toShort()
            base += 16
        }

        return destination
    }

    private inline fun unpackSection8Bits(
        destination: ShortArray,
        readWord: (Int) -> Long,
    ): ShortArray {
        var base = 0
        for (wordIndex in 0 until 512) {
            val word = readWord(wordIndex)
            destination[base] = (word.toInt() and 0xFF).toShort()
            destination[base + 1] = ((word ushr 8).toInt() and 0xFF).toShort()
            destination[base + 2] = ((word ushr 16).toInt() and 0xFF).toShort()
            destination[base + 3] = ((word ushr 24).toInt() and 0xFF).toShort()
            destination[base + 4] = ((word ushr 32).toInt() and 0xFF).toShort()
            destination[base + 5] = ((word ushr 40).toInt() and 0xFF).toShort()
            destination[base + 6] = ((word ushr 48).toInt() and 0xFF).toShort()
            destination[base + 7] = ((word ushr 56).toInt() and 0xFF).toShort()
            base += 8
        }

        return destination
    }

    private inline fun unpackGeneric(
        destination: ShortArray,
        populatedCount: Int,
        longsCount: Int,
        bitsPerEntry: Int,
        entriesPerLong: Int,
        readWord: (Int) -> Long,
    ): ShortArray {
        val mask = (1L shl bitsPerEntry) - 1L
        var destinationIndex = 0
        var wordIndex = 0

        while (wordIndex < longsCount && destinationIndex < populatedCount) {
            var word = readWord(wordIndex)
            val remaining = populatedCount - destinationIndex
            val take = if (remaining < entriesPerLong) remaining else entriesPerLong

            for (slot in 0 until take) {
                destination[destinationIndex++] = (word and mask).toShort()
                word = word ushr bitsPerEntry
            }
            wordIndex++
        }

        return destination
    }

}
