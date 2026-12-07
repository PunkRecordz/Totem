package org.punkrecordz.totem.anvil

import java.io.IOException
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout
import java.util.concurrent.Future

internal object AnvilBatchInflater {

    private const val ENTRY_ABSENT: Long = -1L
    private const val ENTRY_CORRUPT: Long = -2L
    private const val ENTRY_UNKNOWN_COMPRESSION: Long = -4L

    // sequential windows stay cache-resident; parallel windows are large enough to balance the native pool
    private const val PARALLEL_WINDOW_CHUNKS: Int = 256
    private const val SEQUENTIAL_WINDOW_CHUNKS: Int = 8
    private const val ONE_MEBIBYTE_BYTES: Long = 1024L * 1024L
    private const val PARALLEL_ESTIMATE_FLOOR_BYTES: Long = 16L * ONE_MEBIBYTE_BYTES
    private const val PARALLEL_ESTIMATE_CAP_BYTES: Long = 32L * ONE_MEBIBYTE_BYTES

    fun forEach(
        state: AnvilRegionState.ReadOnlyLoaded,
        sectorTable: AnvilSectorTable,
        parallel: Boolean,
        consumer: ChunkSliceConsumer,
    ) {
        val regionBuffer = state.pooledBuffer ?: return
        val regionSegment = regionBuffer.segment.asSlice(0L, state.actualFileSize)

        if (parallel) {
            forEachPipelined(state, sectorTable, regionSegment, consumer)
            return
        }

        AnvilInflateWindow(SEQUENTIAL_WINDOW_CHUNKS).use { window ->
            var firstChunk = 0
            while (firstChunk < AnvilSectorTable.CHUNK_COUNT) {
                if (sectorTable.hasAnyChunk(firstChunk, SEQUENTIAL_WINDOW_CHUNKS)) {
                    window.inflate(regionSegment, firstChunk, parallel = false)
                    dispatchWindow(state, sectorTable, window, consumer)
                }
                firstChunk += SEQUENTIAL_WINDOW_CHUNKS
            }
        }
    }

    // the native pool inflates window N + 1 while the caller consumes window N
    private fun forEachPipelined(
        state: AnvilRegionState.ReadOnlyLoaded,
        sectorTable: AnvilSectorTable,
        regionSegment: MemorySegment,
        consumer: ChunkSliceConsumer,
    ) {
        val windowStarts = IntArray(AnvilSectorTable.CHUNK_COUNT / PARALLEL_WINDOW_CHUNKS)
        var windowCount = 0
        var firstChunk = 0
        while (firstChunk < AnvilSectorTable.CHUNK_COUNT) {
            if (sectorTable.hasAnyChunk(firstChunk, PARALLEL_WINDOW_CHUNKS)) {
                windowStarts[windowCount++] = firstChunk
            }
            firstChunk += PARALLEL_WINDOW_CHUNKS
        }

        if (windowCount == 0) {
            return
        }

        val firstEstimate = estimateParallelWindowBytes(sectorTable, windowStarts[0])
        val firstWindow = AnvilInflateWindow(PARALLEL_WINDOW_CHUNKS, firstEstimate)
        val secondWindow = if (windowCount > 1) {
            val secondEstimate = maxOf(firstEstimate, estimateParallelWindowBytes(sectorTable, windowStarts[1]))
            AnvilInflateWindow(PARALLEL_WINDOW_CHUNKS, secondEstimate)
        } else {
            null
        }
        var inFlight: Future<*>? = null

        try {
            firstWindow.inflate(regionSegment, windowStarts[0], parallel = true)

            for (windowNumber in 0 until windowCount) {
                val currentWindow = if ((windowNumber and 1) == 0 || secondWindow == null) firstWindow else secondWindow
                val nextWindow = if ((windowNumber and 1) == 0) secondWindow else firstWindow

                inFlight?.let { pendingTask ->
                    AnvilNativeExecutor.awaitCompletion(pendingTask, rethrowFailure = true)
                    inFlight = null
                }

                if (windowNumber + 1 < windowCount && nextWindow != null) {
                    val nextFirstChunk = windowStarts[windowNumber + 1]
                    val requiredEstimate = maxOf(
                        currentWindow.output.capacityBytes,
                        estimateParallelWindowBytes(sectorTable, nextFirstChunk),
                    )
                    nextWindow.ensureMinimumCapacity(requiredEstimate)
                    inFlight = AnvilNativeExecutor.executor.submit {
                        nextWindow.inflate(regionSegment, nextFirstChunk, parallel = true)
                    }
                }

                dispatchWindow(state, sectorTable, currentWindow, consumer)
            }
        } finally {
            inFlight?.let { pendingTask -> AnvilNativeExecutor.awaitCompletion(pendingTask, rethrowFailure = false) }
            firstWindow.close()
            secondWindow?.close()
        }
    }

    private fun estimateParallelWindowBytes(
        sectorTable: AnvilSectorTable,
        firstChunk: Int,
    ): Long {
        val presentChunks = sectorTable.countPresentChunks(firstChunk, PARALLEL_WINDOW_CHUNKS)
        val sectorBytes = sectorTable.sumSectorBytes(firstChunk, PARALLEL_WINDOW_CHUNKS)

        if (presentChunks >= 64 || sectorBytes > ONE_MEBIBYTE_BYTES) {
            return maxOf(PARALLEL_ESTIMATE_FLOOR_BYTES, sectorBytes * 6L)
                .coerceAtMost(PARALLEL_ESTIMATE_CAP_BYTES)
        }

        return AnvilRegionBufferPool.DEFAULT_BUFFER_BYTES
    }

    private fun dispatchWindow(
        state: AnvilRegionState.ReadOnlyLoaded,
        sectorTable: AnvilSectorTable,
        window: AnvilInflateWindow,
        consumer: ChunkSliceConsumer,
    ) {
        val output = window.output.segment
        val entries = window.entries

        for (slot in 0 until window.chunkCount) {
            val chunkIndex = window.firstChunk + slot
            val entryOffset = entries.getAtIndex(ValueLayout.JAVA_LONG, slot * 2L)
            val entryLength = entries.getAtIndex(ValueLayout.JAVA_LONG, slot * 2L + 1L)

            val uncompressedNbt = when {
                entryLength >= 0L -> output.asSlice(entryOffset, entryLength)
                entryLength == ENTRY_ABSENT -> continue
                entryLength == ENTRY_UNKNOWN_COMPRESSION -> throw IOException(
                    "Unknown Anvil chunk compression type: $entryOffset",
                )
                // corrupt or oversized payloads replay the scalar path for its streaming fallback and precise errors
                entryLength == ENTRY_CORRUPT -> {
                    val validatedPayload =
                        AnvilChunkReader.readValidatedPayload(state, sectorTable.offsets[chunkIndex]) ?: continue
                    AnvilChunkReader.decompressTransient(validatedPayload)
                }
                else -> throw IllegalStateException(
                    "Unexpected native batch entry status $entryLength for chunk index $chunkIndex",
                )
            }

            consumer.accept(chunkIndex and 31, chunkIndex ushr 5, uncompressedNbt)
        }
    }

}
