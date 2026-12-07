package org.punkrecordz.totem.ffi

import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.ValueLayout
import java.lang.invoke.MethodHandle

internal object TotemSysBindings {

    val decodeVarIntShorts: MethodHandle = NativeDowncalls.bindCritical(
        "decode_varint_shorts",
        FunctionDescriptor.of(
            ValueLayout.JAVA_LONG,
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_LONG,
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_INT,
        ),
    )

    val encodeShortsVarInt: MethodHandle = NativeDowncalls.bindCritical(
        "encode_shorts_varint",
        FunctionDescriptor.of(
            ValueLayout.JAVA_LONG,
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_LONG,
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_LONG,
        ),
    )

    val varIntEncodedSize: MethodHandle = NativeDowncalls.bindCritical(
        "varint_encoded_size",
        FunctionDescriptor.of(
            ValueLayout.JAVA_LONG,
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_LONG,
        ),
    )

    val replaceShorts: MethodHandle = NativeDowncalls.bindCritical(
        "replace_shorts",
        FunctionDescriptor.ofVoid(
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_LONG,
            ValueLayout.JAVA_SHORT,
            ValueLayout.JAVA_SHORT,
        ),
    )

    val fillShorts: MethodHandle = NativeDowncalls.bindCritical(
        "fill_shorts",
        FunctionDescriptor.ofVoid(
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_LONG,
            ValueLayout.JAVA_SHORT,
        ),
    )

    val translateShortsLut: MethodHandle = NativeDowncalls.bindCritical(
        "translate_shorts_lut",
        FunctionDescriptor.ofVoid(
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_LONG,
            ValueLayout.ADDRESS,
        ),
    )

    val scanGzipMembers: MethodHandle = NativeDowncalls.bindCritical(
        "scan_gzip_members",
        FunctionDescriptor.of(
            ValueLayout.JAVA_INT,
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_LONG,
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_INT,
        ),
    )

    val countMatchingShorts: MethodHandle = NativeDowncalls.bindCritical(
        "count_matching_shorts",
        FunctionDescriptor.of(
            ValueLayout.JAVA_LONG,
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_LONG,
            ValueLayout.ADDRESS,
        ),
    )

    val scanMatchingShorts: MethodHandle = NativeDowncalls.bindCritical(
        "scan_matching_shorts",
        FunctionDescriptor.of(
            ValueLayout.JAVA_LONG,
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_LONG,
            ValueLayout.JAVA_LONG,
            ValueLayout.ADDRESS,
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_LONG,
        ),
    )

    val calculateCompoundSize: MethodHandle = NativeDowncalls.bindCritical(
        "calculate_compound_size",
        FunctionDescriptor.of(
            ValueLayout.JAVA_LONG,
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_LONG,
        ),
    )

    val findCompoundEntry: MethodHandle = NativeDowncalls.bindCritical(
        "find_compound_entry",
        FunctionDescriptor.of(
            ValueLayout.JAVA_LONG,
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_LONG,
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_SHORT,
        ),
    )

    val calculateListSize: MethodHandle = NativeDowncalls.bindCritical(
        "calculate_list_size",
        FunctionDescriptor.of(
            ValueLayout.JAVA_LONG,
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_LONG,
        ),
    )

}
