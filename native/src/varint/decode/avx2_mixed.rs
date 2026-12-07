use super::super::masked_vbyte::DECODE_LUT_256;

#[target_feature(enable = "avx2")]
pub(super) unsafe fn decode_mixed_32_avx2(in_32: &[u8; 32], out_32: &mut [u16; 32]) -> Option<(usize, usize)> {
    use crate::simd::{load_u8x16, load_u8x32, store_u16x16, store_u16x8};
    use core::arch::x86_64::*;

    let mask_007f = _mm256_set1_epi16(0x007F);
    let mask_3f80 = _mm256_set1_epi16(0x3F80u16 as i16);
    let mask_007f_128 = _mm_set1_epi16(0x007F);
    let mask_3f80_128 = _mm_set1_epi16(0x3F80u16 as i16);

    let chunk = load_u8x32(in_32);
    let mask = _mm256_movemask_epi8(chunk) as u32;

    if mask == 0 {
        let low_128 = _mm256_castsi256_si128(chunk);
        let high_128 = _mm256_extracti128_si256(chunk, 1);
        let (d0, d1_slice) = out_32.split_first_chunk_mut::<16>().unwrap();
        store_u16x16(d0, _mm256_cvtepu8_epi16(low_128));
        store_u16x16(d1_slice.try_into().unwrap(), _mm256_cvtepu8_epi16(high_128));
        return Some((32, 32));
    }

    if mask == 0x55555555 {
        let high_part = _mm256_and_si256(_mm256_srli_epi16(chunk, 1), mask_3f80);
        let low_part = _mm256_and_si256(chunk, mask_007f);
        let (d0, _) = out_32.split_first_chunk_mut::<16>().unwrap();
        store_u16x16(d0, _mm256_or_si256(high_part, low_part));
        return Some((32, 16));
    }

    if (mask & 0xFFFF) == 0x5555 {
        let low_128 = _mm256_castsi256_si128(chunk);
        let high_part = _mm_and_si128(_mm_srli_epi16(low_128, 1), mask_3f80_128);
        let low_part = _mm_and_si128(low_128, mask_007f_128);
        let (d0_8, _) = out_32.split_first_chunk_mut::<8>().unwrap();
        store_u16x8(d0_8, _mm_or_si128(high_part, low_part));
        return Some((16, 8));
    }

    if (mask & 0xFFFF) == 0 {
        let low_128 = _mm256_castsi256_si128(chunk);
        let (d0, _) = out_32.split_first_chunk_mut::<16>().unwrap();
        store_u16x16(d0, _mm256_cvtepu8_epi16(low_128));
        return Some((16, 16));
    }

    if (mask & (mask >> 1)) == 0 {
        let low_128 = _mm256_castsi256_si128(chunk);
        let entry = &DECODE_LUT_256[(mask & 0xFF) as usize];
        let shuffled = _mm_shuffle_epi8(low_128, load_u8x16(&entry.shuffle));
        let low_part = _mm_and_si128(shuffled, mask_007f_128);
        let high_part = _mm_and_si128(_mm_srli_epi16(shuffled, 1), mask_3f80_128);
        let (d0_8, _) = out_32.split_first_chunk_mut::<8>().unwrap();
        store_u16x8(d0_8, _mm_or_si128(low_part, high_part));
        return Some((entry.in_advance as usize, entry.out_advance as usize));
    }

    let prefix_ones = mask.trailing_zeros() as usize;
    if prefix_ones > 0 {
        for (destination_slot, &source_byte) in out_32[..prefix_ones]
            .iter_mut()
            .zip(&in_32[..prefix_ones])
        {
            *destination_slot = u16::from(source_byte);
        }
        return Some((prefix_ones, prefix_ones));
    }

    None
}
