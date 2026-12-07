package org.punkrecordz.totem.anvil

import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

internal object AnvilRegionOpener {

    private const val SEQUENTIAL_WRITE_BUFFER_BYTES: Long = 16L * 1024L * 1024L

    fun open(
        file: File,
        writeMode: Boolean,
        truncateExisting: Boolean,
        sectorTable: AnvilSectorTable,
    ): AnvilRegionState {
        if (writeMode) {
            file.parentFile?.mkdirs()
        }

        var openedChannel: FileChannel? = null
        var acquiredBuffer: PooledRegionBuffer? = null

        try {
            if (!writeMode) {
                return FileChannel.open(file.toPath(), StandardOpenOption.READ).use { readChannel ->
                    val actualFileSize = readChannel.size()
                    if (actualFileSize >= AnvilSectorTable.HEADER_SIZE.toLong()) {
                        val buffer = AnvilRegionBufferPool.acquire(actualFileSize)
                        acquiredBuffer = buffer
                        val bytesRead = buffer.readFromChannel(readChannel, actualFileSize)
                        sectorTable.loadFromSegment(
                            segment = buffer.segment.asSlice(0L, bytesRead),
                            loadForWrite = false,
                        )
                        AnvilRegionState.ReadOnlyLoaded(pooledBuffer = buffer, actualFileSize = bytesRead)
                    } else {
                        AnvilRegionState.ReadOnlyLoaded(pooledBuffer = null, actualFileSize = actualFileSize)
                    }
                }
            }

            val fileExists = file.exists()
            val existingLength = if (fileExists) file.length() else 0L
            val useSequentialMode = truncateExisting || !fileExists || existingLength < AnvilSectorTable.HEADER_SIZE

            if (useSequentialMode) {
                openedChannel = FileChannel.open(
                    file.toPath(),
                    StandardOpenOption.CREATE,
                    StandardOpenOption.READ,
                    StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                )
                acquiredBuffer = AnvilRegionBufferPool.acquire(SEQUENTIAL_WRITE_BUFFER_BYTES)
                return AnvilRegionState.SequentialBufferedWrite(
                    fileChannel = openedChannel,
                    pooledBuffer = acquiredBuffer,
                )
            }

            openedChannel = FileChannel.open(
                file.toPath(),
                StandardOpenOption.CREATE,
                StandardOpenOption.READ,
                StandardOpenOption.WRITE,
            )
            val initialSize = openedChannel.size()
            AnvilChunkEncodeScratch.get().readHeaderFromChannel(openedChannel, sectorTable)

            return AnvilRegionState.InPlaceWrite(
                fileChannel = openedChannel,
                actualFileSize = initialSize,
            )
        } catch (exception: Throwable) {
            runCatching { openedChannel?.close() }.onFailure { suppressed -> exception.addSuppressed(suppressed) }
            acquiredBuffer?.let { buffer -> AnvilRegionBufferPool.release(buffer) }
            throw exception
        }
    }

}
