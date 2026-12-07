#[cfg(target_arch = "x86_64")]
#[target_feature(enable = "avx2,popcnt")]
fn count_varint_terminals_avx2(source: &[u8]) -> usize {
    use crate::simd::load_u8x32;
    use core::arch::x86_64::*;

    let mut count = 0usize;
    let msb_mask = _mm256_set1_epi8(-128i8);
    let (blocks_128, after_128) = source.as_chunks::<128>();

    for block in blocks_128 {
        let (b0, r1) = block.split_first_chunk::<32>().unwrap();
        let (b1, r2) = r1.split_first_chunk::<32>().unwrap();
        let (b2, r3) = r2.split_first_chunk::<32>().unwrap();
        let b3: &[u8; 32] = r3.try_into().unwrap();

        let c0 = load_u8x32(b0);
        let c1 = load_u8x32(b1);
        let c2 = load_u8x32(b2);
        let c3 = load_u8x32(b3);

        let or_all = _mm256_or_si256(_mm256_or_si256(c0, c1), _mm256_or_si256(c2, c3));
        if _mm256_testz_si256(or_all, msb_mask) != 0 {
            count += 128;
            continue;
        }

        let m0 = _mm256_movemask_epi8(c0) as u32;
        let m1 = _mm256_movemask_epi8(c1) as u32;
        let m2 = _mm256_movemask_epi8(c2) as u32;
        let m3 = _mm256_movemask_epi8(c3) as u32;

        let ones = (m0.count_ones() + m1.count_ones() + m2.count_ones() + m3.count_ones()) as usize;
        count += 128 - ones;
    }

    let (blocks_32, tail) = after_128.as_chunks::<32>();
    for chunk in blocks_32 {
        let vector = load_u8x32(chunk);
        let mask = _mm256_movemask_epi8(vector) as u32;
        count += 32 - mask.count_ones() as usize;
    }

    for &byte in tail {
        if (byte & 0x80) == 0 {
            count += 1;
        }
    }

    count
}

#[inline(always)]
fn count_varint_terminals_swar(source: &[u8]) -> usize {
    let mut count = 0usize;
    let (chunks, remainder) = source.as_chunks::<8>();

    for chunk in chunks {
        let packed = u64::from_le_bytes(*chunk);
        let msbs = packed & 0x8080808080808080;
        let msb_count = (msbs >> 7).wrapping_mul(0x0101010101010101) >> 56;
        count += 8 - (msb_count as usize & 0xFF);
    }

    for &byte in remainder {
        if (byte & 0x80) == 0 {
            count += 1;
        }
    }

    count
}

#[inline(always)]
pub(crate) fn count_varint_terminals_slice(source: &[u8]) -> usize {
    #[cfg(target_arch = "x86_64")]
    if is_x86_feature_detected!("avx2") && is_x86_feature_detected!("popcnt") {
        return unsafe { count_varint_terminals_avx2(source) };
    }

    count_varint_terminals_swar(source)
}

pub(crate) fn find_varint_boundaries_slice(
    source: &[u8],
    partition_count: usize,
    out_byte_starts: &mut [u64],
) {
    let length = source.len();
    if partition_count == 0 || length == 0 || out_byte_starts.len() <= partition_count {
        return;
    }

    let target_chunk = length / partition_count;
    out_byte_starts[0] = 0;
    out_byte_starts[partition_count] = length as u64;

    for (index, slot) in out_byte_starts.iter_mut().enumerate().take(partition_count).skip(1) {
        let mut boundary = core::cmp::min(length, index * target_chunk);
        while boundary < length && (source[boundary - 1] & 0x80) != 0 {
            boundary += 1;
        }
        *slot = boundary as u64;
    }
}
