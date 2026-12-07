package org.punkrecordz.totem

import org.junit.jupiter.api.Test
import org.punkrecordz.totem.io.memory.DynamicSlabPool
import org.punkrecordz.totem.io.memory.NativeSlabPool
import org.punkrecordz.totem.io.memory.SlabPoolPolicy
import org.punkrecordz.totem.io.memory.SystemMemoryProbe
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DynamicSlabPoolTests {

    private class FakeMemoryProbe(
        var totalBytes: Long,
        var freeBytes: Long,
    ) : SystemMemoryProbe {

        override fun totalMemoryBytes(): Long = totalBytes

        override fun freeMemoryBytes(): Long = freeBytes

    }

    @Test
    fun testDynamicBudgetScalesWithFreeAndTotalMemoryAndHonorsReserve() {
        val clock = AtomicLong(0L)

        // 24 GiB laptop with 12 GiB free -> capped at 2048 MiB dynamic ceiling
        val probe24G = FakeMemoryProbe(totalBytes = 24L * GIBIBYTE, freeBytes = 12L * GIBIBYTE)
        val policy24G = SlabPoolPolicy(
            explicitMaxBytes = null,
            memoryProbe = probe24G,
            nanoTimeProvider = clock::get,
        )
        assertEquals(2048L * MEBIBYTE, policy24G.currentBudgetBytes(0L, forceRefresh = true))

        // simulating 1 GiB cached inside our pool keeping (free + cached) constant avoids budget oscillation
        probe24G.freeBytes = 11L * GIBIBYTE
        assertEquals(2048L * MEBIBYTE, policy24G.currentBudgetBytes(1L * GIBIBYTE, forceRefresh = true))

        // under memory pressure (2560 MiB free with capped 2048 MiB reserve) budget allows 256 MiB
        probe24G.freeBytes = 2_560L * MEBIBYTE
        assertEquals(256L * MEBIBYTE, policy24G.currentBudgetBytes(0L, forceRefresh = true))

        // 32 GiB host with 6 GiB free retains a healthy pool budget thanks to the 2 GiB headroom cap
        val policy32G = SlabPoolPolicy(
            explicitMaxBytes = null,
            memoryProbe = FakeMemoryProbe(32L * GIBIBYTE, 6L * GIBIBYTE),
            nanoTimeProvider = clock::get,
        )
        assertTrue(policy32G.currentBudgetBytes(0L, forceRefresh = true) >= 1024L * MEBIBYTE)

        // severe pressure (1 GiB free < reserve) -> zero cache budget
        probe24G.freeBytes = 1L * GIBIBYTE
        assertEquals(0L, policy24G.currentBudgetBytes(0L, forceRefresh = true))

        // 8 GiB machine with 5 GiB free -> allows 1024 MiB slab caching
        val policy8G = SlabPoolPolicy(
            explicitMaxBytes = null,
            memoryProbe = FakeMemoryProbe(8L * GIBIBYTE, 5L * GIBIBYTE),
            nanoTimeProvider = clock::get,
        )
        assertTrue(policy8G.currentBudgetBytes(0L, forceRefresh = true) >= 1024L * MEBIBYTE)

        // 4 GiB container with 2.5 GiB free -> allows 512 MiB slab caching
        val policy4G = SlabPoolPolicy(
            explicitMaxBytes = null,
            memoryProbe = FakeMemoryProbe(4L * GIBIBYTE, (5L * GIBIBYTE) / 2L),
            nanoTimeProvider = clock::get,
        )
        assertTrue(policy4G.currentBudgetBytes(0L, forceRefresh = true) >= 512L * MEBIBYTE)

        // unsupported probe falls back safely to 256 MiB
        val fallbackPolicy = SlabPoolPolicy(
            explicitMaxBytes = null,
            memoryProbe = FakeMemoryProbe(-1L, -1L),
            nanoTimeProvider = clock::get,
        )
        assertEquals(256L * MEBIBYTE, fallbackPolicy.currentBudgetBytes(0L, forceRefresh = true))

        // explicit override always wins (including 0 to disable and 4 GiB above dynamic cap)
        assertEquals(0L, SlabPoolPolicy(0L, probe24G, clock::get).currentBudgetBytes(0L, forceRefresh = true))
        assertEquals(4L * GIBIBYTE, SlabPoolPolicy(4L * GIBIBYTE, probe24G, clock::get).currentBudgetBytes(0L, forceRefresh = true))
    }

    @Test
    fun testTwoTierIdleTtlEvictsLargeSlabsBeforeStandardSlabs() {
        val clock = AtomicLong(1_000_000_000L)
        val probe = FakeMemoryProbe(totalBytes = 24L * GIBIBYTE, freeBytes = 12L * GIBIBYTE)
        val policy = SlabPoolPolicy(
            explicitMaxBytes = null,
            memoryProbe = probe,
            nanoTimeProvider = clock::get,
            refreshIntervalNanos = 0L,
        )

        val freedSizes = mutableListOf<Long>()
        val allocatedSizes = mutableMapOf<Long, Long>()
        val nextAddress = AtomicLong(0x10_0000L)

        val pool = DynamicSlabPool(
            policy = policy,
            allocateRaw = { size ->
                val address = nextAddress.getAndAdd(4096L)
                allocatedSizes[address] = size
                MemorySegment.ofAddress(address)
            },
            freeRaw = { segment ->
                val freedSize = allocatedSizes.remove(segment.address())
                    ?: throw AssertionError("Unexpected or duplicate free for address=${segment.address()}")
                freedSizes.add(freedSize)
            },
            nanoTimeProvider = clock::get,
        )

        Arena.ofConfined().use { arena ->
            pool.allocate(2L * MEBIBYTE, arena)
            pool.allocate(512L * MEBIBYTE, arena)
        }

        assertEquals((2L + 512L) * MEBIBYTE, pool.cachedBytes)

        // advance 16 seconds: 512 MiB large slab (15 s TTL) expires while 2 MiB slab (60 s TTL) remains
        clock.addAndGet(16L * NANOS_PER_SECOND)
        pool.trimIdleAndOverBudget()

        assertEquals(listOf(512L * MEBIBYTE), freedSizes)
        assertEquals(2L * MEBIBYTE, pool.cachedBytes)

        // advance another 45 seconds (total 61 s): 2 MiB standard slab expires too
        clock.addAndGet(45L * NANOS_PER_SECOND)
        pool.trimIdleAndOverBudget()

        assertEquals(listOf(512L * MEBIBYTE, 2L * MEBIBYTE), freedSizes)
        assertEquals(0L, pool.cachedBytes)
    }

    @Test
    fun testLruEvictionOnReleaseAndMemoryPressure() {
        val clock = AtomicLong(1_000_000_000L)
        val probe = FakeMemoryProbe(totalBytes = 24L * GIBIBYTE, freeBytes = 12L * GIBIBYTE)
        val policy = SlabPoolPolicy(
            explicitMaxBytes = null,
            memoryProbe = probe,
            nanoTimeProvider = clock::get,
            refreshIntervalNanos = 0L,
        )

        val nextAddress = AtomicLong(0x20_0000L)
        val liveAllocations = mutableMapOf<Long, Long>()
        val freedAddresses = mutableListOf<Long>()

        val pool = DynamicSlabPool(
            policy = policy,
            allocateRaw = { size ->
                val address = nextAddress.getAndAdd(4096L)
                liveAllocations[address] = size
                MemorySegment.ofAddress(address)
            },
            freeRaw = { segment ->
                val removed = liveAllocations.remove(segment.address())
                    ?: throw AssertionError("Double free detected for address=${segment.address()}")
                freedAddresses.add(segment.address())
                assertTrue(removed > 0L)
            },
            nanoTimeProvider = clock::get,
        )

        // cache 256 MiB then 768 MiB + 768 MiB = 1792 MiB at earlier timestamps
        Arena.ofConfined().use { arena ->
            pool.allocate(256L * MEBIBYTE, arena)
            clock.addAndGet(1_000_000L)
            pool.allocate(768L * MEBIBYTE, arena)
            clock.addAndGet(1_000_000L)
            pool.allocate(768L * MEBIBYTE, arena)
        }
        assertEquals(1792L * MEBIBYTE, pool.cachedBytes)

        // allocate and release a 512 MiB slab -> requires evicting oldest slabs to fit 2048 MiB budget
        clock.addAndGet(1_000_000L)
        Arena.ofConfined().use { arena ->
            pool.allocate(512L * MEBIBYTE, arena)
        }

        val oldestCached = 1280L * MEBIBYTE
        assertTrue(pool.cachedBytes in 512L * MEBIBYTE..2048L * MEBIBYTE)
        assertTrue(freedAddresses.isNotEmpty(), "Expected LRU eviction of older slabs when releasing 512 MiB slab")
        assertTrue(pool.cachedBytes <= 2048L * MEBIBYTE && pool.cachedBytes >= oldestCached)

        // simulate host memory dropping to tight headroom (reserve 2048 MiB, free + cached = 2600 MiB -> budget 276 MiB)
        probe.freeBytes = 2_600L * MEBIBYTE - pool.cachedBytes
        pool.trimIdleAndOverBudget()

        assertTrue(pool.cachedBytes <= 350L * MEBIBYTE, "Expected pool to shrink under OS memory pressure, was ${pool.cachedBytes}")
    }

    @Test
    fun testLeasedSlabsCountTowardEffectiveAvailableMemory() {
        val clock = AtomicLong(1_000_000_000L)
        val probe = FakeMemoryProbe(totalBytes = 24L * GIBIBYTE, freeBytes = 2_560L * MEBIBYTE)
        val policy = SlabPoolPolicy(
            explicitMaxBytes = null,
            memoryProbe = probe,
            nanoTimeProvider = clock::get,
            refreshIntervalNanos = 0L,
        )

        val nextAddress = AtomicLong(0x30_0000L)
        val allocatedSizes = mutableMapOf<Long, Long>()
        val pool = DynamicSlabPool(
            policy = policy,
            allocateRaw = { size ->
                val address = nextAddress.getAndAdd(4096L)
                allocatedSizes[address] = size
                MemorySegment.ofAddress(address)
            },
            freeRaw = { segment -> allocatedSizes.remove(segment.address()) },
            nanoTimeProvider = clock::get,
        )

        Arena.ofConfined().use { arena ->
            pool.allocate(128L * MEBIBYTE, arena)
            // OS free memory drops by the actively leased 128 MiB slab; pool must still see 256 MiB budget
            probe.freeBytes = (2_560L - 128L) * MEBIBYTE
            assertEquals(256L * MEBIBYTE, pool.currentBudgetBytes(forceRefresh = true))
        }

        assertEquals(128L * MEBIBYTE, pool.cachedBytes)
    }

    @Test
    fun testNativeSlabPoolEndToEndReadWriteAndReuse() {
        val sliceBytes = 2L * MEBIBYTE

        Arena.ofConfined().use { arena ->
            val segment = NativeSlabPool.allocate(sliceBytes, arena)
            segment.set(ValueLayout.JAVA_LONG_UNALIGNED, 0L, 0x1122334455667788L)
            segment.set(ValueLayout.JAVA_LONG_UNALIGNED, sliceBytes - 8L, 0x7766554433221100L)
            assertEquals(0x1122334455667788L, segment.get(ValueLayout.JAVA_LONG_UNALIGNED, 0L))
            assertEquals(0x7766554433221100L, segment.get(ValueLayout.JAVA_LONG_UNALIGNED, sliceBytes - 8L))
        }

        if (NativeSlabPool.currentBudgetBytes(forceRefresh = true) >= sliceBytes) {
            Arena.ofConfined().use { arena ->
                val reused = NativeSlabPool.allocate(sliceBytes, arena)
                reused.set(ValueLayout.JAVA_INT_UNALIGNED, 1024L, 42)
                assertEquals(42, reused.get(ValueLayout.JAVA_INT_UNALIGNED, 1024L))
            }
        }
    }

    companion object {

        private const val MEBIBYTE: Long = 1024L * 1024L
        private const val GIBIBYTE: Long = 1024L * 1024L * 1024L
        private const val NANOS_PER_SECOND: Long = 1_000_000_000L

    }

}
