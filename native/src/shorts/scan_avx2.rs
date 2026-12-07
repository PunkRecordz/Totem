use super::scan::scan_matching_shorts_scalar;

#[target_feature(enable = "avx2")]
#[inline]
fn try_skip_ignored_uniform_run(
    chunks: &[[u16; 32]],
    chunk_idx: usize,
    c0: core::arch::x86_64::__m256i,
    c1: core::arch::x86_64::__m256i,
    lut: &[u8; 65536],
    lut_0: u8,
) -> usize {
    use crate::simd::load_u16x16;
    use core::arch::x86_64::*;

    let or_combined = _mm256_or_si256(c0, c1);
    if lut_0 != 0 && _mm256_testz_si256(or_combined, or_combined) != 0 {
        let mut skipped_chunks = 1usize;
        for next_chunk in &chunks[chunk_idx + 1..] {
            let (nh0, nrest) = next_chunk.split_first_chunk::<16>().unwrap();
            let nh1: &[u16; 16] = nrest.try_into().unwrap();
            let next_or = _mm256_or_si256(load_u16x16(nh0), load_u16x16(nh1));
            if _mm256_testz_si256(next_or, next_or) == 0 {
                break;
            }
            skipped_chunks += 1;
        }
        return skipped_chunks;
    }

    let first_short = chunks[chunk_idx][0];
    if lut[usize::from(first_short)] != 0 {
        let v_first = _mm256_set1_epi16(first_short as i16);
        let cmp0 = _mm256_cmpeq_epi16(c0, v_first);
        let cmp1 = _mm256_cmpeq_epi16(c1, v_first);
        if _mm256_movemask_epi8(_mm256_and_si256(cmp0, cmp1)) as u32 == 0xFFFF_FFFF {
            let mut skipped_chunks = 1usize;
            for next_chunk in &chunks[chunk_idx + 1..] {
                let (nh0, nrest) = next_chunk.split_first_chunk::<16>().unwrap();
                let nh1: &[u16; 16] = nrest.try_into().unwrap();
                let c0 = _mm256_cmpeq_epi16(load_u16x16(nh0), v_first);
                let c1 = _mm256_cmpeq_epi16(load_u16x16(nh1), v_first);
                if _mm256_movemask_epi8(_mm256_and_si256(c0, c1)) as u32 != 0xFFFF_FFFF {
                    break;
                }
                skipped_chunks += 1;
            }
            return skipped_chunks;
        }
    }

    0
}

#[target_feature(enable = "avx2")]
pub(super) fn count_matching_shorts_avx2(src: &[u16], lut: &[u8; 65536]) -> usize {
    use crate::simd::load_u16x16;

    let (chunks, remainder) = src.as_chunks::<32>();
    let lut_0 = lut[0];
    let mut chunk_idx = 0;
    let mut count = 0usize;

    while chunk_idx < chunks.len() {
        let chunk = &chunks[chunk_idx];
        let (h0, rest) = chunk.split_first_chunk::<16>().unwrap();
        let h1: &[u16; 16] = rest.try_into().unwrap();

        let skipped = try_skip_ignored_uniform_run(chunks, chunk_idx, load_u16x16(h0), load_u16x16(h1), lut, lut_0);
        if skipped > 0 {
            chunk_idx += skipped;
            continue;
        }

        for &val in chunk {
            if lut[usize::from(val)] == 0 {
                count += 1;
            }
        }
        chunk_idx += 1;
    }

    count + super::scan::count_matching_shorts_scalar(remainder, lut)
}

#[target_feature(enable = "avx2")]
pub(super) fn scan_matching_shorts_avx2(
    src: &[u16],
    base_index: u64,
    lut: &[u8; 65536],
    out: &mut [i32],
) -> usize {
    use crate::simd::load_u16x16;

    let (chunks, remainder) = src.as_chunks::<32>();
    let max_out = out.len();
    let lut_0 = lut[0];
    let mut chunk_idx = 0;
    let mut written = 0usize;

    while chunk_idx < chunks.len() && written < max_out {
        let chunk = &chunks[chunk_idx];
        let (h0, rest) = chunk.split_first_chunk::<16>().unwrap();
        let h1: &[u16; 16] = rest.try_into().unwrap();

        let skipped = try_skip_ignored_uniform_run(chunks, chunk_idx, load_u16x16(h0), load_u16x16(h1), lut, lut_0);
        if skipped > 0 {
            chunk_idx += skipped;
            continue;
        }

        let i = chunk_idx * 32;
        for (k, &val) in chunk.iter().enumerate() {
            if lut[usize::from(val)] == 0 {
                if let Some(slot) = out.get_mut(written) {
                    *slot = (base_index + (i + k) as u64) as i32;
                    written += 1;
                } else {
                    break;
                }
            }
        }
        chunk_idx += 1;
    }

    if written < max_out && !remainder.is_empty() {
        let tail_start = chunks.len() * 32;
        written += scan_matching_shorts_scalar(
            remainder,
            base_index + tail_start as u64,
            lut,
            &mut out[written..],
        );
    }

    written
}
