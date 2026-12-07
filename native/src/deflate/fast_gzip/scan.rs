#[inline(always)]
pub(super) fn load_u32_le(slice: &[u8], offset: usize) -> u32 {
    u32::from_le_bytes(slice[offset..offset + 4].try_into().unwrap())
}

#[inline(always)]
pub(super) fn load_u64_le(slice: &[u8], offset: usize) -> u64 {
    u64::from_le_bytes(slice[offset..offset + 8].try_into().unwrap())
}

#[cfg(target_arch = "x86_64")]
#[target_feature(enable = "avx2,bmi1")]
fn count_run_len_avx2(slice: &[u8], target: u8) -> usize {
    use crate::simd::load_u8x32;
    use core::arch::x86_64::*;

    let splat = _mm256_set1_epi8(target as i8);
    let mut offset = 0usize;
    let len = slice.len();

    while offset + 32 <= len {
        let chunk = slice[offset..offset + 32].first_chunk::<32>().unwrap();
        let cmp = _mm256_cmpeq_epi8(load_u8x32(chunk), splat);
        let mask = _mm256_movemask_epi8(cmp) as u32;
        if mask != 0xFFFF_FFFF {
            return offset + (!mask).trailing_zeros() as usize;
        }
        offset += 32;
    }

    while offset < len && slice[offset] == target {
        offset += 1;
    }
    offset
}

#[inline(always)]
pub(super) fn count_run_len(slice: &[u8], target: u8) -> usize {
    #[cfg(target_arch = "x86_64")]
    if slice.len() >= 32
        && is_x86_feature_detected!("avx2")
        && is_x86_feature_detected!("bmi1")
    {
        return unsafe { count_run_len_avx2(slice, target) };
    }

    let mut offset = 0usize;
    while offset + 8 <= slice.len() {
        let word = load_u64_le(slice, offset);
        let splat = u64::from_ne_bytes([target; 8]);
        let diff = word ^ splat;
        if diff != 0 {
            return offset + (diff.trailing_zeros() as usize >> 3);
        }
        offset += 8;
    }
    while offset < slice.len() && slice[offset] == target {
        offset += 1;
    }
    offset
}

#[inline(always)]
pub(super) fn extend_match(source: &[u8], cand: usize, pos: usize, max_len: usize) -> usize {
    let mut matched = 4usize;
    while matched + 8 <= max_len {
        let a = load_u64_le(source, cand + matched);
        let b = load_u64_le(source, pos + matched);
        let diff = a ^ b;
        if diff != 0 {
            return matched + (diff.trailing_zeros() as usize >> 3);
        }
        matched += 8;
    }
    while matched < max_len && source[cand + matched] == source[pos + matched] {
        matched += 1;
    }
    matched
}
