package org.punkrecordz.totem.anvil

import org.punkrecordz.totem.io.memory.NativeSlabPool
import org.punkrecordz.totem.io.memory.SlabPoolPolicy
import java.lang.foreign.Arena

object AnvilRegionBufferPool {

    const val DEFAULT_BUFFER_BYTES: Long = 8L * 1024L * 1024L

    private const val SIZE_CLASS_COUNT: Int = 4
    private const val MAX_TOTAL_RETAINED_BYTES: Long = 512L * 1024L * 1024L

    val maxPooledBuffers: Int = minOf(16, maxOf(4, Runtime.getRuntime().availableProcessors()))

    // power-of-two size classes (8..64 MiB) recycle region and batch windows while bounding retained native memory
    private val sizeClasses: Array<RegionBufferSizeClass> = Array(SIZE_CLASS_COUNT) { classIndex ->
        RegionBufferSizeClass(
            capacityBytes = DEFAULT_BUFFER_BYTES shl classIndex,
            maxRetained = when (classIndex) {
                0, 1 -> maxPooledBuffers
                2 -> maxOf(2, maxPooledBuffers / 2)
                else -> maxOf(1, maxPooledBuffers / 4)
            },
        )
    }

    init {
        NativeSlabPool.registerIdleReapHook(
            hasCachedEntries = { pooledBufferCount() > 0 },
            trimIdleAndOverBudget = { trimIdleAndOverBudget() },
        )
    }

    internal fun acquire(requiredBytes: Long = DEFAULT_BUFFER_BYTES): PooledRegionBuffer {
        val sizeClass = sizeClassFor(requiredBytes)
            ?: return PooledRegionBuffer.owned(Arena.ofShared(), requiredBytes)

        sizeClass.poll()?.let { recycledBuffer -> return recycledBuffer }

        val ownedArena = Arena.ofShared()
        return PooledRegionBuffer.recyclable(ownedArena, sizeClass.capacityBytes)
    }

    internal fun release(buffer: PooledRegionBuffer) {
        if (!buffer.isRecyclable) {
            buffer.closeOwnedArena()
            return
        }

        val targetClass = sizeClasses.firstOrNull { sizeClass -> sizeClass.capacityBytes == buffer.capacityBytes }
        val withinCap = targetClass != null && (pooledBytes() + buffer.capacityBytes) <= currentRetentionCapBytes()
        if (!withinCap) {
            buffer.closeOwnedArena()
            return
        }

        buffer.lastReleasedNanos = System.nanoTime()
        if (targetClass.offer(buffer)) {
            NativeSlabPool.scheduleReaperIfNeeded()
        } else {
            buffer.closeOwnedArena()
        }
    }

    fun pooledBufferCount(): Int = sizeClasses.sumOf { sizeClass -> sizeClass.retainedCount }

    internal fun pooledBytes(): Long =
        sizeClasses.sumOf { sizeClass -> sizeClass.retainedCount.toLong() * sizeClass.capacityBytes }

    internal fun trimIdleAndOverBudget(
        idleTtlNanos: Long = SlabPoolPolicy.DEFAULT_STANDARD_IDLE_NANOS,
        nowNanos: Long = System.nanoTime(),
    ) {
        val cutoffNanos = nowNanos - idleTtlNanos
        sizeClasses.forEach { sizeClass -> sizeClass.trimIdle(cutoffNanos) }

        val maxBytes = currentRetentionCapBytes()
        while (pooledBytes() > maxBytes) {
            var evicted = false
            for (classIndex in sizeClasses.lastIndex downTo 0) {
                if (sizeClasses[classIndex].trimOne()) {
                    evicted = true
                    break
                }
            }
            if (!evicted) {
                break
            }
        }
    }

    fun clear() {
        sizeClasses.forEach { sizeClass -> sizeClass.drain() }
    }

    private fun currentRetentionCapBytes(): Long =
        minOf(MAX_TOTAL_RETAINED_BYTES, NativeSlabPool.currentBudgetBytes())

    private fun sizeClassFor(requiredBytes: Long): RegionBufferSizeClass? =
        sizeClasses.firstOrNull { sizeClass -> requiredBytes <= sizeClass.capacityBytes }

}
