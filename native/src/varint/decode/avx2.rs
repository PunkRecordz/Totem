use super::avx2_mixed::decode_mixed_32_avx2;
use super::super::decode_swar::decode_single_from_packed;

#[target_feature(enable = "avx2")]
pub(super) fn decode_varint_shorts_avx2(
    source: &[u8],
    destination: &mut [u16],
    mut source_offset: usize,
    mut destination_offset: usize,
    use_nt: bool,
) -> (usize, usize) {
    use crate::simd::{load_u8x32, sfence, store_u16x16, stream_u16x16};
    use core::arch::x86_64::*;

    let msb_mask = _mm256_set1_epi8(-128i8);
    let source_length = source.len();
    let destination_length = destination.len();
    let mut used_nt = false;

    if use_nt {
        while source_offset + 64 <= source_length && destination_offset + 64 <= destination_length {
            let dst_addr = destination.as_ptr().wrapping_add(destination_offset) as usize;
            if (dst_addr & 31) == 0 {
                break;
            }
            let Some(bytes) = source
                .get(source_offset..source_offset + 4)
                .and_then(|slice| slice.first_chunk::<4>())
            else {
                break;
            };
            let packed = u32::from_le_bytes(*bytes);
            let Some((value, new_source_offset)) = decode_single_from_packed(packed, source_offset) else {
                break;
            };
            destination[destination_offset] = value;
            source_offset = new_source_offset;
            destination_offset += 1;
        }
    }

    while source_offset + 32 <= source_length && destination_offset + 32 <= destination_length {
        while let (Some(in_64), Some(out_64)) = (
            source
                .get(source_offset..source_offset + 64)
                .and_then(|slice| slice.first_chunk::<64>()),
            destination
                .get_mut(destination_offset..destination_offset + 64)
                .and_then(|slice| slice.first_chunk_mut::<64>()),
        ) {
            let (b0, b1_slice) = in_64.split_first_chunk::<32>().unwrap();
            let b1: &[u8; 32] = b1_slice.try_into().unwrap();
            let c0 = load_u8x32(b0);
            let c1 = load_u8x32(b1);
            let combined = _mm256_or_si256(c0, c1);

            if _mm256_testz_si256(combined, msb_mask) == 0 {
                break;
            }

            let s0_low = _mm256_cvtepu8_epi16(_mm256_castsi256_si128(c0));
            let s0_high = _mm256_cvtepu8_epi16(_mm256_extracti128_si256(c0, 1));
            let s1_low = _mm256_cvtepu8_epi16(_mm256_castsi256_si128(c1));
            let s1_high = _mm256_cvtepu8_epi16(_mm256_extracti128_si256(c1, 1));

            let (d0, r1) = out_64.split_first_chunk_mut::<16>().unwrap();
            let (d1, r2) = r1.split_first_chunk_mut::<16>().unwrap();
            let (d2, r3) = r2.split_first_chunk_mut::<16>().unwrap();
            let d3: &mut [u16; 16] = r3.try_into().unwrap();

            if use_nt && ((d0.as_ptr() as usize) & 31) == 0 {
                unsafe {
                    stream_u16x16(d0.as_mut_ptr(), s0_low);
                    stream_u16x16(d1.as_mut_ptr(), s0_high);
                    stream_u16x16(d2.as_mut_ptr(), s1_low);
                    stream_u16x16(d3.as_mut_ptr(), s1_high);
                }
                used_nt = true;
            } else {
                store_u16x16(d0, s0_low);
                store_u16x16(d1, s0_high);
                store_u16x16(d2, s1_low);
                store_u16x16(d3, s1_high);
            }

            source_offset += 64;
            destination_offset += 64;
        }

        let (Some(in_32), Some(out_32)) = (
            source.get(source_offset..source_offset + 32).and_then(|s| s.first_chunk::<32>()),
            destination
                .get_mut(destination_offset..destination_offset + 32)
                .and_then(|s| s.first_chunk_mut::<32>()),
        ) else {
            break;
        };

        if let Some((src_adv, dst_adv)) = unsafe { decode_mixed_32_avx2(in_32, out_32) } {
            source_offset += src_adv;
            destination_offset += dst_adv;
            continue;
        }

        if let (Some(bytes), Some(slot)) = (
            source.get(source_offset..source_offset + 4).and_then(|s| s.first_chunk::<4>()),
            destination.get_mut(destination_offset),
        ) {
            let packed = u32::from_le_bytes(*bytes);
            match decode_single_from_packed(packed, source_offset) {
                Some((value, new_source_offset)) => {
                    *slot = value;
                    source_offset = new_source_offset;
                    destination_offset += 1;
                }
                None => break,
            }
        } else {
            break;
        }
    }

    if used_nt {
        sfence();
    }

    (source_offset, destination_offset)
}
