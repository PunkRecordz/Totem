package org.punkrecordz.totem.ffi

import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.ValueLayout
import java.lang.invoke.MethodHandle

internal object TotemCodecBindings {

    private val inflateDescriptor: FunctionDescriptor = FunctionDescriptor.of(
        ValueLayout.JAVA_LONG,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_LONG,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_LONG,
        ValueLayout.ADDRESS,
    )

    private val deflateDescriptor: FunctionDescriptor = FunctionDescriptor.of(
        ValueLayout.JAVA_LONG,
        ValueLayout.JAVA_INT,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_LONG,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_LONG,
    )

    private val frameChunkDescriptor: FunctionDescriptor = FunctionDescriptor.of(
        ValueLayout.JAVA_LONG,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_LONG,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_LONG,
    )

    // critical handles skip the thread-state transition and are reserved for bounded, low-latency work
    val inflateCritical: MethodHandle = NativeDowncalls.bindCritical("totem_inflate", inflateDescriptor)
    val inflateStandard: MethodHandle = NativeDowncalls.bindStandard("totem_inflate", inflateDescriptor)

    val deflateCritical: MethodHandle = NativeDowncalls.bindCritical("totem_deflate", deflateDescriptor)
    val deflateStandard: MethodHandle = NativeDowncalls.bindStandard("totem_deflate", deflateDescriptor)

    val deflateBound: MethodHandle = NativeDowncalls.bindCritical(
        "totem_deflate_bound",
        FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT, ValueLayout.JAVA_LONG),
    )

    val frameBound: MethodHandle = NativeDowncalls.bindCritical(
        "totem_anvil_frame_bound",
        FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.JAVA_LONG),
    )

    val frameChunkCritical: MethodHandle = NativeDowncalls.bindCritical("totem_anvil_frame_chunk", frameChunkDescriptor)

    val frameChunkStandard: MethodHandle = NativeDowncalls.bindStandard("totem_anvil_frame_chunk", frameChunkDescriptor)

    val frameChunks: MethodHandle = NativeDowncalls.bindStandard(
        "totem_anvil_frame_chunks",
        FunctionDescriptor.of(
            ValueLayout.JAVA_LONG,
            ValueLayout.JAVA_INT,
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_INT,
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_LONG,
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_INT,
        ),
    )

    val inflateChunks: MethodHandle = NativeDowncalls.bindStandard(
        "totem_anvil_inflate_chunks",
        FunctionDescriptor.of(
            ValueLayout.JAVA_LONG,
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_LONG,
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_INT,
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_LONG,
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_INT,
        ),
    )

    val nativeParallelism: MethodHandle = NativeDowncalls.bindCritical(
        "totem_native_parallelism",
        FunctionDescriptor.of(ValueLayout.JAVA_INT),
    )

    val gzipCompressSlicesTls: MethodHandle = NativeDowncalls.bindStandard(
        "totem_gzip_compress_slices_tls",
        FunctionDescriptor.of(
            ValueLayout.JAVA_LONG,
            ValueLayout.JAVA_INT,
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_INT,
            ValueLayout.ADDRESS,
        ),
    )

    val gzipTrimTlsResult: MethodHandle = NativeDowncalls.bindStandard(
        "totem_gzip_trim_tls_result",
        FunctionDescriptor.ofVoid(ValueLayout.JAVA_LONG),
    )

    val inflateStreamTls: MethodHandle = NativeDowncalls.bindStandard(
        "totem_inflate_stream_tls",
        FunctionDescriptor.of(
            ValueLayout.JAVA_LONG,
            ValueLayout.JAVA_INT,
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_LONG,
            ValueLayout.ADDRESS,
        ),
    )

    val inflateTrimTlsResult: MethodHandle = NativeDowncalls.bindStandard(
        "totem_inflate_trim_tls_result",
        FunctionDescriptor.ofVoid(ValueLayout.JAVA_LONG),
    )

    val inflatePrefix: MethodHandle = NativeDowncalls.bindStandard(
        "totem_inflate_prefix",
        FunctionDescriptor.of(
            ValueLayout.JAVA_LONG,
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_LONG,
            ValueLayout.JAVA_LONG,
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_LONG,
            ValueLayout.JAVA_LONG,
        ),
    )

    val gzipInflateMembers: MethodHandle = NativeDowncalls.bindStandard(
        "totem_gzip_inflate_members",
        FunctionDescriptor.of(
            ValueLayout.JAVA_LONG,
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_LONG,
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_INT,
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_LONG,
        ),
    )

}
