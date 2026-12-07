package org.punkrecordz.totem.ffi

import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.ValueLayout
import java.lang.invoke.MethodHandle

internal object TotemBitPackBindings {

    private val bitPackDescriptor: FunctionDescriptor = FunctionDescriptor.of(
        ValueLayout.JAVA_LONG,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_LONG,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_LONG,
        ValueLayout.JAVA_INT,
        ValueLayout.JAVA_BOOLEAN,
        ValueLayout.JAVA_BOOLEAN,
    )

    val unpackLongsToShorts: MethodHandle = NativeDowncalls.bindCriticalHeap(
        "unpack_longs_to_shorts",
        bitPackDescriptor,
    )

    val packShortsToLongs: MethodHandle = NativeDowncalls.bindCriticalHeap(
        "pack_shorts_to_longs",
        bitPackDescriptor,
    )

    val unpackLongsToLongs: MethodHandle = NativeDowncalls.bindCriticalHeap(
        "unpack_longs_to_longs",
        bitPackDescriptor,
    )

    val packLongsToLongs: MethodHandle = NativeDowncalls.bindCriticalHeap(
        "pack_longs_to_longs",
        bitPackDescriptor,
    )

}
