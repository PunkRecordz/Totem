package org.punkrecordz.totem.io.memory

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout
import java.lang.invoke.MethodHandle
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal object NativeSlabPool {

    private val nativeLinker: Linker = Linker.nativeLinker()
    private val standardLibrary = nativeLinker.defaultLookup()

    private val mallocHandle: MethodHandle = nativeLinker.downcallHandle(
        standardLibrary.find("malloc").orElseThrow {
            IllegalStateException("Cannot find 'malloc' in native standard library")
        },
        FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.JAVA_LONG),
    )

    private val freeHandle: MethodHandle = nativeLinker.downcallHandle(
        standardLibrary.find("free").orElseThrow {
            IllegalStateException("Cannot find 'free' in native standard library")
        },
        FunctionDescriptor.ofVoid(ValueLayout.ADDRESS),
    )

    private class IdleReapHook(
        val hasCachedEntries: () -> Boolean,
        val trimIdleAndOverBudget: () -> Unit,
    )

    private val reaperScheduled: AtomicBoolean = AtomicBoolean(false)
    private val externalHooks: CopyOnWriteArrayList<IdleReapHook> = CopyOnWriteArrayList()

    private val reaperScheduler: ScheduledExecutorService by lazy {
        Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "totem-slab-reaper").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY
            }
        }
    }

    private val pool: DynamicSlabPool = DynamicSlabPool(
        policy = SlabPoolPolicy.fromSystemProperties(),
        allocateRaw = ::invokeMalloc,
        freeRaw = ::invokeFree,
        onSlabCached = ::scheduleReaperIfNeeded,
    )

    internal val cachedBytes: Long
        get() = pool.cachedBytes

    internal fun currentBudgetBytes(forceRefresh: Boolean = false): Long =
        pool.currentBudgetBytes(forceRefresh)

    internal fun trimIdleAndOverBudget() = pool.trimIdleAndOverBudget()

    internal fun registerIdleReapHook(
        hasCachedEntries: () -> Boolean,
        trimIdleAndOverBudget: () -> Unit,
    ) {
        externalHooks.add(IdleReapHook(hasCachedEntries, trimIdleAndOverBudget))
    }

    fun allocate(
        byteSize: Long,
        arena: Arena,
    ): MemorySegment = pool.allocate(byteSize, arena)

    internal fun scheduleReaperIfNeeded() {
        if (!hasAnyCachedEntries()) {
            return
        }

        if (reaperScheduled.compareAndSet(false, true)) {
            try {
                reaperScheduler.schedule(
                    { runReaperSweep() },
                    SlabPoolPolicy.SWEEP_INTERVAL_MILLIS,
                    TimeUnit.MILLISECONDS,
                )
            } catch (_: RejectedExecutionException) {
                reaperScheduled.set(false)
            }
        }
    }

    private fun hasAnyCachedEntries(): Boolean =
        pool.cachedBytes > 0L || externalHooks.any { hook -> hook.hasCachedEntries() }

    private fun runReaperSweep() {
        try {
            externalHooks.forEach { hook -> hook.trimIdleAndOverBudget() }
            pool.trimIdleAndOverBudget()
        } finally {
            reaperScheduled.set(false)
            if (hasAnyCachedEntries()) {
                scheduleReaperIfNeeded()
            }
        }
    }

    private fun invokeMalloc(byteSize: Long): MemorySegment {
        val allocated = mallocHandle.invokeExact(byteSize) as MemorySegment
        if (allocated == MemorySegment.NULL) {
            throw OutOfMemoryError("Native malloc failed to allocate $byteSize bytes")
        }

        return allocated
    }

    private fun invokeFree(segment: MemorySegment) {
        freeHandle.invokeExact(segment)
    }

}
