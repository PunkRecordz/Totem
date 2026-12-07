package org.punkrecordz.totem.anvil

import org.punkrecordz.totem.ffi.TotemAnvilCodecSys
import org.punkrecordz.totem.ffi.TotemCodecSys
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout
import java.lang.ref.Reference
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

internal class AnvilInflateWindow(
    val chunkCount: Int,
    initialCapacityBytes: Long = AnvilRegionBufferPool.DEFAULT_BUFFER_BYTES,
) : AutoCloseable {

    val entries: MemorySegment = acquireEntriesSegment(chunkCount)

    var output: PooledRegionBuffer = AnvilRegionBufferPool.acquire(initialCapacityBytes)
        private set

    var firstChunk: Int = 0
        private set

    private var closed: Boolean = false

    fun ensureMinimumCapacity(minCapacityBytes: Long) {
        if (output.capacityBytes >= minCapacityBytes) {
            return
        }

        val grownBuffer = AnvilRegionBufferPool.acquire(minCapacityBytes)
        val previousOutput = output
        output = grownBuffer
        AnvilRegionBufferPool.release(previousOutput)
    }

    fun inflate(
        regionSegment: MemorySegment,
        windowFirstChunk: Int,
        parallel: Boolean,
    ) {
        firstChunk = windowFirstChunk

        var usedBytes = invokeInflate(regionSegment, windowFirstChunk, output, parallel)
        if (usedBytes < 0L && usedBytes != TotemCodecSys.STATUS_INVALID_ARGUMENT) {
            val previousOutput = output
            output = AnvilRegionBufferPool.acquire(-usedBytes)
            AnvilRegionBufferPool.release(previousOutput)
            usedBytes = invokeInflate(regionSegment, windowFirstChunk, output, parallel)
        }

        check(usedBytes >= 0L) {
            "Native batch inflate of chunks $windowFirstChunk..${windowFirstChunk + chunkCount - 1} failed with status $usedBytes"
        }
    }

    override fun close() {
        if (closed) {
            return
        }

        closed = true
        try {
            AnvilRegionBufferPool.release(output)
        } finally {
            releaseEntriesSegment(chunkCount, entries)
        }
    }

    private fun invokeInflate(
        regionSegment: MemorySegment,
        windowFirstChunk: Int,
        destinationBuffer: PooledRegionBuffer,
        parallel: Boolean,
    ): Long = try {
        TotemAnvilCodecSys.inflateChunks(
            regionSegment,
            windowFirstChunk,
            chunkCount,
            destinationBuffer.segment,
            entries,
            parallel,
        )
    } finally {
        Reference.reachabilityFence(regionSegment)
        Reference.reachabilityFence(destinationBuffer)
        Reference.reachabilityFence(entries)
    }

    companion object {

        private const val SMALL_WINDOW_CHUNKS: Int = 8
        private const val LARGE_WINDOW_CHUNKS: Int = 256
        private const val MAX_POOLED_ENTRY_SEGMENTS: Int = 32
        private const val ENTRY_BYTES_PER_CHUNK: Long = 2L * Long.SIZE_BYTES

        private val smallEntriesPool = ConcurrentLinkedQueue<MemorySegment>()
        private val smallEntriesCount = AtomicInteger(0)
        private val largeEntriesPool = ConcurrentLinkedQueue<MemorySegment>()
        private val largeEntriesCount = AtomicInteger(0)

        private fun acquireEntriesSegment(chunkCount: Int): MemorySegment = when {
            chunkCount <= SMALL_WINDOW_CHUNKS -> pollOrAllocate(
                pool = smallEntriesPool,
                count = smallEntriesCount,
                byteSize = SMALL_WINDOW_CHUNKS.toLong() * ENTRY_BYTES_PER_CHUNK,
            )
            chunkCount <= LARGE_WINDOW_CHUNKS -> pollOrAllocate(
                pool = largeEntriesPool,
                count = largeEntriesCount,
                byteSize = LARGE_WINDOW_CHUNKS.toLong() * ENTRY_BYTES_PER_CHUNK,
            )
            else -> Arena.ofAuto().allocate(chunkCount.toLong() * ENTRY_BYTES_PER_CHUNK, ValueLayout.JAVA_LONG.byteSize())
        }

        private fun releaseEntriesSegment(
            chunkCount: Int,
            entriesSegment: MemorySegment,
        ) {
            when {
                chunkCount <= SMALL_WINDOW_CHUNKS -> offerIfUnderCap(smallEntriesPool, smallEntriesCount, entriesSegment)
                chunkCount <= LARGE_WINDOW_CHUNKS -> offerIfUnderCap(largeEntriesPool, largeEntriesCount, entriesSegment)
            }
        }

        private fun pollOrAllocate(
            pool: ConcurrentLinkedQueue<MemorySegment>,
            count: AtomicInteger,
            byteSize: Long,
        ): MemorySegment {
            val recycled = pool.poll()
            if (recycled != null) {
                count.decrementAndGet()
                return recycled
            }

            return Arena.ofAuto().allocate(byteSize, ValueLayout.JAVA_LONG.byteSize())
        }

        private fun offerIfUnderCap(
            pool: ConcurrentLinkedQueue<MemorySegment>,
            count: AtomicInteger,
            segment: MemorySegment,
        ) {
            while (true) {
                val currentCount = count.get()
                if (currentCount >= MAX_POOLED_ENTRY_SEGMENTS) {
                    return
                }

                if (count.compareAndSet(currentCount, currentCount + 1)) {
                    pool.offer(segment)
                    return
                }
            }
        }

    }

}
