package org.punkrecordz.totem.io.compression

import org.punkrecordz.totem.ffi.TotemCodecSys
import org.punkrecordz.totem.ffi.TotemSys
import org.punkrecordz.totem.io.allocateUninitialized
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout

internal object GzipMultiMemberDecompressor {

    private const val MAX_INFLATE_TLS_RETAIN_BYTES: Long = 64L * 1024L * 1024L

    fun decompressScannedOrStreaming(
        nativeInput: MemorySegment,
        targetArena: Arena?,
        scratch: CompressionScratch,
        maxSpeculativeBytes: Long,
    ): MemorySegment {
        val inputSize = nativeInput.byteSize()
        val offsetsSegment = scratch.gzipMemberOffsetsSegment
        val memberCount = TotemSys.scanGzipMembers(
            nativeInput,
            offsetsSegment,
            CompressionScratch.MAX_SCANNED_GZIP_MEMBERS,
        )

        val firstOffsetValid = memberCount > 0 && offsetsSegment.get(ValueLayout.JAVA_LONG_UNALIGNED, 0L) == 0L

        if (firstOffsetValid && memberCount == 1) {
            val expectedSize =
                nativeInput.get(GzipParallelDecompressor.LITTLE_ENDIAN_INT, inputSize - 4L).toLong() and 0xFFFFFFFFL

            when {
                expectedSize == 0L -> {
                    val producedBytes = TotemCodecSys.inflate(
                        TotemCodecSys.FORMAT_GZIP,
                        nativeInput,
                        scratch.outputSegment,
                        scratch.consumedBytesSegment,
                    )
                    if (producedBytes >= 0L && scratch.consumedBytes == inputSize) {
                        val slice = scratch.outputSegment.asSlice(0L, producedBytes)
                        return GzipParallelDecompressor.copyToTargetOrReturnSlice(slice, targetArena)
                    }
                }
                expectedSize <= maxSpeculativeBytes -> {
                    val outputSegment = GzipParallelDecompressor.allocateTarget(expectedSize, targetArena, scratch)
                    val producedBytes = TotemCodecSys.inflate(
                        TotemCodecSys.FORMAT_GZIP,
                        nativeInput,
                        outputSegment,
                        scratch.consumedBytesSegment,
                    )
                    if (producedBytes >= 0L && scratch.consumedBytes == inputSize) {
                        return outputSegment.asSlice(0L, producedBytes)
                    }
                }
            }
        }

        if (firstOffsetValid && memberCount in 2 until CompressionScratch.MAX_SCANNED_GZIP_MEMBERS) {
            val totalUncompressedSize = sumValidatedMemberUncompressedSizes(nativeInput, offsetsSegment, memberCount)
            if (totalUncompressedSize >= 0L) {
                val outputSegment = GzipParallelDecompressor.allocateTarget(totalUncompressedSize, targetArena, scratch)
                val producedBytes = TotemCodecSys.gzipInflateMembers(
                    source = nativeInput,
                    memberOffsets = offsetsSegment,
                    memberCount = memberCount,
                    destination = outputSegment,
                )

                if (producedBytes == totalUncompressedSize) {
                    return outputSegment
                }
            }
        }

        return decompressStreamingWithTls(nativeInput, targetArena, scratch)
    }

    private fun decompressStreamingWithTls(
        nativeInput: MemorySegment,
        targetArena: Arena?,
        scratch: CompressionScratch,
    ): MemorySegment {
        val resultAddressSegment = scratch.resultAddressSegment
        val producedBytes = TotemCodecSys.inflateStreamTls(
            format = TotemCodecSys.FORMAT_GZIP,
            source = nativeInput,
            outAddress = resultAddressSegment,
        )

        if (producedBytes < 0L) {
            throw IllegalArgumentException(
                "Malformed GZIP stream of ${nativeInput.byteSize()} bytes (native status $producedBytes)",
            )
        }

        if (producedBytes == 0L) {
            return if (targetArena != null) targetArena.allocate(0L) else MemorySegment.NULL
        }

        val resultAddress = resultAddressSegment.get(ValueLayout.JAVA_LONG_UNALIGNED, 0L)
        val transientSegment = MemorySegment.ofAddress(resultAddress).reinterpret(producedBytes)
        if (targetArena == null) {
            return transientSegment
        }

        return try {
            val outputSegment = targetArena.allocateUninitialized(producedBytes)
            MemorySegment.copy(transientSegment, 0L, outputSegment, 0L, producedBytes)
            outputSegment
        } finally {
            if (producedBytes > MAX_INFLATE_TLS_RETAIN_BYTES) {
                TotemCodecSys.inflateTrimTlsResult(MAX_INFLATE_TLS_RETAIN_BYTES)
            }
        }
    }

    private fun sumValidatedMemberUncompressedSizes(
        nativeInput: MemorySegment,
        offsetsSegment: MemorySegment,
        memberCount: Int,
    ): Long {
        val inputSize = nativeInput.byteSize()
        var totalUncompressedSize = 0L

        for (index in 0 until memberCount) {
            val memberStart = offsetsSegment.get(ValueLayout.JAVA_LONG_UNALIGNED, index.toLong() * Long.SIZE_BYTES)
            val memberEnd = when {
                index + 1 < memberCount ->
                    offsetsSegment.get(ValueLayout.JAVA_LONG_UNALIGNED, (index + 1).toLong() * Long.SIZE_BYTES)
                else -> inputSize
            }

            val memberCompressedBytes = memberEnd - memberStart
            if (
                memberStart < 0L ||
                memberEnd > inputSize ||
                memberCompressedBytes < GzipParallelDecompressor.MIN_GZIP_MEMBER_BYTES
            ) {
                return -1L
            }

            val memberUncompressedSize =
                nativeInput.get(GzipParallelDecompressor.LITTLE_ENDIAN_INT, memberEnd - 4L).toLong() and 0xFFFFFFFFL
            val memberMaxUncompressed = GzipParallelDecompressor.expansionBoundFor(memberCompressedBytes)
            if (memberUncompressedSize > memberMaxUncompressed) {
                return -1L
            }
            if (Long.MAX_VALUE - totalUncompressedSize < memberUncompressedSize) {
                return -1L
            }

            totalUncompressedSize += memberUncompressedSize
        }

        return totalUncompressedSize
    }

}
