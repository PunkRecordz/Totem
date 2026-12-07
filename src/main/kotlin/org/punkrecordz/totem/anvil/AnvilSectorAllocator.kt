package org.punkrecordz.totem.anvil

import java.util.BitSet

internal class AnvilSectorAllocator {

    private val usedSectors: BitSet = BitSet().also { initialSectors ->
        initialSectors.set(0, AnvilSectorTable.HEADER_SECTORS)
    }

    private var firstFreeSectorHint: Int = AnvilSectorTable.HEADER_SECTORS

    fun recalculate(offsets: IntArray) {
        usedSectors.clear()
        usedSectors.set(0, AnvilSectorTable.HEADER_SECTORS)

        for (entry in offsets) {
            if (entry != 0) {
                val startSector = entry ushr 8
                val sectorCount = entry and 0xFF
                if (startSector >= AnvilSectorTable.HEADER_SECTORS && sectorCount > 0) {
                    usedSectors.set(startSector, startSector + sectorCount)
                }
            }
        }

        firstFreeSectorHint = usedSectors.nextClearBit(AnvilSectorTable.HEADER_SECTORS)
    }

    fun releasePrevious(previousEntry: Int) {
        if (previousEntry == 0) {
            return
        }

        val previousOffset = previousEntry ushr 8
        val previousCount = previousEntry and 0xFF
        if (previousOffset >= AnvilSectorTable.HEADER_SECTORS && previousCount > 0) {
            usedSectors.clear(previousOffset, previousOffset + previousCount)
            if (previousOffset < firstFreeSectorHint) {
                firstFreeSectorHint = previousOffset
            }
        }
    }

    fun allocate(requiredSectors: Int): Int {
        val newSectorOffset = findFreeSectors(requiredSectors)
        usedSectors.set(newSectorOffset, newSectorOffset + requiredSectors)

        if (newSectorOffset == firstFreeSectorHint) {
            firstFreeSectorHint = usedSectors.nextClearBit(newSectorOffset + requiredSectors)
        }

        return newSectorOffset
    }

    private fun findFreeSectors(required: Int): Int {
        var startCheck = maxOf(AnvilSectorTable.HEADER_SECTORS, firstFreeSectorHint)
        var recordedFirstFree = false

        while (true) {
            val nextClear = usedSectors.nextClearBit(startCheck)
            if (!recordedFirstFree) {
                firstFreeSectorHint = nextClear
                recordedFirstFree = true
            }

            val nextSet = usedSectors.nextSetBit(nextClear)
            if (nextSet == -1 || nextSet - nextClear >= required) {
                return nextClear
            }

            startCheck = nextSet
        }
    }

}
