package org.punkrecordz.totem.io.compression

import org.punkrecordz.totem.ffi.TotemCodecSys
import org.punkrecordz.totem.io.allocateUninitialized
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout
import java.lang.ref.Reference

private const val PARALLEL_THRESHOLD_BYTES: Long = 256L * 1024L
private const val MAX_TLS_RETAIN_BYTES: Long = 64L * 1024L * 1024L

class GzipCompression(val level: Int = 1) : Compression {

    override fun decompress(
        input: MemorySegment,
        arena: Arena,
    ): MemorySegment = GzipParallelDecompressor.decompress(input, arena)

    override fun decompressTransient(input: MemorySegment): MemorySegment =
        GzipParallelDecompressor.decompressTransient(input)

    override fun compress(
        input: MemorySegment,
        arena: Arena,
    ): MemorySegment = copyToArena(compressTransient(input), arena)

    override fun compress(
        slices: List<MemorySegment>,
        arena: Arena,
    ): MemorySegment {
        if (slices.isEmpty()) {
            return compress(MemorySegment.NULL, arena)
        }

        if (slices.size == 1) {
            return compress(slices[0], arena)
        }

        return copyToArena(compressTransient(slices), arena)
    }

    internal fun compressTransient(input: MemorySegment): MemorySegment {
        val inputSize = input.byteSize()
        if (TotemCodecSys.nativeParallelism <= 1 || inputSize < PARALLEL_THRESHOLD_BYTES) {
            return compressSequentialTransient(input)
        }

        val scratch = CompressionScratch.get()
        val nativeInput = scratch.nativeSource(input)
        val descriptors = scratch.prepareSingleDescriptor(nativeInput)

        return try {
            compressDescriptorsToTransient(descriptors, descriptorCount = 1)
        } finally {
            Reference.reachabilityFence(input)
            Reference.reachabilityFence(nativeInput)
            Reference.reachabilityFence(descriptors)
        }
    }

    internal fun compressTransient(slices: List<MemorySegment>): MemorySegment {
        if (slices.isEmpty()) {
            return compressSequentialTransient(MemorySegment.NULL)
        }

        if (slices.size == 1) {
            return compressTransient(slices[0])
        }

        val scratch = CompressionScratch.get()

        return GzipSliceStaging.withStagedDescriptors(slices, scratch) { descriptors, descriptorCount ->
            when (descriptorCount) {
                0 -> compressSequentialTransient(MemorySegment.NULL)
                else -> compressDescriptorsToTransient(descriptors, descriptorCount)
            }
        }
    }

    private fun compressSequentialTransient(input: MemorySegment): MemorySegment {
        val inputSize = input.byteSize()
        require(inputSize <= Int.MAX_VALUE.toLong()) {
            "GZIP sequential compression size ($inputSize bytes) exceeds Int.MAX_VALUE"
        }

        val scratch = CompressionScratch.get()
        val sourceSegment = scratch.nativeSource(input)
        val compressBound = TotemCodecSys.deflateBound(TotemCodecSys.FORMAT_GZIP, inputSize)
        val destinationSegment = scratch.ensureOutputCapacity(compressBound).asSlice(0L, compressBound)

        val compressedBytes = try {
            TotemCodecSys.deflate(TotemCodecSys.FORMAT_GZIP, level, sourceSegment, destinationSegment)
        } finally {
            Reference.reachabilityFence(input)
            Reference.reachabilityFence(sourceSegment)
        }

        if (compressedBytes <= 0L) {
            throw IllegalStateException(
                "Failed to GZIP-compress segment of $inputSize bytes with bound $compressBound (native status $compressedBytes)",
            )
        }

        return destinationSegment.asSlice(0L, compressedBytes)
    }

    private fun compressDescriptorsToTransient(
        descriptors: MemorySegment,
        descriptorCount: Int,
    ): MemorySegment {
        val scratch = CompressionScratch.get()
        val resultAddressSegment = scratch.resultAddressSegment
        val compressedBytes = TotemCodecSys.gzipCompressSlicesTls(
            level = level,
            descriptors = descriptors,
            sliceCount = descriptorCount,
            outAddress = resultAddressSegment,
        )

        if (compressedBytes < 0L) {
            throw IllegalStateException(
                "Failed to GZIP-compress $descriptorCount slices in native TLS buffer (native status $compressedBytes)",
            )
        }

        if (compressedBytes == 0L) {
            return compressSequentialTransient(MemorySegment.NULL)
        }

        val resultAddress = resultAddressSegment.get(ValueLayout.JAVA_LONG_UNALIGNED, 0L)
        if (resultAddress == 0L) {
            throw IllegalStateException(
                "Native TLS GZIP compression returned null buffer for $descriptorCount slices",
            )
        }

        return MemorySegment.ofAddress(resultAddress).reinterpret(compressedBytes)
    }

    internal fun trimTransientResultIfOversized(byteCount: Long) {
        if (byteCount > MAX_TLS_RETAIN_BYTES) {
            TotemCodecSys.gzipTrimTlsResult(MAX_TLS_RETAIN_BYTES)
        }
    }

    private fun copyToArena(
        transientSegment: MemorySegment,
        arena: Arena,
    ): MemorySegment {
        val byteCount = transientSegment.byteSize()
        if (byteCount == 0L) {
            return arena.allocate(0L)
        }

        return try {
            val outputSegment = arena.allocateUninitialized(byteCount)
            MemorySegment.copy(transientSegment, 0L, outputSegment, 0L, byteCount)
            outputSegment
        } finally {
            trimTransientResultIfOversized(byteCount)
        }
    }

}
