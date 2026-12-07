package org.punkrecordz.totem.ffi

import java.lang.foreign.MemorySegment

internal object TotemAnvilCodecSys {

    private const val CRITICAL_DEFLATE_INPUT_LIMIT_BYTES: Long = 256L * 1024L
    private const val MAX_CRITICAL_DEFLATE_LEVEL: Int = 4

    fun frameBound(rawLength: Long): Long = TotemCodecBindings.frameBound.invokeExact(rawLength) as Long

    fun frameChunk(
        level: Int,
        source: MemorySegment,
        destination: MemorySegment,
    ): Long {
        TotemCodecSys.requireLevel(level)
        TotemCodecSys.requireNative(source, "frame source")
        TotemCodecSys.requireNative(destination, "frame destination")

        val handle = when {
            level <= MAX_CRITICAL_DEFLATE_LEVEL && source.byteSize() <= CRITICAL_DEFLATE_INPUT_LIMIT_BYTES ->
                TotemCodecBindings.frameChunkCritical
            else -> TotemCodecBindings.frameChunkStandard
        }

        return handle.invokeExact(
            level,
            source,
            source.byteSize(),
            destination,
            destination.byteSize(),
        ) as Long
    }

    fun frameChunks(
        level: Int,
        sourceDescriptors: MemorySegment,
        chunkCount: Int,
        destination: MemorySegment,
        sectorCountsOut: MemorySegment,
        parallel: Boolean,
    ): Long {
        TotemCodecSys.requireLevel(level)

        return TotemCodecBindings.frameChunks.invokeExact(
            level,
            sourceDescriptors,
            chunkCount,
            destination,
            destination.byteSize(),
            sectorCountsOut,
            if (parallel) 1 else 0,
        ) as Long
    }

    fun inflateChunks(
        region: MemorySegment,
        firstChunk: Int,
        chunkCount: Int,
        destination: MemorySegment,
        entriesOut: MemorySegment,
        parallel: Boolean,
    ): Long = TotemCodecBindings.inflateChunks.invokeExact(
        region,
        region.byteSize(),
        firstChunk,
        chunkCount,
        destination,
        destination.byteSize(),
        entriesOut,
        if (parallel) 1 else 0,
    ) as Long

}
