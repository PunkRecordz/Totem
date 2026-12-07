package org.punkrecordz.totem

import org.junit.jupiter.api.Test
import org.punkrecordz.totem.codec.BlockDataCodec
import org.punkrecordz.totem.ffi.TotemBitPackSys
import org.punkrecordz.totem.impl.native.NativeLongArrayTag
import org.punkrecordz.totem.io.MemoryLayouts
import org.punkrecordz.totem.io.allocateUninitialized
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.util.Random
import kotlin.test.assertContentEquals

class SectionShortBitUnpackerTests {

    @Test
    fun testJvmFastUnpackerMatchesNativeParityAcrossModesSizesAndSegments() {
        val random = Random(42_4242L)

        for (bitsPerEntry in 1..16) {
            val valueBound = if (bitsPerEntry >= 15) 32_768 else 1 shl bitsPerEntry

            for (precise in listOf(false, true)) {
                for (count in listOf(1, 15, 64, 256, 4096)) {
                    val source = ShortArray(count) { random.nextInt(valueBound).toShort() }
                    val packedLongs = BlockDataCodec.packShorts(source, bitsPerEntry, precise)

                    val actualHeap = BlockDataCodec.unpackShorts(packedLongs, bitsPerEntry, count, precise)
                    val nativeHeapExpected = ShortArray(actualHeap.size)
                    if (actualHeap.isNotEmpty()) {
                        TotemBitPackSys.unpackLongsToShorts(
                            MemorySegment.ofArray(packedLongs),
                            packedLongs.size.toLong(),
                            MemorySegment.ofArray(nativeHeapExpected),
                            actualHeap.size.toLong(),
                            bitsPerEntry,
                            precise,
                            bigEndianSource = false,
                        )
                    }
                    assertContentEquals(nativeHeapExpected, actualHeap)

                    Arena.ofConfined().use { arena ->
                        val headerSize = MemoryLayouts.INT.byteSize()
                        val nativeSegment = arena.allocateUninitialized(headerSize + packedLongs.size.toLong() * Long.SIZE_BYTES)
                        nativeSegment.set(MemoryLayouts.INT, 0L, packedLongs.size)
                        MemorySegment.copy(packedLongs, 0, nativeSegment, MemoryLayouts.LONG, headerSize, packedLongs.size)

                        val view = NativeLongArrayTag(nativeSegment)
                        val actualNative = BlockDataCodec.unpackShorts(view, bitsPerEntry, count, precise)
                        assertContentEquals(nativeHeapExpected, actualNative)
                    }

                    if (packedLongs.size > 1) {
                        val truncated = packedLongs.copyOf(packedLongs.size - 1)
                        val actualTruncated = BlockDataCodec.unpackShorts(truncated, bitsPerEntry, count, precise)
                        val expectedTruncated = ShortArray(actualTruncated.size)
                        if (actualTruncated.isNotEmpty()) {
                            TotemBitPackSys.unpackLongsToShorts(
                                MemorySegment.ofArray(truncated),
                                truncated.size.toLong(),
                                MemorySegment.ofArray(expectedTruncated),
                                actualTruncated.size.toLong(),
                                bitsPerEntry,
                                precise,
                                bigEndianSource = false,
                            )
                        }
                        assertContentEquals(expectedTruncated, actualTruncated)
                    }
                }
            }
        }
    }

}
