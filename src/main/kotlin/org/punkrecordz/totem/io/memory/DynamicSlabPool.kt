package org.punkrecordz.totem.io.memory

import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.util.concurrent.atomic.AtomicLong

internal class DynamicSlabPool(
    private val policy: SlabPoolPolicy,
    private val allocateRaw: (Long) -> MemorySegment,
    private val freeRaw: (MemorySegment) -> Unit,
    private val nanoTimeProvider: () -> Long = System::nanoTime,
    onSlabCached: () -> Unit = {},
) {

    private val store: SlabBucketStore = SlabBucketStore(
        policy = policy,
        freeRaw = freeRaw,
        nanoTimeProvider = nanoTimeProvider,
        onSlabCached = onSlabCached,
    )

    private val totalLeasedBytes: AtomicLong = AtomicLong(0L)

    val cachedBytes: Long
        get() = store.cachedBytes

    private fun managedBytes(): Long = store.cachedBytes + totalLeasedBytes.get()

    fun currentBudgetBytes(forceRefresh: Boolean = false): Long =
        policy.currentBudgetBytes(managedBytes(), forceRefresh)

    fun allocate(
        byteSize: Long,
        arena: Arena,
    ): MemorySegment {
        require(byteSize >= 0L) {
            "Allocation size must be non-negative: byteSize=$byteSize"
        }

        if (byteSize == 0L) {
            return MemorySegment.NULL
        }

        if (byteSize < SlabBucketStore.MIN_POOLED_BYTES || byteSize > SlabBucketStore.MAX_SLAB_CAPACITY_BYTES) {
            return allocateDirect(byteSize, arena)
        }

        val bucketIndex = store.findBucketIndex(byteSize)
        val slabCapacity = store.capacityOf(bucketIndex)
        val cachedSlab = store.poll(bucketIndex, slabCapacity)

        if (cachedSlab != null) {
            return wrapPooledSegment(
                rawSegment = MemorySegment.ofAddress(cachedSlab.address),
                requestedBytes = byteSize,
                arena = arena,
                bucketIndex = bucketIndex,
                slabCapacity = slabCapacity,
            )
        }

        val budget = policy.currentBudgetBytes(managedBytes(), forceRefresh = false)
        if (slabCapacity > budget) {
            return allocateDirect(byteSize, arena)
        }

        val freshSegment = allocateRaw(slabCapacity)
        return wrapPooledSegment(
            rawSegment = freshSegment,
            requestedBytes = byteSize,
            arena = arena,
            bucketIndex = bucketIndex,
            slabCapacity = slabCapacity,
        )
    }

    fun trimIdleAndOverBudget() {
        val nowNanos = nanoTimeProvider()
        store.evictExpired(nowNanos)

        val cached = store.cachedBytes
        if (cached <= 0L) {
            return
        }

        val budget = policy.currentBudgetBytes(managedBytes(), forceRefresh = true)
        if (cached > budget) {
            store.evictToFit(targetMaxBytes = budget, nowNanos = nowNanos)
        }
    }

    private fun allocateDirect(
        byteSize: Long,
        arena: Arena,
    ): MemorySegment {
        val directSegment = allocateRaw(byteSize)

        return try {
            directSegment.reinterpret(byteSize, arena) { segmentToFree ->
                freeRaw(segmentToFree)
            }
        } catch (throwable: Throwable) {
            freeRaw(directSegment)
            throw throwable
        }
    }

    private fun wrapPooledSegment(
        rawSegment: MemorySegment,
        requestedBytes: Long,
        arena: Arena,
        bucketIndex: Int,
        slabCapacity: Long,
    ): MemorySegment {
        totalLeasedBytes.addAndGet(slabCapacity)

        return try {
            rawSegment.reinterpret(requestedBytes, arena) { releasedSegment ->
                releaseLeasedSlab(releasedSegment, bucketIndex, slabCapacity)
            }
        } catch (throwable: Throwable) {
            releaseLeasedSlab(rawSegment, bucketIndex, slabCapacity)
            throw throwable
        }
    }

    private fun releaseLeasedSlab(
        segment: MemorySegment,
        bucketIndex: Int,
        slabCapacity: Long,
    ) {
        try {
            store.release(segment, bucketIndex, slabCapacity, totalLeasedBytes.get())
        } finally {
            totalLeasedBytes.addAndGet(-slabCapacity)
        }
    }

}
