package org.punkrecordz.totem.anvil

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

internal class RegionBufferSizeClass(
    val capacityBytes: Long,
    private val maxRetained: Int,
) {

    private val availableBuffers: ConcurrentLinkedQueue<PooledRegionBuffer> = ConcurrentLinkedQueue()
    private val availableCount: AtomicInteger = AtomicInteger(0)

    val retainedCount: Int
        get() = availableCount.get()

    fun poll(): PooledRegionBuffer? {
        val recycledBuffer = availableBuffers.poll() ?: return null
        availableCount.decrementAndGet()

        return recycledBuffer
    }

    fun offer(buffer: PooledRegionBuffer): Boolean {
        while (true) {
            val currentCount = availableCount.get()
            if (currentCount >= maxRetained) {
                return false
            }

            if (availableCount.compareAndSet(currentCount, currentCount + 1)) {
                availableBuffers.offer(buffer)
                return true
            }
        }
    }

    fun trimIdle(cutoffNanos: Long): Int {
        var evictedCount = 0

        while (true) {
            val head = availableBuffers.peek() ?: break
            if (head.lastReleasedNanos > cutoffNanos) {
                break
            }

            val polled = poll() ?: break
            if (polled.lastReleasedNanos <= cutoffNanos) {
                polled.closeOwnedArena()
                evictedCount += 1
            } else {
                if (!offer(polled)) {
                    polled.closeOwnedArena()
                    evictedCount += 1
                }
                break
            }
        }

        return evictedCount
    }

    fun trimOne(): Boolean {
        val polled = poll() ?: return false
        polled.closeOwnedArena()

        return true
    }

    fun drain() {
        while (true) {
            val polled = poll() ?: break
            polled.closeOwnedArena()
        }
    }

}
