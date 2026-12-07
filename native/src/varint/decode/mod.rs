#[cfg(target_arch = "x86_64")]
mod avx2;
#[cfg(target_arch = "x86_64")]
mod avx2_mixed;

use super::decode_swar::{decode_single, decode_varint_shorts_swar};
#[cfg(target_arch = "x86_64")]
use super::decode_swar::decode_varint_shorts_swar_4;

const NT_THRESHOLD_BYTES: usize = 16 * 1024 * 1024;

#[unsafe(no_mangle)]
pub unsafe extern "C" fn decode_varint_shorts(
    src_ptr: *const u8,
    src_len: u64,
    dest_ptr: *mut u16,
    expected_size: u32,
) -> i64 {
    let expected_count = expected_size as usize;
    if expected_count == 0 {
        return 0;
    }
    if src_ptr.is_null() || dest_ptr.is_null() {
        return -1;
    }

    let source = unsafe { core::slice::from_raw_parts(src_ptr, src_len as usize) };
    if !dest_ptr.is_aligned() {
        let mut aligned_destination = vec![0u16; expected_count];
        let status = decode_varint_shorts_slice(source, &mut aligned_destination);
        if status >= 0 {
            unsafe {
                core::ptr::copy_nonoverlapping(
                    aligned_destination.as_ptr() as *const u8,
                    dest_ptr as *mut u8,
                    expected_count * core::mem::size_of::<u16>(),
                );
            }
        }
        return status;
    }

    let destination = unsafe { core::slice::from_raw_parts_mut(dest_ptr, expected_count) };
    let use_nt = expected_count.saturating_mul(2) >= NT_THRESHOLD_BYTES;
    decode_varint_shorts_slice_with_nt(source, destination, use_nt)
}

pub(crate) fn decode_varint_shorts_slice(source: &[u8], destination: &mut [u16]) -> i64 {
    decode_varint_shorts_slice_with_nt(source, destination, false)
}

pub(crate) fn decode_varint_shorts_slice_with_nt(
    source: &[u8],
    destination: &mut [u16],
    use_nt: bool,
) -> i64 {
    #[cfg(target_arch = "x86_64")]
    let (mut source_offset, mut destination_offset) = if is_x86_feature_detected!("avx2") {
        let (simd_source, simd_destination) =
            unsafe { avx2::decode_varint_shorts_avx2(source, destination, 0, 0, use_nt) };
        decode_varint_shorts_swar_4(source, destination, simd_source, simd_destination)
    } else {
        decode_varint_shorts_swar(source, destination, 0, 0)
    };

    #[cfg(not(target_arch = "x86_64"))]
    let (mut source_offset, mut destination_offset) = {
        let _ = use_nt;
        decode_varint_shorts_swar(source, destination, 0, 0)
    };

    while source_offset < source.len() && destination_offset < destination.len() {
        match decode_single(source, &mut source_offset) {
            Some(value) => {
                destination[destination_offset] = value;
                destination_offset += 1;
            }
            None => return -1,
        }
    }

    if destination_offset < destination.len() {
        return -2;
    }

    source_offset as i64
}

pub(crate) fn decode_varint_tile(source: &[u8], tile: &mut [u16]) -> Result<(usize, usize), ()> {
    if source.is_empty() || tile.is_empty() {
        return Ok((0, 0));
    }

    #[cfg(target_arch = "x86_64")]
    let (mut source_offset, mut destination_offset) = if is_x86_feature_detected!("avx2") {
        let (simd_source, simd_destination) =
            unsafe { avx2::decode_varint_shorts_avx2(source, tile, 0, 0, false) };
        decode_varint_shorts_swar_4(source, tile, simd_source, simd_destination)
    } else {
        decode_varint_shorts_swar(source, tile, 0, 0)
    };

    #[cfg(not(target_arch = "x86_64"))]
    let (mut source_offset, mut destination_offset) =
        decode_varint_shorts_swar(source, tile, 0, 0);

    while source_offset < source.len() && destination_offset < tile.len() {
        match decode_single(source, &mut source_offset) {
            Some(value) => {
                tile[destination_offset] = value;
                destination_offset += 1;
            }
            None => return Err(()),
        }
    }

    Ok((source_offset, destination_offset))
}
