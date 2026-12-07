use super::*;

#[test]
fn test_parallel_varint_roundtrip() {
    let sample: Vec<u16> = (0..150_005u32)
        .map(|index| match index % 3 {
            0 => (index % 128) as u16,
            1 => (128 + (index % 16_000)) as u16,
            _ => (20_000 + (index % 40_000)) as u16,
        })
        .collect();

    let mut sizes = [0u64; MAX_PARTITIONS];
    let mut part_count = 0u32;
    let mut chunk_size = 0u64;
    let total_bytes = unsafe {
        totem_varint_partition_sizes(
            sample.as_ptr(),
            sample.len() as u64,
            sizes.as_mut_ptr(),
            MAX_PARTITIONS as u32,
            &mut part_count,
            &mut chunk_size,
        )
    };
    assert!(total_bytes > 0);

    let mut encoded = vec![0u8; total_bytes as usize];
    let written = unsafe {
        totem_encode_shorts_varint_parallel(
            sample.as_ptr(),
            sample.len() as u64,
            sizes.as_ptr(),
            part_count,
            chunk_size,
            encoded.as_mut_ptr(),
            encoded.len() as u64,
        )
    };
    assert_eq!(written, total_bytes);

    let mut decoded = vec![0u16; sample.len()];
    let consumed = unsafe {
        totem_decode_varint_shorts_parallel(
            encoded.as_ptr(),
            encoded.len() as u64,
            decoded.as_mut_ptr(),
            sample.len() as u32,
        )
    };
    assert_eq!(consumed, total_bytes);
    assert_eq!(decoded, sample);
}

#[test]
fn test_unaligned_parallel_varint_roundtrip() {
    let element_count = 80_000usize;
    let mut unaligned_source = vec![0u8; element_count * 2 + 1];
    for index in 0..element_count {
        let value = ((index * 13) % 50_000) as u16;
        unaligned_source[1 + index * 2..1 + index * 2 + 2].copy_from_slice(&value.to_le_bytes());
    }
    let unaligned_source_ptr = unsafe { unaligned_source.as_ptr().add(1) as *const u16 };

    let mut sizes = [0u64; MAX_PARTITIONS];
    let mut part_count = 0u32;
    let mut chunk_size = 0u64;
    let total_bytes = unsafe {
        totem_varint_partition_sizes(
            unaligned_source_ptr,
            element_count as u64,
            sizes.as_mut_ptr(),
            MAX_PARTITIONS as u32,
            &mut part_count,
            &mut chunk_size,
        )
    };
    assert!(total_bytes > 0);

    let mut encoded = vec![0u8; total_bytes as usize];
    let written = unsafe {
        totem_encode_shorts_varint_parallel(
            unaligned_source_ptr,
            element_count as u64,
            sizes.as_ptr(),
            part_count,
            chunk_size,
            encoded.as_mut_ptr(),
            encoded.len() as u64,
        )
    };
    assert_eq!(written, total_bytes);

    let mut unaligned_decoded = vec![0u8; element_count * 2 + 1];
    let unaligned_decoded_ptr = unsafe { unaligned_decoded.as_mut_ptr().add(1) as *mut u16 };
    let consumed = unsafe {
        totem_decode_varint_shorts_parallel(
            encoded.as_ptr(),
            encoded.len() as u64,
            unaligned_decoded_ptr,
            element_count as u32,
        )
    };
    assert_eq!(consumed, total_bytes);
    assert_eq!(
        &unaligned_decoded[1..1 + element_count * 2],
        &unaligned_source[1..1 + element_count * 2]
    );
}

#[test]
fn test_undersized_and_mismatched_varint_encode_returns_error() {
    let sample: Vec<u16> = (0..140_000u32).map(|index| (index % 30_000) as u16).collect();
    let mut small_dst = vec![0u8; 64];
    let seq_written = unsafe {
        crate::varint::encode::encode_shorts_varint(
            sample.as_ptr(),
            200,
            small_dst.as_mut_ptr(),
            small_dst.len() as u64,
        )
    };
    assert_eq!(seq_written, 0);

    let mut sizes = [0u64; MAX_PARTITIONS];
    let mut part_count = 0u32;
    let mut chunk_size = 0u64;
    let total_bytes = unsafe {
        totem_varint_partition_sizes(
            sample.as_ptr(),
            sample.len() as u64,
            sizes.as_mut_ptr(),
            MAX_PARTITIONS as u32,
            &mut part_count,
            &mut chunk_size,
        )
    };
    assert!(total_bytes > 0);
    assert!(part_count > 1);

    let mut dst = vec![0u8; total_bytes as usize];
    let mismatched_parts = unsafe {
        totem_encode_shorts_varint_parallel(
            sample.as_ptr(),
            sample.len() as u64,
            sizes.as_ptr(),
            part_count - 1,
            chunk_size,
            dst.as_mut_ptr(),
            dst.len() as u64,
        )
    };
    assert_eq!(mismatched_parts, -1);

    sizes[0] = 0;
    let empty_partition_status = unsafe {
        totem_encode_shorts_varint_parallel(
            sample.as_ptr(),
            sample.len() as u64,
            sizes.as_ptr(),
            part_count,
            chunk_size,
            dst.as_mut_ptr(),
            dst.len() as u64,
        )
    };
    assert_eq!(empty_partition_status, -1);
}
