use super::super::masked_vbyte::ENCODE_LUT_256;

#[target_feature(enable = "avx2")]
pub(super) unsafe fn encode_mixed_32_avx2(
    in_32: &[u16; 32],
    destination: &mut [u8],
) -> Option<(usize, usize)> {
    use crate::simd::{load_u16x16, load_u8x16, store_u8x16, store_u8x32};
    use core::arch::x86_64::*;

    let mask_ge_128 = _mm256_set1_epi16(0xFF80u16 as i16);
    let mask_ge_16384 = _mm256_set1_epi16(0xC000u16 as i16);
    let all_ones = _mm256_set1_epi32(-1);
    let mask_127 = _mm256_set1_epi16(127);
    let mask_7f00 = _mm256_set1_epi16(0x7F00u16 as i16);
    let mask_007f = _mm256_set1_epi16(0x007F);
    let mask_0080 = _mm256_set1_epi16(0x0080u16 as i16);

    let zero_128 = _mm_setzero_si128();
    let mask_127_128 = _mm_set1_epi16(127);
    let mask_007f_128 = _mm_set1_epi16(0x007F);
    let mask_0080_128 = _mm_set1_epi16(0x0080u16 as i16);
    let mask_7f00_128 = _mm_set1_epi16(0x7F00u16 as i16);

    let (s0, s1_slice) = in_32.split_first_chunk::<16>().unwrap();
    let s1: &[u16; 16] = s1_slice.try_into().unwrap();
    let v0 = load_u16x16(s0);
    let v1 = load_u16x16(s1);
    let or_combined = _mm256_or_si256(v0, v1);

    if _mm256_testz_si256(or_combined, mask_ge_128) != 0 {
        let out_32 = destination.get_mut(..32)?.first_chunk_mut::<32>()?;
        let in_order = _mm256_permute4x64_epi64(_mm256_packus_epi16(v0, v1), 0xD8);
        store_u8x32(out_32, in_order);
        return Some((32, 32));
    }

    if _mm256_testz_si256(v0, mask_ge_128) != 0 {
        let out_16 = destination.get_mut(..16)?.first_chunk_mut::<16>()?;
        let bytes_0_15 =
            _mm_packus_epi16(_mm256_castsi256_si128(v0), _mm256_extracti128_si256(v0, 1));
        store_u8x16(out_16, bytes_0_15);
        return Some((16, 16));
    }

    if _mm256_testz_si256(or_combined, mask_ge_16384) != 0 {
        let cmp0 = _mm256_cmpgt_epi16(v0, mask_127);
        let cmp1 = _mm256_cmpgt_epi16(v1, mask_127);

        if _mm256_testc_si256(_mm256_and_si256(cmp0, cmp1), all_ones) != 0 {
            let out_64 = destination.get_mut(..64)?.first_chunk_mut::<64>()?;
            let encoded_0 = _mm256_or_si256(
                _mm256_and_si256(_mm256_slli_epi16(v0, 1), mask_7f00),
                _mm256_or_si256(_mm256_and_si256(v0, mask_007f), mask_0080),
            );
            let encoded_1 = _mm256_or_si256(
                _mm256_and_si256(_mm256_slli_epi16(v1, 1), mask_7f00),
                _mm256_or_si256(_mm256_and_si256(v1, mask_007f), mask_0080),
            );
            let (d0, d1) = out_64.split_first_chunk_mut::<32>().unwrap();
            store_u8x32(d0, encoded_0);
            store_u8x32(d1.try_into().unwrap(), encoded_1);
            return Some((32, 64));
        }

        if _mm256_testc_si256(cmp0, all_ones) != 0 {
            let out_32 = destination.get_mut(..32)?.first_chunk_mut::<32>()?;
            let encoded_0 = _mm256_or_si256(
                _mm256_and_si256(_mm256_slli_epi16(v0, 1), mask_7f00),
                _mm256_or_si256(_mm256_and_si256(v0, mask_007f), mask_0080),
            );
            store_u8x32(out_32, encoded_0);
            return Some((16, 32));
        }

        let mut dst_offset = 0usize;
        let mut src_offset = 0usize;
        for half in [_mm256_castsi256_si128(v0), _mm256_extracti128_si256(v0, 1)] {
            let Some(dst_16) = destination
                .get_mut(dst_offset..dst_offset + 16)
                .and_then(|slice| slice.first_chunk_mut::<16>())
            else {
                return if src_offset > 0 { Some((src_offset, dst_offset)) } else { None };
            };
            let is_two = _mm_cmpgt_epi16(half, mask_127_128);
            let low_byte = _mm_or_si128(
                _mm_and_si128(half, mask_007f_128),
                _mm_and_si128(is_two, mask_0080_128),
            );
            let high_byte = _mm_and_si128(_mm_slli_epi16(half, 1), mask_7f00_128);
            let expanded = _mm_or_si128(low_byte, high_byte);
            let mask_8 = (_mm_movemask_epi8(_mm_packs_epi16(is_two, zero_128)) & 0xFF) as usize;
            let entry = &ENCODE_LUT_256[mask_8];
            let packed = _mm_shuffle_epi8(expanded, load_u8x16(&entry.shuffle));
            store_u8x16(dst_16, packed);
            src_offset += 8;
            dst_offset += entry.out_advance as usize;
        }
        return Some((src_offset, dst_offset));
    }

    None
}
