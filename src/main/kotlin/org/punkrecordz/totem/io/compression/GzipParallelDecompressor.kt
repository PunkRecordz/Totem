package org.punkrecordz.totem.io.compression

import org.punkrecordz.totem.ffi.TotemCodecSys
import org.punkrecordz.totem.io.allocateUninitialized
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout
import java.lang.ref.Reference
import java.nio.ByteOrder

internal object GzipParallelDecompressor {

    const val MIN_GZIP_MEMBER_BYTES: Long = 18L
    private const val DIRECT_SINGLE_MEMBER_INPUT_LIMIT_BYTES: Long = 64L * 1024L
    private const val MAX_SPECULATIVE_ALLOCATION_BYTES: Long = 2_147_483_647L
    private const val MAX_DEFLATE_EXPANSION_RATIO: Long = 1032L

    val LITTLE_ENDIAN_INT: ValueLayout.OfInt =
        ValueLayout.JAVA_INT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN)

    fun decompress(
        input: MemorySegment,
        arena: Arena,
    ): MemorySegment = decompressInternal(input, targetArena = arena)

    fun decompressTransient(input: MemorySegment): MemorySegment =
        decompressInternal(input, targetArena = null)

    private fun decompressInternal(
        input: MemorySegment,
        targetArena: Arena?,
    ): MemorySegment {
        val inputSize = input.byteSize()
        require(inputSize >= MIN_GZIP_MEMBER_BYTES) {
            "Input GZIP segment size ($inputSize bytes) is shorter than minimum 18-byte GZIP member"
        }

        val scratch = CompressionScratch.get()
        val nativeInput = scratch.nativeSource(input)

        try {
            val trailerUncompressedSize = nativeInput.get(LITTLE_ENDIAN_INT, inputSize - 4L).toLong() and 0xFFFFFFFFL
            val maxSpeculativeBytes = maxSpeculativeBytesFor(inputSize)

            if (
                inputSize <= DIRECT_SINGLE_MEMBER_INPUT_LIMIT_BYTES &&
                trailerUncompressedSize <= minOf(CompressionScratch.MAX_OUTPUT_CAPACITY_BYTES, maxSpeculativeBytes)
            ) {
                val singleMemberSlice = tryDecompressSingleMemberToScratch(
                    nativeInput = nativeInput,
                    trailerUncompressedSize = trailerUncompressedSize,
                    scratch = scratch,
                )
                if (singleMemberSlice != null) {
                    return copyToTargetOrReturnSlice(singleMemberSlice, targetArena)
                }
            }

            return GzipMultiMemberDecompressor.decompressScannedOrStreaming(
                nativeInput = nativeInput,
                targetArena = targetArena,
                scratch = scratch,
                maxSpeculativeBytes = maxSpeculativeBytes,
            )
        } finally {
            Reference.reachabilityFence(input)
            Reference.reachabilityFence(nativeInput)
        }
    }

    private fun tryDecompressSingleMemberToScratch(
        nativeInput: MemorySegment,
        trailerUncompressedSize: Long,
        scratch: CompressionScratch,
    ): MemorySegment? {
        val inputSize = nativeInput.byteSize()
        if (trailerUncompressedSize > scratch.outputCapacity) {
            scratch.ensureOutputCapacity(trailerUncompressedSize)
        }

        while (true) {
            val producedBytes = TotemCodecSys.inflate(
                TotemCodecSys.FORMAT_GZIP,
                nativeInput,
                scratch.outputSegment,
                scratch.consumedBytesSegment,
            )

            when {
                producedBytes >= 0L -> return when (scratch.consumedBytes) {
                    inputSize -> scratch.outputSegment.asSlice(0L, producedBytes)
                    else -> null
                }
                producedBytes == TotemCodecSys.STATUS_INSUFFICIENT_SPACE && scratch.growOutputCapacity() -> continue
                else -> return null
            }
        }
    }

    fun expansionBoundFor(compressedBytes: Long): Long = when {
        compressedBytes > Long.MAX_VALUE / MAX_DEFLATE_EXPANSION_RATIO -> Long.MAX_VALUE
        else -> compressedBytes * MAX_DEFLATE_EXPANSION_RATIO
    }

    fun copyToTargetOrReturnSlice(
        scratchSlice: MemorySegment,
        targetArena: Arena?,
    ): MemorySegment {
        if (targetArena == null) {
            return scratchSlice
        }

        val byteCount = scratchSlice.byteSize()
        val exactSegment = targetArena.allocateUninitialized(byteCount)
        if (byteCount > 0L) {
            MemorySegment.copy(scratchSlice, 0L, exactSegment, 0L, byteCount)
        }

        return exactSegment
    }

    fun allocateTarget(
        byteSize: Long,
        targetArena: Arena?,
        scratch: CompressionScratch,
    ): MemorySegment {
        if (targetArena != null) {
            return targetArena.allocateUninitialized(byteSize)
        }

        return scratch.ensureOutputCapacity(byteSize).asSlice(0L, byteSize)
    }

    private fun maxSpeculativeBytesFor(inputSize: Long): Long =
        minOf(MAX_SPECULATIVE_ALLOCATION_BYTES, expansionBoundFor(inputSize))

}
