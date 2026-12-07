use super::avx2_mixed::encode_mixed_32_avx2;
use super::super::encode_swar::encode_single_branchless;

#[target_feature(enable = "avx2")]
pub(super) fn encode_shorts_varint_avx2(
    source: &[u16],
    destination: &mut [u8],
    mut source_offset: usize,
    mut destination_offset: usize,
    use_nt: bool,
) -> (usize, usize) {
    use crate::simd::{load_u16x16, sfence, store_u8x32, stream_u8x32};
    use core::arch::x86_64::*;

    let mask_ge_128 = _mm256_set1_epi16(0xFF80u16 as i16);
    let source_length = source.len();
    let mut used_nt = false;

    if use_nt {
        let mut peel_steps = 0usize;
        while peel_steps < 32
            && source_offset + 64 <= source_length
            && destination_offset + 64 <= destination.len()
        {
            let dst_addr = destination.as_ptr().wrapping_add(destination_offset) as usize;
            if (dst_addr & 31) == 0 {
                break;
            }
            let value = source[source_offset];
            let Some(next_dst) = encode_single_branchless(value, destination, destination_offset)
            else {
                break;
            };
            source_offset += 1;
            destination_offset = next_dst;
            peel_steps += 1;
        }
    }

    while source_offset + 32 <= source_length {
        while let (Some(in_64), Some(out_64)) = (
            source
                .get(source_offset..source_offset + 64)
                .and_then(|slice| slice.first_chunk::<64>()),
            destination
                .get_mut(destination_offset..destination_offset + 64)
                .and_then(|slice| slice.first_chunk_mut::<64>()),
        ) {
            let (s0, r1) = in_64.split_first_chunk::<16>().unwrap();
            let (s1, r2) = r1.split_first_chunk::<16>().unwrap();
            let (s2, r3) = r2.split_first_chunk::<16>().unwrap();
            let s3: &[u16; 16] = r3.try_into().unwrap();

            let u0 = load_u16x16(s0);
            let u1 = load_u16x16(s1);
            let u2 = load_u16x16(s2);
            let u3 = load_u16x16(s3);

            let or_all = _mm256_or_si256(_mm256_or_si256(u0, u1), _mm256_or_si256(u2, u3));
            if _mm256_testz_si256(or_all, mask_ge_128) == 0 {
                break;
            }

            let packed01 = _mm256_permute4x64_epi64(_mm256_packus_epi16(u0, u1), 0xD8);
            let packed23 = _mm256_permute4x64_epi64(_mm256_packus_epi16(u2, u3), 0xD8);

            let (d0, d1_slice) = out_64.split_first_chunk_mut::<32>().unwrap();
            let d1: &mut [u8; 32] = d1_slice.try_into().unwrap();

            if use_nt && ((d0.as_ptr() as usize) & 31) == 0 {
                unsafe {
                    stream_u8x32(d0.as_mut_ptr(), packed01);
                    stream_u8x32(d1.as_mut_ptr(), packed23);
                }
                used_nt = true;
            } else {
                store_u8x32(d0, packed01);
                store_u8x32(d1, packed23);
            }

            source_offset += 64;
            destination_offset += 64;
        }

        let Some(in_32) = source
            .get(source_offset..source_offset + 32)
            .and_then(|slice| slice.first_chunk::<32>())
        else {
            break;
        };

        if let Some((src_adv, dst_adv)) =
            unsafe { encode_mixed_32_avx2(in_32, &mut destination[destination_offset..]) }
        {
            source_offset += src_adv;
            destination_offset += dst_adv;
            continue;
        }

        let value = source[source_offset];
        let Some(next_dst) = encode_single_branchless(value, destination, destination_offset) else {
            break;
        };
        source_offset += 1;
        destination_offset = next_dst;
    }

    if used_nt {
        sfence();
    }

    (source_offset, destination_offset)
}
