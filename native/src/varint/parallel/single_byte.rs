use std::sync::atomic::{AtomicBool, Ordering};

use rayon::prelude::*;

#[cfg(target_arch = "x86_64")]
#[target_feature(enable = "avx2")]
fn widen_single_bytes_avx2(source: &[u8], destination: &mut [u16], use_nt: bool) -> bool {
    use crate::simd::{load_u8x32, sfence, store_u16x16, stream_u16x16};
    use core::arch::x86_64::*;

    let msb_mask = _mm256_set1_epi8(-128i8);
    let mut offset = 0usize;
    let length = source.len();
    let mut used_nt = false;

    if use_nt {
        while offset < length && ((destination.as_ptr().wrapping_add(offset) as usize) & 31) != 0 {
            let byte = source[offset];
            if (byte & 0x80) != 0 {
                return false;
            }
            destination[offset] = byte as u16;
            offset += 1;
        }
    }

    while offset + 64 <= length {
        let in_64 = source[offset..offset + 64].first_chunk::<64>().unwrap();
        let (b0, b1_slice) = in_64.split_first_chunk::<32>().unwrap();
        let b1: &[u8; 32] = b1_slice.try_into().unwrap();
        let c0 = load_u8x32(b0);
        let c1 = load_u8x32(b1);
        if _mm256_testz_si256(_mm256_or_si256(c0, c1), msb_mask) == 0 {
            if used_nt {
                sfence();
            }
            return false;
        }

        let s0_low = _mm256_cvtepu8_epi16(_mm256_castsi256_si128(c0));
        let s0_high = _mm256_cvtepu8_epi16(_mm256_extracti128_si256(c0, 1));
        let s1_low = _mm256_cvtepu8_epi16(_mm256_castsi256_si128(c1));
        let s1_high = _mm256_cvtepu8_epi16(_mm256_extracti128_si256(c1, 1));

        let out_64 = destination[offset..offset + 64].first_chunk_mut::<64>().unwrap();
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

        offset += 64;
    }

    if used_nt {
        sfence();
    }

    for (&byte, slot) in source[offset..].iter().zip(&mut destination[offset..]) {
        if (byte & 0x80) != 0 {
            return false;
        }
        *slot = byte as u16;
    }

    true
}

fn widen_single_bytes(source: &[u8], destination: &mut [u16], use_nt: bool) -> bool {
    #[cfg(target_arch = "x86_64")]
    if is_x86_feature_detected!("avx2") {
        return unsafe { widen_single_bytes_avx2(source, destination, use_nt) };
    }

    let _ = use_nt;
    for (&byte, slot) in source.iter().zip(destination.iter_mut()) {
        if (byte & 0x80) != 0 {
            return false;
        }
        *slot = byte as u16;
    }

    true
}

pub(super) fn try_decode_all_single_byte_parallel(
    source: &[u8],
    destination: &mut [u16],
    thread_count: usize,
    use_nt: bool,
) -> Option<i64> {
    let total = destination.len();
    if source.len() != total {
        return None;
    }

    let base_misalign_shorts = ((32 - ((destination.as_ptr() as usize) & 31)) & 31) / 2;
    let raw_chunk = total.div_ceil(thread_count);
    let aligned_chunk = (raw_chunk.div_ceil(64) * 64).max(64);

    let mut work_items: Vec<(&[u8], &mut [u16])> = Vec::with_capacity(thread_count);
    let mut rem_src = source;
    let mut rem_dst = destination;
    let first_len = (aligned_chunk + base_misalign_shorts).min(rem_src.len());
    let (s0, sr) = rem_src.split_at(first_len);
    let (d0, dr) = rem_dst.split_at_mut(first_len);
    work_items.push((s0, d0));
    rem_src = sr;
    rem_dst = dr;

    while !rem_src.is_empty() {
        let take = aligned_chunk.min(rem_src.len());
        let (s, sr) = rem_src.split_at(take);
        let (d, dr) = rem_dst.split_at_mut(take);
        work_items.push((s, d));
        rem_src = sr;
        rem_dst = dr;
    }

    let had_multibyte = AtomicBool::new(false);
    crate::pool::install(|| {
        work_items.into_par_iter().for_each(|(src_part, dst_part)| {
            if !had_multibyte.load(Ordering::Relaxed) && !widen_single_bytes(src_part, dst_part, use_nt) {
                had_multibyte.store(true, Ordering::Relaxed);
            }
        });
    });

    (!had_multibyte.load(Ordering::Relaxed)).then_some(total as i64)
}
