package org.punkrecordz.totem.io.memory

import java.lang.foreign.MemorySegment
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

internal class SlabBucketStore(
    private val policy: SlabPoolPolicy,
    private val freeRaw: (MemorySegment) -> Unit,
    private val nanoTimeProvider: () -> Long,
    private val onSlabCached: () -> Unit,
) {

    // lifo reuse keeps the most recently faulted virtual pages and tlb entries warm
    private val bucketDeques: Array<ConcurrentLinkedDeque<PooledSlab>> =
        Array(SLAB_CAPACITIES_BYTES.size) { ConcurrentLinkedDeque() }

    private val bucketCounts: Array<AtomicInteger> =
        Array(SLAB_CAPACITIES_BYTES.size) { AtomicInteger(0) }

    private val totalCachedBytes: AtomicLong = AtomicLong(0L)

    val cachedBytes: Long
        get() = totalCachedBytes.get()

    fun findBucketIndex(byteSize: Long): Int {
        for (index in SLAB_CAPACITIES_BYTES.indices) {
            if (SLAB_CAPACITIES_BYTES[index] >= byteSize) {
                return index
            }
        }

        return SLAB_CAPACITIES_BYTES.lastIndex
    }

    fun capacityOf(bucketIndex: Int): Long = SLAB_CAPACITIES_BYTES[bucketIndex]

    fun poll(
        bucketIndex: Int,
        slabCapacity: Long,
    ): PooledSlab? {
        val cachedSlab = bucketDeques[bucketIndex].pollFirst() ?: return null
        bucketCounts[bucketIndex].decrementAndGet()
        totalCachedBytes.addAndGet(-slabCapacity)

        return cachedSlab
    }

    fun release(
        segment: MemorySegment,
        bucketIndex: Int,
        slabCapacity: Long,
        leasedBytes: Long = 0L,
    ) {
        val forceRefresh = slabCapacity >= SlabPoolPolicy.LARGE_SLAB_THRESHOLD_BYTES
        val budget = policy.currentBudgetBytes(totalCachedBytes.get() + leasedBytes, forceRefresh = forceRefresh)
        if (slabCapacity > budget || bucketCounts[bucketIndex].get() >= maxBucketSlabs(slabCapacity)) {
            freeRaw(segment)
            return
        }

        val nowNanos = nanoTimeProvider()
        val maxAllowedBeforeAdd = budget - slabCapacity
        if (totalCachedBytes.get() > maxAllowedBeforeAdd) {
            evictToFit(targetMaxBytes = maxAllowedBeforeAdd, nowNanos = nowNanos)
        }

        if (tryReserveCacheBudget(bucketIndex, slabCapacity, budget)) {
            bucketDeques[bucketIndex].offerFirst(PooledSlab(segment.address(), nowNanos))
            onSlabCached()
            return
        }

        freeRaw(segment)
    }

    fun evictExpired(nowNanos: Long) {
        for (bucketIndex in SLAB_CAPACITIES_BYTES.indices) {
            val slabCapacity = SLAB_CAPACITIES_BYTES[bucketIndex]
            val ttlNanos = policy.idleTtlNanos(slabCapacity)
            val deque = bucketDeques[bucketIndex]

            while (true) {
                val candidate = deque.peekLast() ?: break
                if ((nowNanos - candidate.releasedAtNanos) < ttlNanos) {
                    break
                }

                if (deque.removeLastOccurrence(candidate)) {
                    bucketCounts[bucketIndex].decrementAndGet()
                    totalCachedBytes.addAndGet(-slabCapacity)
                    freeRaw(MemorySegment.ofAddress(candidate.address))
                }
            }
        }
    }

    fun evictToFit(
        targetMaxBytes: Long,
        nowNanos: Long,
    ) {
        evictExpired(nowNanos)

        var retriesWithoutProgress = 0
        while (totalCachedBytes.get() > targetMaxBytes) {
            var oldestBucketIndex = -1
            var oldestSlab: PooledSlab? = null

            for (bucketIndex in SLAB_CAPACITIES_BYTES.indices) {
                val candidate = bucketDeques[bucketIndex].peekLast() ?: continue
                val currentOldest = oldestSlab
                if (currentOldest == null || (candidate.releasedAtNanos - currentOldest.releasedAtNanos) < 0L) {
                    oldestBucketIndex = bucketIndex
                    oldestSlab = candidate
                }
            }

            val targetSlab = oldestSlab ?: break
            val slabCapacity = SLAB_CAPACITIES_BYTES[oldestBucketIndex]
            if (bucketDeques[oldestBucketIndex].removeLastOccurrence(targetSlab)) {
                bucketCounts[oldestBucketIndex].decrementAndGet()
                totalCachedBytes.addAndGet(-slabCapacity)
                freeRaw(MemorySegment.ofAddress(targetSlab.address))
                retriesWithoutProgress = 0
            } else {
                retriesWithoutProgress += 1
                if (retriesWithoutProgress >= MAX_EVICTION_RETRIES) {
                    break
                }
            }
        }
    }

    private fun tryReserveCacheBudget(
        bucketIndex: Int,
        slabCapacity: Long,
        budgetBytes: Long,
    ): Boolean {
        val bucketCounter = bucketCounts[bucketIndex]
        val maxSlabsInBucket = maxBucketSlabs(slabCapacity)

        while (true) {
            val currentCount = bucketCounter.get()
            if (currentCount >= maxSlabsInBucket) {
                return false
            }
            if (bucketCounter.compareAndSet(currentCount, currentCount + 1)) {
                break
            }
        }

        while (true) {
            val currentBytes = totalCachedBytes.get()
            if (currentBytes > budgetBytes - slabCapacity) {
                bucketCounter.decrementAndGet()
                return false
            }

            val updatedBytes = currentBytes + slabCapacity
            if (totalCachedBytes.compareAndSet(currentBytes, updatedBytes)) {
                return true
            }
        }
    }

    private fun maxBucketSlabs(slabCapacity: Long): Int =
        if (slabCapacity >= SlabPoolPolicy.LARGE_SLAB_THRESHOLD_BYTES) {
            MAX_LARGE_SLABS_PER_BUCKET
        } else {
            MAX_SLABS_PER_BUCKET
        }

    companion object {

        private const val MEBIBYTE: Long = SlabPoolPolicy.MEBIBYTE
        const val MIN_POOLED_BYTES: Long = 1L * MEBIBYTE
        const val MAX_SLAB_CAPACITY_BYTES: Long = 2048L * MEBIBYTE
        private const val MAX_SLABS_PER_BUCKET: Int = 6
        private const val MAX_LARGE_SLABS_PER_BUCKET: Int = 2
        private const val MAX_EVICTION_RETRIES: Int = 32

        private val SLAB_CAPACITIES_BYTES: LongArray = longArrayOf(
            1L * MEBIBYTE, (3L * MEBIBYTE) / 2L, 2L * MEBIBYTE, 3L * MEBIBYTE,
            4L * MEBIBYTE, 6L * MEBIBYTE, 8L * MEBIBYTE, 12L * MEBIBYTE,
            16L * MEBIBYTE, 24L * MEBIBYTE, 32L * MEBIBYTE, 48L * MEBIBYTE,
            64L * MEBIBYTE, 96L * MEBIBYTE, 128L * MEBIBYTE, 192L * MEBIBYTE,
            256L * MEBIBYTE, 384L * MEBIBYTE, 512L * MEBIBYTE, 768L * MEBIBYTE,
            1024L * MEBIBYTE, 1536L * MEBIBYTE, 2048L * MEBIBYTE,
        )

    }

}
