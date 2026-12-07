package org.punkrecordz.totem.io.memory

// identity-based class prevents removeLastOccurrence from matching a recycled address
internal class PooledSlab(
    val address: Long,
    val releasedAtNanos: Long,
)
