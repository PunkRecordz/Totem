use super::*;

#[test]
fn test_pack_unpack_shorts_all_bits_and_modes() {
    let count = 4096usize;
    for bits in 1..=16u32 {
        let max_val = if bits == 16 { 65535u32 } else { (1u32 << bits) - 1 };
        let input: Vec<u16> = (0..count)
            .map(|index| ((index as u32 * 37 + 13) & max_val) as u16)
            .collect();

        for &precise in &[false, true] {
            for &big_endian in &[false, true] {
                let longs_count = if precise {
                    (count * bits as usize).div_ceil(64)
                } else {
                    count.div_ceil(64 / bits as usize)
                };

                let mut packed = vec![0u64; longs_count];
                let mut unpacked = vec![0u16; count];

                unsafe {
                    let written = pack_shorts_to_longs(
                        input.as_ptr(),
                        count,
                        packed.as_mut_ptr(),
                        longs_count,
                        bits,
                        precise,
                        big_endian,
                    );
                    assert_eq!(written, longs_count);

                    let read_count = unpack_longs_to_shorts(
                        packed.as_ptr(),
                        longs_count,
                        unpacked.as_mut_ptr(),
                        count,
                        bits,
                        precise,
                        big_endian,
                    );
                    assert_eq!(read_count, count);
                }

                assert_eq!(input, unpacked, "Mismatch at bits={bits}, precise={precise}, big_endian={big_endian}");
            }
        }
    }
}

#[test]
fn test_pack_unpack_longs_all_bits_and_modes() {
    let count = 4096usize;
    for bits in 1..=20u32 {
        let mask = (1u64 << bits) - 1;
        let input: Vec<u64> = (0..count)
            .map(|index| (index as u64 * 131 + 7) & mask)
            .collect();

        for &precise in &[false, true] {
            let longs_count = if precise {
                (count * bits as usize).div_ceil(64)
            } else {
                count.div_ceil(64 / bits as usize)
            };

            let mut packed = vec![0u64; longs_count];
            let mut unpacked = vec![0u64; count];

            unsafe {
                pack_longs_to_longs(input.as_ptr(), count, packed.as_mut_ptr(), longs_count, bits, precise, false);
                unpack_longs_to_longs(packed.as_ptr(), longs_count, unpacked.as_mut_ptr(), count, bits, precise, false);
            }

            assert_eq!(input, unpacked, "Longs mismatch at bits={bits}, precise={precise}");
        }
    }
}
