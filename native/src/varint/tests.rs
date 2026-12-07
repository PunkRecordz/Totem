use super::*;

#[test]
fn test_count_varint_terminals() {
    let sample = [
        0x01,             // 1 terminal (1 byte)
        0x80, 0x01,       // 1 terminal (2 bytes)
        0x80, 0x80, 0x01, // 1 terminal (3 bytes)
        0x05,             // 1 terminal (1 byte)
        0x00,             // 1 terminal (1 byte)
    ];
    let count = partition::count_varint_terminals_slice(&sample);
    assert_eq!(count, 5);
}

#[test]
fn test_varint_encoded_size_correctness() {
    let sample = [
        0u16, 1, 50, 127,
        128, 255, 1000, 16383,
        16384, 32767, 50000, 65535,
    ];

    let calculated_size = unsafe { varint_encoded_size(sample.as_ptr(), sample.len() as u64) };
    let mut encoded = vec![0u8; calculated_size as usize];
    let actual_size = unsafe {
        encode_shorts_varint(
            sample.as_ptr(),
            sample.len() as u64,
            encoded.as_mut_ptr(),
            encoded.len() as u64,
        )
    };

    assert_eq!(calculated_size, actual_size);
    assert_eq!(actual_size, 4 + 4 * 2 + 4 * 3);
}

#[test]
fn test_roundtrip_all_sizes() {
    let mut sample = Vec::new();
    for i in 0..1000u16 {
        sample.push(i % 128);
        sample.push(128 + (i % 5000));
        sample.push(20000 + (i % 40000));
    }

    let size = unsafe { varint_encoded_size(sample.as_ptr(), sample.len() as u64) };
    let mut encoded = vec![0u8; size as usize];
    let written = unsafe {
        encode_shorts_varint(
            sample.as_ptr(),
            sample.len() as u64,
            encoded.as_mut_ptr(),
            encoded.len() as u64,
        )
    };
    assert_eq!(size, written);

    let mut decoded = vec![0u16; sample.len()];
    let read = unsafe { decode_varint_shorts(encoded.as_ptr(), written, decoded.as_mut_ptr(), sample.len() as u32) };
    assert_eq!(read, written as i64);
    assert_eq!(sample, decoded);
}

#[test]
fn test_encode_shorts_varint_two_bytes_heavy() {
    let mut sample = Vec::new();
    for i in 0..50000u16 {
        sample.push(128 + (i % 16000));
    }

    let calculated_size = unsafe { varint_encoded_size(sample.as_ptr(), sample.len() as u64) };
    assert_eq!(calculated_size, 50000 * 2);

    let mut encoded = vec![0u8; calculated_size as usize];
    let written = unsafe {
        encode_shorts_varint(
            sample.as_ptr(),
            sample.len() as u64,
            encoded.as_mut_ptr(),
            encoded.len() as u64,
        )
    };
    assert_eq!(written, calculated_size);

    let mut decoded = vec![0u16; sample.len()];
    let read = unsafe { decode_varint_shorts(encoded.as_ptr(), written, decoded.as_mut_ptr(), sample.len() as u32) };
    assert_eq!(read, written as i64);
    assert_eq!(sample, decoded);
}

#[test]
fn test_find_varint_boundaries() {
    let sample = [0x81, 0x01, 0x02, 0x03, 0x84, 0x01, 0x05];
    let mut boundaries = [0u64; 3];
    partition::find_varint_boundaries_slice(&sample, 2, &mut boundaries);
    assert_eq!(boundaries[0], 0);
    assert_eq!(boundaries[2], sample.len() as u64);
    assert!(boundaries[1] >= 1 && boundaries[1] < sample.len() as u64);
    assert_eq!(sample[boundaries[1] as usize - 1] & 0x80, 0);
}

#[test]
fn test_rejects_varint_longer_than_three_bytes() {
    let start_case = [0x80u8, 0x80, 0x80, 0x01, 1, 2, 3, 4];
    let mut decoded = vec![0u16; 5];
    let result_start = unsafe {
        decode_varint_shorts(
            start_case.as_ptr(),
            start_case.len() as u64,
            decoded.as_mut_ptr(),
            5,
        )
    };
    assert_eq!(result_start, -1);

    let end_case = [1u8, 2, 3, 4, 0x80, 0x80, 0x80, 0x01];
    let result_end = unsafe {
        decode_varint_shorts(
            end_case.as_ptr(),
            end_case.len() as u64,
            decoded.as_mut_ptr(),
            5,
        )
    };
    assert_eq!(result_end, -1);

    let mut large_case = vec![1u8; 128];
    large_case.splice(10..10, [0x80u8, 0x80, 0x80, 0x01]);
    let mut large_decoded = vec![0u16; 129];
    let result_large = unsafe {
        decode_varint_shorts(
            large_case.as_ptr(),
            large_case.len() as u64,
            large_decoded.as_mut_ptr(),
            129,
        )
    };
    assert_eq!(result_large, -1);
}
