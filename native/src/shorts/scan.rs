/// Counts how many shorts in `src[0..len]` have `ignore_lut[short] == 0`.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn count_matching_shorts(
    src_ptr: *const u16,
    len: u64,
    ignore_lut_ptr: *const u8,
) -> u64 {
    if src_ptr.is_null() || len == 0 || ignore_lut_ptr.is_null() {
        return 0;
    }

    let src = unsafe { core::slice::from_raw_parts(src_ptr, len as usize) };
    let lut = unsafe { &*(ignore_lut_ptr as *const [u8; 65536]) };

    #[cfg(target_arch = "x86_64")]
    if is_x86_feature_detected!("avx2") {
        return unsafe { super::scan_avx2::count_matching_shorts_avx2(src, lut) } as u64;
    }

    count_matching_shorts_scalar(src, lut) as u64
}

pub(super) fn count_matching_shorts_scalar(src: &[u16], lut: &[u8; 65536]) -> usize {
    let mut count = 0usize;
    for &val in src {
        if lut[usize::from(val)] == 0 {
            count += 1;
        }
    }
    count
}

/// Scans matching shorts and writes their indices (`base_index + i`) into `out_indices`.
/// Returns the number of indices written (up to `max_out`).
#[unsafe(no_mangle)]
pub unsafe extern "C" fn scan_matching_shorts(
    src_ptr: *const u16,
    len: u64,
    base_index: u64,
    ignore_lut_ptr: *const u8,
    out_indices: *mut i32,
    max_out: u64,
) -> u64 {
    if src_ptr.is_null()
        || len == 0
        || ignore_lut_ptr.is_null()
        || out_indices.is_null()
        || max_out == 0
    {
        return 0;
    }

    let src = unsafe { core::slice::from_raw_parts(src_ptr, len as usize) };
    let lut = unsafe { &*(ignore_lut_ptr as *const [u8; 65536]) };
    let out = unsafe { core::slice::from_raw_parts_mut(out_indices, max_out as usize) };

    #[cfg(target_arch = "x86_64")]
    if is_x86_feature_detected!("avx2") {
        return unsafe { super::scan_avx2::scan_matching_shorts_avx2(src, base_index, lut, out) } as u64;
    }

    scan_matching_shorts_scalar(src, base_index, lut, out) as u64
}

pub(super) fn scan_matching_shorts_scalar(
    src: &[u16],
    base_index: u64,
    lut: &[u8; 65536],
    out: &mut [i32],
) -> usize {
    let mut written = 0usize;
    let max_out = out.len();
    for (i, &val) in src.iter().enumerate() {
        if written >= max_out {
            break;
        }
        if lut[usize::from(val)] == 0 {
            out[written] = (base_index + i as u64) as i32;
            written += 1;
        }
    }
    written
}
