package org.punkrecordz.totem.io.compression

import org.punkrecordz.totem.ffi.TotemCodecSys
import org.punkrecordz.totem.io.allocateUninitialized
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout
import java.lang.ref.Reference

private const val MAX_INFLATE_TLS_RETAIN_BYTES: Long = 64L * 1024L * 1024L

class ZlibCompression(val level: Int = 1) : Compression {

    override fun decompress(
        input: MemorySegment,
        arena: Arena,
    ): MemorySegment {
        val transientSlice = decompressTransient(input)
        val decompressedBytes = transientSlice.byteSize()

        return try {
            val outputSegment = arena.allocateUninitialized(decompressedBytes)
            if (decompressedBytes > 0L) {
                MemorySegment.copy(transientSlice, 0L, outputSegment, 0L, decompressedBytes)
            }
            outputSegment
        } finally {
            if (decompressedBytes > MAX_INFLATE_TLS_RETAIN_BYTES) {
                TotemCodecSys.inflateTrimTlsResult(MAX_INFLATE_TLS_RETAIN_BYTES)
            }
        }
    }

    override fun decompressTransient(input: MemorySegment): MemorySegment {
        val inputSize = input.byteSize()
        require(inputSize >= 2L) {
            "Input ZLIB segment size ($inputSize bytes) is too short to contain a valid ZLIB header"
        }

        val scratch = CompressionScratch.get()
        val nativeInput = scratch.nativeSource(input)

        try {
            while (true) {
                val producedBytes = TotemCodecSys.inflate(
                    TotemCodecSys.FORMAT_ZLIB,
                    nativeInput,
                    scratch.outputSegment,
                )

                when {
                    producedBytes >= 0L -> return scratch.outputSegment.asSlice(0L, producedBytes)
                    producedBytes == TotemCodecSys.STATUS_INSUFFICIENT_SPACE && scratch.growOutputCapacity() -> continue
                    producedBytes == TotemCodecSys.STATUS_INSUFFICIENT_SPACE -> return decompressStreaming(nativeInput, scratch)
                    else -> throw IllegalArgumentException(
                        "Malformed ZLIB stream of $inputSize bytes (native status $producedBytes)",
                    )
                }
            }
        } finally {
            Reference.reachabilityFence(input)
            Reference.reachabilityFence(nativeInput)
        }
    }

    override fun compress(
        input: MemorySegment,
        arena: Arena,
    ): MemorySegment {
        val inputSize = input.byteSize()
        require(inputSize <= Int.MAX_VALUE.toLong()) {
            "ZLIB single-segment compression size ($inputSize bytes) exceeds Int.MAX_VALUE"
        }

        val scratch = CompressionScratch.get()
        val nativeInput = scratch.nativeSource(input)
        val compressBound = TotemCodecSys.deflateBound(TotemCodecSys.FORMAT_ZLIB, inputSize)
        val destinationSegment = scratch.ensureOutputCapacity(compressBound).asSlice(0L, compressBound)

        val producedBytes = try {
            TotemCodecSys.deflate(TotemCodecSys.FORMAT_ZLIB, level, nativeInput, destinationSegment)
        } finally {
            Reference.reachabilityFence(input)
            Reference.reachabilityFence(nativeInput)
        }

        if (producedBytes <= 0L) {
            throw IllegalStateException(
                "Failed to ZLIB-compress segment of $inputSize bytes with bound $compressBound (native status $producedBytes)",
            )
        }

        val outputSegment = arena.allocateUninitialized(producedBytes)
        MemorySegment.copy(destinationSegment, 0L, outputSegment, 0L, producedBytes)

        return outputSegment
    }

    private fun decompressStreaming(
        nativeInput: MemorySegment,
        scratch: CompressionScratch,
    ): MemorySegment {
        val resultAddressSegment = scratch.resultAddressSegment
        val producedBytes = TotemCodecSys.inflateStreamTls(
            format = TotemCodecSys.FORMAT_ZLIB,
            source = nativeInput,
            outAddress = resultAddressSegment,
        )

        if (producedBytes < 0L) {
            throw IllegalArgumentException(
                "Malformed ZLIB stream of ${nativeInput.byteSize()} bytes (native status $producedBytes)",
            )
        }

        if (producedBytes == 0L) {
            return MemorySegment.NULL
        }

        val resultAddress = resultAddressSegment.get(ValueLayout.JAVA_LONG_UNALIGNED, 0L)
        return MemorySegment.ofAddress(resultAddress).reinterpret(producedBytes)
    }

}
