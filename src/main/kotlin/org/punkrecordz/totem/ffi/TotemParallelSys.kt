package org.punkrecordz.totem.ffi

import java.lang.foreign.MemorySegment

internal object TotemParallelSys {

    fun decodeVarIntShortsParallel(
        sourceSlice: MemorySegment,
        destinationSlice: MemorySegment,
        expectedSize: Int,
    ): Long {
        val status = TotemParallelBindings.decodeVarIntShortsParallel.invokeExact(
            sourceSlice,
            sourceSlice.byteSize(),
            destinationSlice,
            expectedSize,
        ) as Long

        return VarIntDecodeStatus.verify(status, expectedSize)
    }

    fun calculateVarIntPartitionSizes(
        sourceSlice: MemorySegment,
        elementCount: Long,
        partitionSizesOut: MemorySegment,
        maxPartitions: Int,
        partitionCountOut: MemorySegment,
        chunkSizeOut: MemorySegment,
    ): Long {
        val totalBytes = TotemParallelBindings.varIntPartitionSizes.invokeExact(
            sourceSlice,
            elementCount,
            partitionSizesOut,
            maxPartitions,
            partitionCountOut,
            chunkSizeOut,
        ) as Long

        if (totalBytes < 0L) {
            throw IllegalStateException("Native VarInt partition sizing failed with status $totalBytes")
        }

        return totalBytes
    }

    fun encodeShortsVarIntParallel(
        sourceSlice: MemorySegment,
        elementCount: Long,
        partitionSizes: MemorySegment,
        partitionCount: Int,
        chunkSize: Long,
        destinationSlice: MemorySegment,
    ): Long {
        val writtenBytes = TotemParallelBindings.encodeShortsVarIntParallel.invokeExact(
            sourceSlice,
            elementCount,
            partitionSizes,
            partitionCount,
            chunkSize,
            destinationSlice,
            destinationSlice.byteSize(),
        ) as Long

        if (writtenBytes < 0L) {
            throw IllegalStateException("Native parallel VarInt encoding failed with status $writtenBytes")
        }

        return writtenBytes
    }

    fun replaceShortsParallel(
        dataSlice: MemorySegment,
        length: Long,
        target: Short,
        replacement: Short,
    ) {
        TotemParallelBindings.replaceShortsParallel.invokeExact(dataSlice, length, target, replacement)
    }

    fun fillShortsParallel(
        dataSlice: MemorySegment,
        length: Long,
        value: Short,
    ) {
        TotemParallelBindings.fillShortsParallel.invokeExact(dataSlice, length, value)
    }

    fun translateShortsParallel(
        dataSlice: MemorySegment,
        length: Long,
        lookupTableSlice: MemorySegment,
    ) {
        TotemParallelBindings.translateShortsLutParallel.invokeExact(dataSlice, length, lookupTableSlice)
    }

    fun replaceVarIntBytesParallel(
        dataSlice: MemorySegment,
        byteLength: Long,
        target: Byte,
        replacement: Byte,
    ) {
        val status = TotemParallelBindings.replaceVarIntBytesParallel.invokeExact(
            dataSlice,
            byteLength,
            target,
            replacement,
        ) as Int

        if (status < 0) {
            throw IllegalArgumentException(
                "In-place VarInt replacement failed with status $status for target=$target, replacement=$replacement",
            )
        }
    }

    fun calculateVarIntTranslatePartitionSizes(
        sourceSlice: MemorySegment,
        byteLength: Long,
        lookupTableSlice: MemorySegment,
        byteBoundariesOut: MemorySegment,
        partitionSizesOut: MemorySegment,
        maxPartitions: Int,
        partitionCountOut: MemorySegment,
    ): Long {
        val totalBytes = TotemParallelBindings.varIntTranslatePartitionSizes.invokeExact(
            sourceSlice,
            byteLength,
            lookupTableSlice,
            byteBoundariesOut,
            partitionSizesOut,
            maxPartitions,
            partitionCountOut,
        ) as Long

        if (totalBytes < 0L) {
            throw IllegalArgumentException(
                "Malformed VarInt stream during translate sizing (sourceBytes=$byteLength, status=$totalBytes)",
            )
        }

        return totalBytes
    }

    fun translateVarIntParallel(
        sourceSlice: MemorySegment,
        byteLength: Long,
        lookupTableSlice: MemorySegment,
        byteBoundaries: MemorySegment,
        partitionSizes: MemorySegment,
        partitionCount: Int,
        destinationSlice: MemorySegment,
    ): Long {
        val writtenBytes = TotemParallelBindings.varIntTranslateParallel.invokeExact(
            sourceSlice,
            byteLength,
            lookupTableSlice,
            byteBoundaries,
            partitionSizes,
            partitionCount,
            destinationSlice,
            destinationSlice.byteSize(),
        ) as Long

        if (writtenBytes < 0L) {
            throw IllegalStateException(
                "Native parallel VarInt translation failed with status $writtenBytes (sourceBytes=$byteLength)",
            )
        }

        return writtenBytes
    }

}
