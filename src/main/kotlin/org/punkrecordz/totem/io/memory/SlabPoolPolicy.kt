package org.punkrecordz.totem.io.memory

import com.sun.management.OperatingSystemMXBean
import java.lang.management.ManagementFactory
import java.util.concurrent.atomic.AtomicLong

internal interface SystemMemoryProbe {

    fun totalMemoryBytes(): Long

    fun freeMemoryBytes(): Long

}

internal object JvmSystemMemoryProbe : SystemMemoryProbe {

    private val operatingSystemBean: OperatingSystemMXBean? =
        ManagementFactory.getOperatingSystemMXBean() as? OperatingSystemMXBean

    override fun totalMemoryBytes(): Long = operatingSystemBean?.totalMemorySize ?: -1L

    override fun freeMemoryBytes(): Long = operatingSystemBean?.freeMemorySize ?: -1L

}

internal class SlabPoolPolicy(
    private val explicitMaxBytes: Long?,
    private val memoryProbe: SystemMemoryProbe = JvmSystemMemoryProbe,
    private val nanoTimeProvider: () -> Long = System::nanoTime,
    private val standardIdleNanos: Long = DEFAULT_STANDARD_IDLE_NANOS,
    private val largeIdleNanos: Long = DEFAULT_LARGE_IDLE_NANOS,
    private val refreshIntervalNanos: Long = DEFAULT_REFRESH_INTERVAL_NANOS,
) {

    private val cachedBudgetBytes: AtomicLong = AtomicLong(0L)
    private val lastRefreshNanos: AtomicLong = AtomicLong(0L)

    init {
        if (explicitMaxBytes != null) {
            cachedBudgetBytes.set(explicitMaxBytes)
        } else {
            cachedBudgetBytes.set(computeBudgetBytes(0L))
            lastRefreshNanos.set(nanoTimeProvider())
        }
    }

    fun currentBudgetBytes(
        managedBytes: Long,
        forceRefresh: Boolean = false,
    ): Long {
        if (explicitMaxBytes != null) {
            return explicitMaxBytes
        }

        val nowNanos = nanoTimeProvider()
        if (!forceRefresh && (nowNanos - lastRefreshNanos.get()) < refreshIntervalNanos) {
            return cachedBudgetBytes.get()
        }

        val updatedBudget = computeBudgetBytes(managedBytes)
        cachedBudgetBytes.set(updatedBudget)
        lastRefreshNanos.set(nowNanos)

        return updatedBudget
    }

    fun idleTtlNanos(slabCapacity: Long): Long = if (slabCapacity >= LARGE_SLAB_THRESHOLD_BYTES) {
        largeIdleNanos
    } else {
        standardIdleNanos
    }

    private fun computeBudgetBytes(managedBytes: Long): Long {
        val totalMemory = memoryProbe.totalMemoryBytes()
        val freeMemory = memoryProbe.freeMemoryBytes()
        if (totalMemory <= 0L || freeMemory < 0L) {
            return FALLBACK_MAX_CACHED_BYTES
        }

        // add pool-owned bytes (cached + actively leased) back to free OS RAM so our own slabs do not shrink the budget
        val headroomReserve = (totalMemory / 10L).coerceIn(MIN_OS_HEADROOM_BYTES, MAX_OS_HEADROOM_BYTES)
        val effectiveAvailable = saturatingAdd(freeMemory, managedBytes.coerceAtLeast(0L))
        val surplusAfterReserve = (effectiveAvailable - headroomReserve).coerceAtLeast(0L)
        val freeBasedCap = surplusAfterReserve / 2L
        val totalBasedCap = totalMemory / 6L

        return minOf(MAX_DYNAMIC_BUDGET_BYTES, totalBasedCap, freeBasedCap)
    }

    private fun saturatingAdd(
        first: Long,
        second: Long,
    ): Long = if (first > Long.MAX_VALUE - second) {
        Long.MAX_VALUE
    } else {
        first + second
    }

    companion object {

        const val MEBIBYTE: Long = 1024L * 1024L
        const val LARGE_SLAB_THRESHOLD_BYTES: Long = 256L * MEBIBYTE
        const val MAX_DYNAMIC_BUDGET_BYTES: Long = 2048L * MEBIBYTE
        const val FALLBACK_MAX_CACHED_BYTES: Long = 256L * MEBIBYTE
        const val MIN_OS_HEADROOM_BYTES: Long = 512L * MEBIBYTE
        const val MAX_OS_HEADROOM_BYTES: Long = 2048L * MEBIBYTE
        const val DEFAULT_STANDARD_IDLE_NANOS: Long = 60L * 1_000_000_000L
        const val DEFAULT_LARGE_IDLE_NANOS: Long = 15L * 1_000_000_000L
        const val DEFAULT_REFRESH_INTERVAL_NANOS: Long = 1_000_000_000L
        const val SWEEP_INTERVAL_MILLIS: Long = 5_000L

        fun fromSystemProperties(): SlabPoolPolicy {
            val explicitBytes = System.getProperty("totem.slab.pool.bytes")
                ?.toLongOrNull()
                ?.coerceAtLeast(0L)

            return SlabPoolPolicy(explicitMaxBytes = explicitBytes)
        }

    }

}
