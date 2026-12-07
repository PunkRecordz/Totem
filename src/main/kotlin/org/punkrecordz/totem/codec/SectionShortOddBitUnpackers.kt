package org.punkrecordz.totem.codec

internal object SectionShortOddBitUnpackers {

    inline fun unpackSection5Bits(
        destination: ShortArray,
        readWord: (Int) -> Long,
    ): ShortArray {
        var base = 0
        for (wordIndex in 0 until 341) {
            val word = readWord(wordIndex)
            destination[base] = (word.toInt() and 0x1F).toShort()
            destination[base + 1] = ((word ushr 5).toInt() and 0x1F).toShort()
            destination[base + 2] = ((word ushr 10).toInt() and 0x1F).toShort()
            destination[base + 3] = ((word ushr 15).toInt() and 0x1F).toShort()
            destination[base + 4] = ((word ushr 20).toInt() and 0x1F).toShort()
            destination[base + 5] = ((word ushr 25).toInt() and 0x1F).toShort()
            destination[base + 6] = ((word ushr 30).toInt() and 0x1F).toShort()
            destination[base + 7] = ((word ushr 35).toInt() and 0x1F).toShort()
            destination[base + 8] = ((word ushr 40).toInt() and 0x1F).toShort()
            destination[base + 9] = ((word ushr 45).toInt() and 0x1F).toShort()
            destination[base + 10] = ((word ushr 50).toInt() and 0x1F).toShort()
            destination[base + 11] = ((word ushr 55).toInt() and 0x1F).toShort()
            base += 12
        }

        val tail = readWord(341)
        destination[4092] = (tail.toInt() and 0x1F).toShort()
        destination[4093] = ((tail ushr 5).toInt() and 0x1F).toShort()
        destination[4094] = ((tail ushr 10).toInt() and 0x1F).toShort()
        destination[4095] = ((tail ushr 15).toInt() and 0x1F).toShort()

        return destination
    }

    inline fun unpackSection6Bits(
        destination: ShortArray,
        readWord: (Int) -> Long,
    ): ShortArray {
        var base = 0
        for (wordIndex in 0 until 409) {
            val word = readWord(wordIndex)
            destination[base] = (word.toInt() and 0x3F).toShort()
            destination[base + 1] = ((word ushr 6).toInt() and 0x3F).toShort()
            destination[base + 2] = ((word ushr 12).toInt() and 0x3F).toShort()
            destination[base + 3] = ((word ushr 18).toInt() and 0x3F).toShort()
            destination[base + 4] = ((word ushr 24).toInt() and 0x3F).toShort()
            destination[base + 5] = ((word ushr 30).toInt() and 0x3F).toShort()
            destination[base + 6] = ((word ushr 36).toInt() and 0x3F).toShort()
            destination[base + 7] = ((word ushr 42).toInt() and 0x3F).toShort()
            destination[base + 8] = ((word ushr 48).toInt() and 0x3F).toShort()
            destination[base + 9] = ((word ushr 54).toInt() and 0x3F).toShort()
            base += 10
        }

        val tail = readWord(409)
        destination[4090] = (tail.toInt() and 0x3F).toShort()
        destination[4091] = ((tail ushr 6).toInt() and 0x3F).toShort()
        destination[4092] = ((tail ushr 12).toInt() and 0x3F).toShort()
        destination[4093] = ((tail ushr 18).toInt() and 0x3F).toShort()
        destination[4094] = ((tail ushr 24).toInt() and 0x3F).toShort()
        destination[4095] = ((tail ushr 30).toInt() and 0x3F).toShort()

        return destination
    }

    inline fun unpackSection7Bits(
        destination: ShortArray,
        readWord: (Int) -> Long,
    ): ShortArray {
        var base = 0
        for (wordIndex in 0 until 455) {
            val word = readWord(wordIndex)
            destination[base] = (word.toInt() and 0x7F).toShort()
            destination[base + 1] = ((word ushr 7).toInt() and 0x7F).toShort()
            destination[base + 2] = ((word ushr 14).toInt() and 0x7F).toShort()
            destination[base + 3] = ((word ushr 21).toInt() and 0x7F).toShort()
            destination[base + 4] = ((word ushr 28).toInt() and 0x7F).toShort()
            destination[base + 5] = ((word ushr 35).toInt() and 0x7F).toShort()
            destination[base + 6] = ((word ushr 42).toInt() and 0x7F).toShort()
            destination[base + 7] = ((word ushr 49).toInt() and 0x7F).toShort()
            destination[base + 8] = ((word ushr 56).toInt() and 0x7F).toShort()
            base += 9
        }

        destination[4095] = (readWord(455).toInt() and 0x7F).toShort()

        return destination
    }

}
