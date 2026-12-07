use super::*;
use crate::varint::{decode_varint_shorts, encode_shorts_varint, varint_encoded_size};

#[test]
fn test_replace_varint_bytes_preserves_continuation_bytes() {
    let values: [u16; 10] = [
        0, 1, 127,
        128,   // [0x80, 0x01] -> continuation byte is 0x01!
        256,   // [0x80, 0x02]
        16384, // [0x80, 0x80, 0x01]
        0, 0,
        16385, // [0x81, 0x80, 0x01]
        0,
    ];
    let mut expected_values = values;
    for v in &mut expected_values {
        if *v == 0 {
            *v = 1;
        }
    }

    // repeat to exceed 65_536 bytes and exercise parallel + avx2 paths
    let mut large_values = Vec::with_capacity(values.len() * 8000);
    let mut large_expected = Vec::with_capacity(values.len() * 8000);
    for _ in 0..8000 {
        large_values.extend_from_slice(&values);
        large_expected.extend_from_slice(&expected_values);
    }

    let enc_size = unsafe { varint_encoded_size(large_values.as_ptr(), large_values.len() as u64) };
    let mut encoded = vec![0u8; enc_size as usize];
    let written = unsafe {
        encode_shorts_varint(
            large_values.as_ptr(),
            large_values.len() as u64,
            encoded.as_mut_ptr(),
            encoded.len() as u64,
        )
    };
    assert_eq!(written, enc_size);

    let status = unsafe {
        totem_replace_varint_bytes_parallel(encoded.as_mut_ptr(), encoded.len() as u64, 0, 1)
    };
    assert_eq!(status, 0);

    let mut decoded = vec![0u16; large_values.len()];
    let read = unsafe {
        decode_varint_shorts(
            encoded.as_ptr(),
            encoded.len() as u64,
            decoded.as_mut_ptr(),
            decoded.len() as u32,
        )
    };
    assert_eq!(read, encoded.len() as i64);
    assert_eq!(decoded, large_expected);
}

#[test]
fn test_translate_varint_parallel_parity() {
    let count = 150_007usize;
    let source_values: Vec<u16> = (0..count)
        .map(|i| match i % 5 {
            0 => 0,
            1 => (i % 128) as u16,
            2 => (128 + (i % 4000)) as u16,
            3 => (16384 + (i % 20000)) as u16,
            _ => 5,
        })
        .collect();

    let mut lut = vec![0u16; 65536];
    for (i, slot) in lut.iter_mut().enumerate() {
        *slot = match i {
            0 => 200,      // 1 byte -> 2 bytes
            5 => 40000,    // 1 byte -> 3 bytes
            128 => 3,      // 2 bytes -> 1 byte
            16384 => 7,    // 3 bytes -> 1 byte
            _ => ((i * 7 + 1) % 65535) as u16,
        };
    }

    let expected_values: Vec<u16> = source_values.iter().map(|&v| lut[v as usize]).collect();
    let src_size = unsafe { varint_encoded_size(source_values.as_ptr(), source_values.len() as u64) };
    let mut src_bytes = vec![0u8; src_size as usize];
    unsafe {
        encode_shorts_varint(
            source_values.as_ptr(),
            source_values.len() as u64,
            src_bytes.as_mut_ptr(),
            src_bytes.len() as u64,
        );
    }

    let mut boundaries = [0u64; MAX_PARTITIONS + 1];
    let mut sizes = [0u64; MAX_PARTITIONS];
    let mut part_count = 0u32;

    let total_out = unsafe {
        totem_varint_translate_partition_sizes(
            src_bytes.as_ptr(),
            src_bytes.len() as u64,
            lut.as_ptr(),
            boundaries.as_mut_ptr(),
            sizes.as_mut_ptr(),
            MAX_PARTITIONS as u32,
            &mut part_count,
        )
    };
    assert!(total_out > 0);

    let mut dst_bytes = vec![0u8; total_out as usize];
    let written = unsafe {
        totem_varint_translate_parallel(
            src_bytes.as_ptr(),
            src_bytes.len() as u64,
            lut.as_ptr(),
            boundaries.as_ptr(),
            sizes.as_ptr(),
            part_count,
            dst_bytes.as_mut_ptr(),
            dst_bytes.len() as u64,
        )
    };
    assert_eq!(written, total_out);

    let mut decoded = vec![0u16; count];
    let consumed = unsafe {
        decode_varint_shorts(
            dst_bytes.as_ptr(),
            dst_bytes.len() as u64,
            decoded.as_mut_ptr(),
            count as u32,
        )
    };
    assert_eq!(consumed, total_out);
    assert_eq!(decoded, expected_values);
}

#[test]
fn test_translate_varint_parallel_rejects_empty_destination_partition() {
    let source_values: Vec<u16> = vec![1; 80_000];
    let lut = vec![1u16; 65_536];
    let src_bytes = vec![1u8; source_values.len()];

    let mut boundaries = [0u64; MAX_PARTITIONS + 1];
    let mut sizes = [0u64; MAX_PARTITIONS];
    let mut part_count = 0u32;
    let total_out = unsafe {
        totem_varint_translate_partition_sizes(
            src_bytes.as_ptr(),
            src_bytes.len() as u64,
            lut.as_ptr(),
            boundaries.as_mut_ptr(),
            sizes.as_mut_ptr(),
            MAX_PARTITIONS as u32,
            &mut part_count,
        )
    };
    assert!(total_out > 0);

    sizes[0] = 0;
    let mut dst_bytes = vec![0u8; total_out as usize];
    let status = unsafe {
        totem_varint_translate_parallel(
            src_bytes.as_ptr(),
            src_bytes.len() as u64,
            lut.as_ptr(),
            boundaries.as_ptr(),
            sizes.as_ptr(),
            part_count,
            dst_bytes.as_mut_ptr(),
            dst_bytes.len() as u64,
        )
    };
    assert_eq!(status, -1);
}
