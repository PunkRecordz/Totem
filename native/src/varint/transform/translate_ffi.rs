use std::sync::atomic::{AtomicBool, Ordering};

use rayon::prelude::*;

use super::translate::translate_varint_slice;
use super::{MAX_PARTITIONS, copy_unaligned_lut};

const NT_THRESHOLD_BYTES: usize = 16 * 1024 * 1024;

#[unsafe(no_mangle)]
pub unsafe extern "C" fn totem_varint_translate_parallel(
    source: *const u8,
    source_length: u64,
    lut: *const u16,
    byte_boundaries: *const u64,
    partition_sizes: *const u64,
    partition_count: u32,
    destination: *mut u8,
    destination_length: u64,
) -> i64 {
    let len = source_length as usize;
    let partitions = partition_count as usize;
    if len == 0 || partitions == 0 {
        return 0;
    }
    if source.is_null()
        || lut.is_null()
        || byte_boundaries.is_null()
        || partition_sizes.is_null()
        || destination.is_null()
        || partitions > MAX_PARTITIONS
    {
        return -1;
    }

    let source_slice = unsafe { core::slice::from_raw_parts(source, len) };
    let lut_owned;
    let lut_ref: &[u16; 65536] = if lut.is_aligned() {
        unsafe { &*(lut as *const [u16; 65536]) }
    } else {
        lut_owned = copy_unaligned_lut(lut);
        lut_owned.as_slice().try_into().unwrap()
    };

    let mut boundaries = [0usize; MAX_PARTITIONS + 1];
    let mut sizes = [0usize; MAX_PARTITIONS];
    let mut total_bytes = 0usize;

    boundaries[0] = unsafe { byte_boundaries.read_unaligned() } as usize;
    if boundaries[0] != 0 {
        return -1;
    }
    for index in 0..partitions {
        let next_b = unsafe { byte_boundaries.add(index + 1).read_unaligned() } as usize;
        if next_b < boundaries[index] || next_b > len {
            return -1;
        }
        boundaries[index + 1] = next_b;
        let part_bytes = unsafe { partition_sizes.add(index).read_unaligned() } as usize;
        sizes[index] = part_bytes;
        total_bytes = match total_bytes.checked_add(part_bytes) {
            Some(sum) => sum,
            None => return -1,
        };
    }

    if boundaries[partitions] != len || total_bytes > destination_length as usize {
        return -1;
    }

    let use_nt = total_bytes >= NT_THRESHOLD_BYTES;
    let dst_slice = unsafe { core::slice::from_raw_parts_mut(destination, total_bytes) };
    if partitions == 1 {
        return match translate_varint_slice(source_slice, lut_ref, dst_slice, use_nt) {
            Ok(written) => written as i64,
            Err(()) => -1,
        };
    }

    let mut dst_parts: Vec<&mut [u8]> = Vec::with_capacity(partitions);
    let mut rem_dst = dst_slice;
    for &part_size in &sizes[..partitions] {
        let (part, rest) = rem_dst.split_at_mut(part_size);
        dst_parts.push(part);
        rem_dst = rest;
    }

    let failed = AtomicBool::new(false);
    crate::pool::install(|| {
        dst_parts
            .into_par_iter()
            .enumerate()
            .for_each(|(index, dst_part)| {
                if failed.load(Ordering::Relaxed) {
                    return;
                }
                let start = boundaries[index];
                let end = boundaries[index + 1];
                if end <= start {
                    return;
                }
                if dst_part.is_empty() {
                    failed.store(true, Ordering::Relaxed);
                    return;
                }
                if translate_varint_slice(&source_slice[start..end], lut_ref, dst_part, use_nt).is_err() {
                    failed.store(true, Ordering::Relaxed);
                }
            });
    });

    if failed.load(Ordering::Relaxed) {
        return -1;
    }

    total_bytes as i64
}
