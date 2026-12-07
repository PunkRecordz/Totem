package org.punkrecordz.totem.ffi

import java.lang.foreign.MemorySegment

object TotemBitPackSys {

    fun unpackLongsToShorts(
        sourceLongs: MemorySegment,
        longsCount: Long,
        destinationShorts: MemorySegment,
        elementCount: Long,
        bitsPerEntry: Int,
        precise: Boolean,
        bigEndianSource: Boolean,
    ): Long = TotemBitPackBindings.unpackLongsToShorts.invokeExact(
        sourceLongs,
        longsCount,
        destinationShorts,
        elementCount,
        bitsPerEntry,
        precise,
        bigEndianSource,
    ) as Long

    fun packShortsToLongs(
        sourceShorts: MemorySegment,
        elementCount: Long,
        destinationLongs: MemorySegment,
        longsCount: Long,
        bitsPerEntry: Int,
        precise: Boolean,
        bigEndianDestination: Boolean,
    ): Long = TotemBitPackBindings.packShortsToLongs.invokeExact(
        sourceShorts,
        elementCount,
        destinationLongs,
        longsCount,
        bitsPerEntry,
        precise,
        bigEndianDestination,
    ) as Long

    fun unpackLongsToLongs(
        sourceLongs: MemorySegment,
        longsCount: Long,
        destinationLongs: MemorySegment,
        elementCount: Long,
        bitsPerEntry: Int,
        precise: Boolean,
        bigEndianSource: Boolean,
    ): Long = TotemBitPackBindings.unpackLongsToLongs.invokeExact(
        sourceLongs,
        longsCount,
        destinationLongs,
        elementCount,
        bitsPerEntry,
        precise,
        bigEndianSource,
    ) as Long

    fun packLongsToLongs(
        sourceLongs: MemorySegment,
        elementCount: Long,
        destinationLongs: MemorySegment,
        longsCount: Long,
        bitsPerEntry: Int,
        precise: Boolean,
        bigEndianDestination: Boolean,
    ): Long = TotemBitPackBindings.packLongsToLongs.invokeExact(
        sourceLongs,
        elementCount,
        destinationLongs,
        longsCount,
        bitsPerEntry,
        precise,
        bigEndianDestination,
    ) as Long

}
