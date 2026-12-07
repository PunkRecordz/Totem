package org.punkrecordz.totem.view

import org.punkrecordz.totem.codec.BlockDataCodec
import org.punkrecordz.totem.concurrent.TotemThreadPool
import org.punkrecordz.totem.concurrent.awaitResult
import org.punkrecordz.totem.ffi.TotemBitPackSys
import java.lang.foreign.MemorySegment
import java.util.concurrent.Callable

internal object BitPackedParallelOperations {

    fun unpackNativeParallel(
        sourceSlice: MemorySegment,
        longsCount: Int,
        destinationSlice: MemorySegment,
        expectedSize: Int,
        bitsPerEntry: Int,
        precise: Boolean,
    ) {
        val blockElements = if (precise) 64 else (64 / bitsPerEntry)
        val blockWords = if (precise) bitsPerEntry else 1
        val totalBlocks = (expectedSize + blockElements - 1) / blockElements
        val availableCores = Runtime.getRuntime().availableProcessors().coerceIn(1, 16)
        val blocksPerPartition = (totalBlocks + availableCores - 1) / availableCores

        val rawSourceAddress = sourceSlice.address()
        val rawDestinationAddress = destinationSlice.address()

        val tasks = (0 until availableCores).mapNotNull { partitionIndex ->
            val startBlock = partitionIndex * blocksPerPartition
            if (startBlock >= totalBlocks) return@mapNotNull null

            val startElement = startBlock * blockElements
            val partitionElements = minOf(expectedSize - startElement, blocksPerPartition * blockElements)
            val startWord = startBlock * blockWords
            val availableWords = maxOf(0, longsCount - startWord)
            val neededWords = BlockDataCodec.calculatePackedLongCount(partitionElements, bitsPerEntry, precise)
            val partitionWords = minOf(availableWords, neededWords)

            Callable {
                val chunkSource = MemorySegment.ofAddress(
                    rawSourceAddress + (startWord.toLong() * Long.SIZE_BYTES),
                ).reinterpret(partitionWords.toLong() * Long.SIZE_BYTES)

                val chunkDestination = MemorySegment.ofAddress(
                    rawDestinationAddress + (startElement.toLong() * Short.SIZE_BYTES),
                ).reinterpret(partitionElements.toLong() * Short.SIZE_BYTES)

                TotemBitPackSys.unpackLongsToShorts(
                    chunkSource,
                    partitionWords.toLong(),
                    chunkDestination,
                    partitionElements.toLong(),
                    bitsPerEntry,
                    precise,
                    bigEndianSource = true,
                )
            }
        }

        awaitAll(tasks)
    }

    fun packNativeParallel(
        sourceSlice: MemorySegment,
        elementCount: Int,
        destinationSlice: MemorySegment,
        bitsPerEntry: Int,
        precise: Boolean,
    ) {
        val blockElements = if (precise) 64 else (64 / bitsPerEntry)
        val blockWords = if (precise) bitsPerEntry else 1
        val totalBlocks = (elementCount + blockElements - 1) / blockElements
        val availableCores = Runtime.getRuntime().availableProcessors().coerceIn(1, 16)
        val blocksPerPartition = (totalBlocks + availableCores - 1) / availableCores

        val rawSourceAddress = sourceSlice.address()
        val rawDestinationAddress = destinationSlice.address()

        val tasks = (0 until availableCores).mapNotNull { partitionIndex ->
            val startBlock = partitionIndex * blocksPerPartition
            if (startBlock >= totalBlocks) return@mapNotNull null

            val startElement = startBlock * blockElements
            val partitionElements = minOf(elementCount - startElement, blocksPerPartition * blockElements)
            val startWord = startBlock * blockWords
            val partitionWords = BlockDataCodec.calculatePackedLongCount(partitionElements, bitsPerEntry, precise)

            Callable {
                val chunkSource = MemorySegment.ofAddress(
                    rawSourceAddress + (startElement.toLong() * Short.SIZE_BYTES),
                ).reinterpret(partitionElements.toLong() * Short.SIZE_BYTES)

                val chunkDestination = MemorySegment.ofAddress(
                    rawDestinationAddress + (startWord.toLong() * Long.SIZE_BYTES),
                ).reinterpret(partitionWords.toLong() * Long.SIZE_BYTES)

                TotemBitPackSys.packShortsToLongs(
                    chunkSource,
                    partitionElements.toLong(),
                    chunkDestination,
                    partitionWords.toLong(),
                    bitsPerEntry,
                    precise,
                    bigEndianDestination = true,
                )
            }
        }

        awaitAll(tasks)
    }

    private fun <T> awaitAll(tasks: List<Callable<T>>) {
        val futures = TotemThreadPool.executor.invokeAll(tasks)
        for (future in futures) {
            future.awaitResult()
        }
    }

}
