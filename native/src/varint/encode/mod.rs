#[cfg(target_arch = "x86_64")]
mod avx2;
#[cfg(target_arch = "x86_64")]
mod avx2_mixed;

use super::encode_swar::{
    encode_parallel_4, encode_parallel_4_two_bytes, encode_single, encode_single_branchless,
};

const NT_THRESHOLD_BYTES: usize = 16 * 1024 * 1024;

#[unsafe(no_mangle)]
pub unsafe extern "C" fn encode_shorts_varint(
    src_ptr: *const u16,
    src_len: u64,
    dest_ptr: *mut u8,
    dest_len: u64,
) -> u64 {
    if src_ptr.is_null() || dest_ptr.is_null() || src_len == 0 || dest_len == 0 {
        return 0;
    }

    let element_count = src_len as usize;
    let destination = unsafe { core::slice::from_raw_parts_mut(dest_ptr, dest_len as usize) };
    let use_nt = (dest_len as usize) >= NT_THRESHOLD_BYTES;
    if !src_ptr.is_aligned() {
        let mut aligned_source = vec![0u16; element_count];
        unsafe {
            core::ptr::copy_nonoverlapping(
                src_ptr as *const u8,
                aligned_source.as_mut_ptr() as *mut u8,
                element_count * core::mem::size_of::<u16>(),
            );
        }
        return try_encode_shorts_varint_slice_with_nt(&aligned_source, destination, use_nt)
            .unwrap_or(0);
    }

    let source = unsafe { core::slice::from_raw_parts(src_ptr, element_count) };
    try_encode_shorts_varint_slice_with_nt(source, destination, use_nt).unwrap_or(0)
}

pub(crate) fn try_encode_shorts_varint_slice_with_nt(
    source: &[u16],
    destination: &mut [u8],
    use_nt: bool,
) -> Option<u64> {
    #[cfg(target_arch = "x86_64")]
    let (mut source_offset, mut destination_offset) = if is_x86_feature_detected!("avx2") {
        unsafe { avx2::encode_shorts_varint_avx2(source, destination, 0, 0, use_nt) }
    } else {
        (0, 0)
    };

    #[cfg(not(target_arch = "x86_64"))]
    let (mut source_offset, mut destination_offset) = {
        let _ = use_nt;
        (0usize, 0usize)
    };

    let safe_end = source.len().saturating_sub(4);
    while source_offset < safe_end {
        if source_offset + 4 <= safe_end {
            if let Some((new_source, new_destination)) =
                encode_parallel_4(source, source_offset, destination, destination_offset)
            {
                source_offset = new_source;
                destination_offset = new_destination;
                continue;
            }
            if let Some((new_source, new_destination)) =
                encode_parallel_4_two_bytes(source, source_offset, destination, destination_offset)
            {
                source_offset = new_source;
                destination_offset = new_destination;
                continue;
            }
        }
        let value = source[source_offset];
        source_offset += 1;
        destination_offset = encode_single_branchless(value, destination, destination_offset)?;
    }

    for &value in &source[source_offset..] {
        if !encode_single(value, destination, &mut destination_offset) {
            return None;
        }
    }

    Some(destination_offset as u64)
}
