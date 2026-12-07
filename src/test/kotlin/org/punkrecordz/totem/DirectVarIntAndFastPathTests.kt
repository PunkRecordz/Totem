package org.punkrecordz.totem

import org.junit.jupiter.api.Test
import org.punkrecordz.totem.ffi.TotemCodecSys
import org.punkrecordz.totem.impl.native.NativeByteArrayTag
import org.punkrecordz.totem.impl.native.NativeShortView
import org.punkrecordz.totem.io.compression.CompressionType
import org.punkrecordz.totem.tag.ByteArrayTag
import org.punkrecordz.totem.tag.CompoundTag
import org.punkrecordz.totem.tag.Tags
import org.punkrecordz.totem.view.replaceVarIntInPlace
import org.punkrecordz.totem.view.toVarIntByteArray
import org.punkrecordz.totem.view.toVarIntShortArray
import org.punkrecordz.totem.view.translateVarInt
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.GZIPInputStream
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DirectVarIntAndFastPathTests {

    @Test
    fun testReplaceVarIntInPlacePreservesMultiByteContinuationsAndMatchesShortPipeline() {
        val pattern = shortArrayOf(0, 1, 127, 128, 256, 16_384, 0, 16_385, 0, 42)
        val totalElements = pattern.size * 8_000
        val sourceValues = ShortArray(totalElements) { index -> pattern[index % pattern.size] }

        Arena.ofConfined().use { arena ->
            val encodedInPlace = NativeShortView.of(sourceValues, arena).toVarIntByteArray(arena)
            val encodedReference = NativeShortView.of(sourceValues, arena).toVarIntByteArray(arena)

            assertFalse(encodedInPlace.replaceVarIntInPlace(128.toShort(), 1.toShort()))
            assertFalse(encodedInPlace.replaceVarIntInPlace(0.toShort(), 128.toShort()))
            assertFalse(encodedInPlace.replaceVarIntInPlace((-1).toShort(), 1.toShort()))

            assertTrue(encodedInPlace.replaceVarIntInPlace(0.toShort(), 1.toShort()))

            val referenceShorts = encodedReference.toVarIntShortArray(totalElements, arena)
            referenceShorts.replaceAll(0.toShort(), 1.toShort())
            val referenceBytes = referenceShorts.toVarIntByteArray(arena)

            assertEquals(referenceBytes.size, encodedInPlace.size)

            val inPlaceBytes = (encodedInPlace as NativeByteArrayTag).segment.asSlice(4L, encodedInPlace.size.toLong())
            val expectedBytes = (referenceBytes as NativeByteArrayTag).segment.asSlice(4L, referenceBytes.size.toLong())
            assertEquals(-1L, inPlaceBytes.mismatch(expectedBytes))
        }
    }

    @Test
    fun testTranslateVarIntMatchesShortViewTranslateAcrossParallelAndStaleLutShrink() {
        val elementCount = 200_003
        val initialValues = ShortArray(elementCount) { index ->
            when (index % 5) {
                0 -> 0.toShort()
                1 -> (index % 128).toShort()
                2 -> (128 + (index % 4_000)).toShort()
                3 -> (16_384 + (index % 20_000)).toShort()
                else -> 5.toShort()
            }
        }

        val largeTable = ShortArray(40_000) { index ->
            when (index) {
                0 -> 200.toShort()
                5 -> 40_000.toShort()
                128 -> 3.toShort()
                16_384 -> 7.toShort()
                else -> ((index * 7 + 1) and 0xFFFF).toShort()
            }
        }

        Arena.ofConfined().use { arena ->
            val encodedSource = NativeShortView.of(initialValues, arena).toVarIntByteArray(arena)
            val translatedDirect = encodedSource.translateVarInt(largeTable, arena)

            val referenceShorts = encodedSource.toVarIntShortArray(elementCount, arena)
            referenceShorts.translate(largeTable)
            val translatedReference = referenceShorts.toVarIntByteArray(arena)

            assertEquals(translatedReference.size, translatedDirect.size)
            assertEquals(
                -1L,
                (translatedDirect as NativeByteArrayTag).segment.mismatch((translatedReference as NativeByteArrayTag).segment),
            )

            // shrink lookup table on the same thread to ensure stale entries are zeroed
            val smallInput = NativeShortView.of(shortArrayOf(0, 1, 50, 250), arena).toVarIntByteArray(arena)
            val smallTable = ShortArray(10) { index -> (index + 1).toShort() }
            val translatedSmall = smallInput.translateVarInt(smallTable, arena).toVarIntShortArray(4, arena)

            assertEquals(1.toShort(), translatedSmall[0])
            assertEquals(2.toShort(), translatedSmall[1])
            assertEquals(0.toShort(), translatedSmall[2])
            assertEquals(0.toShort(), translatedSmall[3])
        }
    }

    @Test
    fun testDslMultiSliceGzipWriteAboveFourMibRoundTripsCleanly() {
        val largePayload = ByteArray(5 * 1024 * 1024) { index -> ((index * 17 + 3) and 0x7F).toByte() }

        McaTestFixture.withTempDirectory("totem_dsl_multislice_") { directory ->
            val outputPath = directory.resolve("large_dsl.dat")

            Totem.write(outputPath, rootName = "Root", compression = CompressionType.GZIP) {
                int("DataVersion", 4189)
                byteArray("Payload", largePayload)
                string("Note", "MultiSlice")
            }

            Arena.ofConfined().use { arena ->
                val (rootName, rootCompound) = Totem.load(outputPath, arena)
                assertEquals("Root", rootName)
                assertEquals(4189, rootCompound.getInt("DataVersion"))
                assertEquals("MultiSlice", rootCompound.getString("Note"))

                val loadedPayload = (rootCompound.getByteArray("Payload") as NativeByteArrayTag)
                assertEquals(largePayload.size, loadedPayload.size)
                assertEquals(
                    -1L,
                    MemorySegment.ofArray(largePayload).mismatch(
                        loadedPayload.segment.asSlice(4L, largePayload.size.toLong()),
                    ),
                )
            }
        }
    }

    @Test
    fun testSchematicInPlacePipelineMatchesStandardPipelineOnFixture() {
        val schematicPath = Path.of("src/test/resources/18578.schem")

        McaTestFixture.withTempDirectory("totem_inplace_schem_") { directory ->
            val standardOutput = directory.resolve("standard.schem")
            val inPlaceOutput = directory.resolve("inplace.schem")

            Arena.ofConfined().use { arena ->
                val (name, root) = Totem.load(schematicPath, arena)
                val schematic = if (root.containsKey("Width")) root else root.getCompound("Schematic")!!
                val volume = schematic.getShort("Width")!!.toInt() *
                    schematic.getShort("Height")!!.toInt() *
                    schematic.getShort("Length")!!.toInt()
                val dataTag = if (schematic.containsKey("BlockData")) {
                    schematic.getByteArray("BlockData")!!
                } else {
                    schematic.getCompound("Blocks")!!.getByteArray("Data")!!
                }

                val blocks = dataTag.toVarIntShortArray(volume, arena)
                blocks.replaceAll(0.toShort(), 1.toShort())
                val modifiedData = blocks.toVarIntByteArray(arena)
                val rebuiltRoot = rebuildSchematic(root, schematic, modifiedData)

                Totem.save(name, rebuiltRoot, standardOutput, CompressionType.GZIP)
            }

            Arena.ofConfined().use { arena ->
                val (name, root) = Totem.load(schematicPath, arena)
                val schematic = if (root.containsKey("Width")) root else root.getCompound("Schematic")!!
                val dataTag = if (schematic.containsKey("BlockData")) {
                    schematic.getByteArray("BlockData")!!
                } else {
                    schematic.getCompound("Blocks")!!.getByteArray("Data")!!
                }

                assertTrue(dataTag.replaceVarIntInPlace(0.toShort(), 1.toShort()))
                Totem.save(name, root, inPlaceOutput, CompressionType.GZIP)
            }

            Arena.ofConfined().use { arena ->
                val (standardName, standardRoot) = Totem.load(standardOutput, arena)
                val (inPlaceName, inPlaceRoot) = Totem.load(inPlaceOutput, arena)
                assertEquals(standardName, inPlaceName)

                val standardData = extractBlockData(standardRoot) as NativeByteArrayTag
                val inPlaceData = extractBlockData(inPlaceRoot) as NativeByteArrayTag
                assertEquals(standardData.size, inPlaceData.size)
                assertEquals(-1L, standardData.segment.mismatch(inPlaceData.segment))
                assertContentEquals(
                    standardData.segment.asSlice(4L, 64L).toArray(ValueLayout.JAVA_BYTE),
                    inPlaceData.segment.asSlice(4L, 64L).toArray(ValueLayout.JAVA_BYTE),
                )
            }

            // verify standard JDK GZIPInputStream decodes fast_gzip output and output size remains compact
            val compressedSize = Files.size(inPlaceOutput)
            assertTrue(
                compressedSize < 2_500_000L,
                "Expected compact fast_gzip output (< 2.5 MB), got $compressedSize bytes",
            )
            val jdkRestoredBytes = GZIPInputStream(Files.newInputStream(inPlaceOutput)).use { stream ->
                stream.readAllBytes()
            }
            Arena.ofConfined().use { arena ->
                val (_, totemRestored) = Totem.load(inPlaceOutput, arena)
                val expectedData = extractBlockData(totemRestored) as NativeByteArrayTag
                val (_, jdkParsed) = Totem.load(jdkRestoredBytes, arena, CompressionType.NONE)
                val jdkData = extractBlockData(jdkParsed) as NativeByteArrayTag
                assertEquals(-1L, expectedData.segment.mismatch(jdkData.segment))
            }
        }
    }

    @Test
    fun testFastGzipJdkCompatibilityAndBoundedNativeParallelism() {
        val maxGentleWorkers = maxOf(2, Runtime.getRuntime().availableProcessors() / 2)
        if (System.getenv("TOTEM_THREADS") == null && System.getenv("RAYON_NUM_THREADS") == null) {
            assertTrue(
                TotemCodecSys.nativeParallelism in 1..maxGentleWorkers,
                "Expected bounded native parallelism in 1..$maxGentleWorkers, got ${TotemCodecSys.nativeParallelism}",
            )
        }

        val payload = ByteArray(1_200_000) { index ->
            when {
                index % 1000 < 700 -> 0.toByte()
                else -> ((index * 13) and 0x7F).toByte()
            }
        }

        Arena.ofConfined().use { arena ->
            val compressed = CompressionType.GZIP.compress(MemorySegment.ofArray(payload), arena)
            val compressedBytes = compressed.toArray(ValueLayout.JAVA_BYTE)
            val jdkDecompressed = GZIPInputStream(compressedBytes.inputStream()).use { stream ->
                stream.readAllBytes()
            }
            assertContentEquals(payload, jdkDecompressed)

            val totemDecompressed = CompressionType.GZIP.decompress(compressed, arena)
            assertEquals(-1L, MemorySegment.ofArray(payload).mismatch(totemDecompressed))
        }
    }

    private fun extractBlockData(root: CompoundTag): ByteArrayTag {
        val schematic = if (root.containsKey("Width")) root else root.getCompound("Schematic")!!
        return if (schematic.containsKey("BlockData")) {
            schematic.getByteArray("BlockData")!!
        } else {
            schematic.getCompound("Blocks")!!.getByteArray("Data")!!
        }
    }

    private fun rebuildSchematic(
        root: CompoundTag,
        schematic: CompoundTag,
        modifiedData: ByteArrayTag,
    ): CompoundTag {
        if (root.containsKey("Width")) {
            return Tags.compound().apply {
                for ((key, value) in root) {
                    put(key, if (key == "BlockData") modifiedData else value)
                }
            }
        }

        val blocksCompound = schematic.getCompound("Blocks")!!
        val newBlocksCompound = Tags.compound().apply {
            for ((key, value) in blocksCompound) {
                put(key, if (key == "Data") modifiedData else value)
            }
        }
        val newSchematic = Tags.compound().apply {
            for ((key, value) in schematic) {
                put(key, if (key == "Blocks") newBlocksCompound else value)
            }
        }

        return Tags.compound().apply {
            for ((key, value) in root) {
                put(key, if (key == "Schematic") newSchematic else value)
            }
        }
    }

}
