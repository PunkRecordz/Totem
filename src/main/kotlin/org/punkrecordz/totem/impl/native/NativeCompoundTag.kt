package org.punkrecordz.totem.impl.native

import org.punkrecordz.totem.codec.ProtocolRegistry
import org.punkrecordz.totem.impl.heap.HeapCompoundTag
import org.punkrecordz.totem.io.MemoryLayouts
import org.punkrecordz.totem.tag.CompoundTag
import org.punkrecordz.totem.tag.TagType
import org.punkrecordz.totem.tag.contract.Tag
import org.punkrecordz.totem.view.NativeView
import java.lang.foreign.MemorySegment
import java.util.AbstractMap

@JvmInline
value class NativeCompoundTag(
    override val segment: MemorySegment,
) : CompoundTag, NativeView {

    override val size: Int
        get() {
            var count = 0
            NativeCompoundLookup.forEachRawEntry(segment) { _, _, _, _ ->
                count++
            }
            return count
        }

    override fun isEmpty(): Boolean {
        if (segment.byteSize() < MemoryLayouts.BYTE.byteSize()) {
            return true
        }

        return segment.get(MemoryLayouts.BYTE, 0L).toInt() == TagType.END.id
    }

    override fun containsKey(key: String): Boolean =
        NativeCompoundLookup.findEntryPacked(segment, key) >= 0L

    override fun containsValue(value: Tag): Boolean {
        NativeCompoundLookup.forEachRawEntry(segment) { _, _, typeId, valueOffset ->
            val protocol = ProtocolRegistry.getOrThrow(typeId)
            if (protocol.read(segment, valueOffset) == value) {
                return true
            }
        }

        return false
    }

    override fun get(key: String): Tag? {
        val packed = NativeCompoundLookup.findEntryPacked(segment, key)
        if (packed < 0L) return null

        val typeId = (packed ushr 48).toInt()
        val valueOffset = packed and 0x0000FFFFFFFFFFFFL
        val protocol = ProtocolRegistry.getOrThrow(typeId)

        return try {
            protocol.read(segment, valueOffset)
        } catch (_: IndexOutOfBoundsException) {
            null
        }
    }

    override val entries: MutableSet<MutableMap.MutableEntry<String, Tag>>
        get() = mutableSetOf<MutableMap.MutableEntry<String, Tag>>().apply {
            forEachEntry { entry ->
                val tag = ProtocolRegistry.getOrThrow(entry.typeId).read(segment, entry.valueOffset)
                add(AbstractMap.SimpleEntry(entry.name, tag))
            }
        }

    override val keys: MutableSet<String>
        get() = mutableSetOf<String>().apply {
            forEachEntry { entry -> add(entry.name) }
        }

    override val values: MutableCollection<Tag>
        get() = mutableListOf<Tag>().apply {
            NativeCompoundLookup.forEachRawEntry(segment) { _, _, typeId, valueOffset ->
                add(ProtocolRegistry.getOrThrow(typeId).read(segment, valueOffset))
            }
        }

    override fun clear(): Nothing = immutableMutationError()

    override fun put(key: String, value: Tag): Tag = immutableMutationError()

    override fun putAll(from: Map<out String, Tag>): Nothing = immutableMutationError()

    override fun remove(key: String): Tag = immutableMutationError()

    override fun pin(): CompoundTag {
        val map = mutableMapOf<String, Tag>()
        forEachEntry { entry ->
            val protocol = ProtocolRegistry.getOrThrow(entry.typeId)
            map[entry.name] = protocol.read(segment, entry.valueOffset).pin()
        }
        return HeapCompoundTag(map)
    }

    override fun copy(): CompoundTag = pin()

    private inline fun forEachEntry(block: (EntryInfo) -> Unit) {
        NativeCompoundLookup.forEachRawEntry(segment) { nameOffset, _, typeId, valueOffset ->
            val name = MemoryLayouts.readString(segment, nameOffset)
            block(EntryInfo(name, typeId, valueOffset))
        }
    }

    private fun immutableMutationError(): Nothing =
        throw UnsupportedOperationException("NativeCompoundTag is an immutable view over a MemorySegment and cannot be modified.")

    private data class EntryInfo(
        val name: String,
        val typeId: Int,
        val valueOffset: Long,
    )

}
