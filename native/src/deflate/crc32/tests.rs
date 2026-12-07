use super::*;

fn crc32_bit_by_bit(data: &[u8]) -> u32 {
    let mut crc = !0u32;
    for &byte in data {
        crc ^= byte as u32;
        for _ in 0..8 {
            crc = if (crc & 1) != 0 {
                (crc >> 1) ^ CRC32_POLY
            } else {
                crc >> 1
            };
        }
    }
    !crc
}

#[test]
fn test_crc32_scalar_pclmul_and_combine_parity() {
    let max_len = 260usize;
    let sample: Vec<u8> = (0..max_len + 16)
        .map(|index| ((index * 73 + 19) ^ (index >> 3)) as u8)
        .collect();

    for len in 0..=max_len {
        for align in [0usize, 1, 3, 7] {
            let slice = &sample[align..align + len];
            let expected = crc32_bit_by_bit(slice);
            assert_eq!(crc32_scalar(0, slice), expected, "scalar len={len} align={align}");
            assert_eq!(crc32_slice(slice), expected, "slice len={len} align={align}");
        }
    }

    let large: Vec<u8> = (0..2_000_013u32)
        .map(|index| ((index.wrapping_mul(2654435761)) >> 24) as u8)
        .collect();
    let expected_large = crc32_scalar(0, &large);
    assert_eq!(crc32_slice(&large), expected_large);
    assert_eq!(crc32_parallel(&large), expected_large);

    let split = 777_777usize;
    let combined = crc32_combine(
        crc32_slice(&large[..split]),
        crc32_slice(&large[split..]),
        large.len() - split,
    );
    assert_eq!(combined, expected_large);
}
