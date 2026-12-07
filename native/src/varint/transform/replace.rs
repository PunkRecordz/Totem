use rayon::prelude::*;

use super::{MAX_PARTITIONS, PARALLEL_THRESHOLD_BYTES};
use super::super::partition::find_varint_boundaries_slice;

#[cfg(target_arch = "x86_64")]
#[target_feature(enable = "avx2,bmi1")]
fn replace_varint_bytes_avx2(slice: &mut [u8], target: u8, replacement: u8) -> (usize, bool) {
    use crate::simd::{load_u8x32, store_u8x32};
    use core::arch::x86_64::*;

    let len = slice.len();
    let msb_mask_vec = _mm256_set1_epi8(-128i8);
    let target_vec = _mm256_set1_epi8(target as i8);
    let repl_vec = _mm256_set1_epi8(replacement as i8);

    let mut offset = 0usize;
    let mut prev_msb = 0u32;

    while offset + 32 <= len {
        while prev_msb == 0 && offset + 64 <= len {
            let in_64 = slice[offset..offset + 64].first_chunk::<64>().unwrap();
            let (b0, b1_slice) = in_64.split_first_chunk::<32>().unwrap();
            let b1: &[u8; 32] = b1_slice.try_into().unwrap();
            let c0 = load_u8x32(b0);
            let c1 = load_u8x32(b1);

            if _mm256_testz_si256(_mm256_or_si256(c0, c1), msb_mask_vec) == 0 {
                break;
            }

            let eq0 = _mm256_cmpeq_epi8(c0, target_vec);
            let eq1 = _mm256_cmpeq_epi8(c1, target_vec);

            if _mm256_testz_si256(eq0, eq0) == 0 {
                let blended0 = _mm256_blendv_epi8(c0, repl_vec, eq0);
                let out0 = slice[offset..offset + 32].first_chunk_mut::<32>().unwrap();
                store_u8x32(out0, blended0);
            }
            if _mm256_testz_si256(eq1, eq1) == 0 {
                let blended1 = _mm256_blendv_epi8(c1, repl_vec, eq1);
                let out1 = slice[offset + 32..offset + 64].first_chunk_mut::<32>().unwrap();
                store_u8x32(out1, blended1);
            }

            offset += 64;
        }

        if offset + 32 > len {
            break;
        }

        let in_32 = slice[offset..offset + 32].first_chunk::<32>().unwrap();
        let v = load_u8x32(in_32);
        let msb_mask = _mm256_movemask_epi8(v) as u32;
        let continuation_mask = (msb_mask << 1) | prev_msb;
        let eq_vec = _mm256_cmpeq_epi8(v, target_vec);
        let eq_mask = _mm256_movemask_epi8(eq_vec) as u32;
        let mut valid_mask = eq_mask & !continuation_mask;

        if valid_mask != 0 {
            if valid_mask == eq_mask {
                let blended = _mm256_blendv_epi8(v, repl_vec, eq_vec);
                let out_32 = slice[offset..offset + 32].first_chunk_mut::<32>().unwrap();
                store_u8x32(out_32, blended);
            } else {
                while valid_mask != 0 {
                    let bit = valid_mask.trailing_zeros() as usize;
                    slice[offset + bit] = replacement;
                    valid_mask &= valid_mask - 1;
                }
            }
        }

        prev_msb = msb_mask >> 31;
        offset += 32;
    }

    (offset, prev_msb != 0)
}

fn replace_varint_bytes_slice(slice: &mut [u8], target: u8, replacement: u8) {
    #[cfg(target_arch = "x86_64")]
    let (offset, mut prev_msb) = if is_x86_feature_detected!("avx2") && is_x86_feature_detected!("bmi1") {
        unsafe { replace_varint_bytes_avx2(slice, target, replacement) }
    } else {
        (0usize, false)
    };

    #[cfg(not(target_arch = "x86_64"))]
    let (offset, mut prev_msb) = (0usize, false);

    for byte in &mut slice[offset..] {
        let current = *byte;
        if !prev_msb && current == target {
            *byte = replacement;
        }
        prev_msb = (current & 0x80) != 0;
    }
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn totem_replace_varint_bytes_parallel(
    data: *mut u8,
    length: u64,
    target: u8,
    replacement: u8,
) -> i32 {
    if target >= 128 || replacement >= 128 {
        return -1;
    }
    let byte_len = length as usize;
    if byte_len == 0 || target == replacement {
        return 0;
    }
    if data.is_null() {
        return -1;
    }

    let slice = unsafe { core::slice::from_raw_parts_mut(data, byte_len) };
    let thread_count = crate::pool::bandwidth_worker_count().clamp(1, MAX_PARTITIONS);

    if byte_len < PARALLEL_THRESHOLD_BYTES || thread_count <= 1 {
        replace_varint_bytes_slice(slice, target, replacement);
        return 0;
    }

    let mut boundaries = [0u64; MAX_PARTITIONS + 1];
    find_varint_boundaries_slice(slice, thread_count, &mut boundaries);

    let mut parts: Vec<&mut [u8]> = Vec::with_capacity(thread_count);
    let mut rem = slice;
    let mut prev_end = 0usize;
    for boundary in &boundaries[1..=thread_count] {
        let end = *boundary as usize;
        let len = end.saturating_sub(prev_end);
        let (part, rest) = rem.split_at_mut(len);
        parts.push(part);
        rem = rest;
        prev_end = end;
    }

    crate::pool::install(|| {
        parts.into_par_iter().for_each(|part| {
            if !part.is_empty() {
                replace_varint_bytes_slice(part, target, replacement);
            }
        });
    });

    0
}
