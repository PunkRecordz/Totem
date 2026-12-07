use std::sync::atomic::{AtomicBool, Ordering};

use rayon::prelude::*;

use super::measure::measure_translated_varint_slice;
use super::{MAX_PARTITIONS, PARALLEL_THRESHOLD_BYTES, copy_unaligned_lut};
use super::super::partition::find_varint_boundaries_slice;

#[unsafe(no_mangle)]
pub unsafe extern "C" fn totem_varint_translate_partition_sizes(
    source: *const u8,
    source_length: u64,
    lut: *const u16,
    out_byte_boundaries: *mut u64,
    out_partition_sizes: *mut u64,
    max_partitions: u32,
    out_partition_count: *mut u32,
) -> i64 {
    let len = source_length as usize;
    if len == 0 {
        if !out_partition_count.is_null() {
            unsafe { out_partition_count.write_unaligned(0) };
        }
        return 0;
    }
    if source.is_null()
        || lut.is_null()
        || out_byte_boundaries.is_null()
        || out_partition_sizes.is_null()
        || out_partition_count.is_null()
        || max_partitions == 0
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

    let all_one_byte_stay_one_byte = lut_ref[..128].iter().all(|&value| value < 128);
    let thread_count = crate::pool::bandwidth_worker_count()
        .clamp(1, MAX_PARTITIONS)
        .min(max_partitions as usize);

    if len < PARALLEL_THRESHOLD_BYTES || thread_count <= 1 {
        let Ok(total) = measure_translated_varint_slice(source_slice, lut_ref, all_one_byte_stay_one_byte) else {
            return -1;
        };
        unsafe {
            out_byte_boundaries.write_unaligned(0);
            out_byte_boundaries.add(1).write_unaligned(len as u64);
            out_partition_sizes.write_unaligned(total as u64);
            out_partition_count.write_unaligned(1);
        }
        return total as i64;
    }

    let mut boundaries = [0u64; MAX_PARTITIONS + 1];
    find_varint_boundaries_slice(source_slice, thread_count, &mut boundaries);

    let mut local_sizes = [0u64; MAX_PARTITIONS];
    let failed = AtomicBool::new(false);

    crate::pool::install(|| {
        local_sizes[..thread_count]
            .par_iter_mut()
            .enumerate()
            .for_each(|(index, slot)| {
                if failed.load(Ordering::Relaxed) {
                    return;
                }
                let start = boundaries[index] as usize;
                let end = boundaries[index + 1] as usize;
                if end <= start {
                    *slot = 0;
                    return;
                }
                match measure_translated_varint_slice(
                    &source_slice[start..end],
                    lut_ref,
                    all_one_byte_stay_one_byte,
                ) {
                    Ok(bytes) => *slot = bytes as u64,
                    Err(()) => failed.store(true, Ordering::Relaxed),
                }
            });
    });

    if failed.load(Ordering::Relaxed) {
        return -1;
    }

    let mut total_bytes = 0u64;
    unsafe {
        out_byte_boundaries.write_unaligned(boundaries[0]);
    }
    for (index, &part_bytes) in local_sizes[..thread_count].iter().enumerate() {
        unsafe {
            out_byte_boundaries.add(index + 1).write_unaligned(boundaries[index + 1]);
            out_partition_sizes.add(index).write_unaligned(part_bytes);
        }
        total_bytes = match total_bytes.checked_add(part_bytes) {
            Some(sum) => sum,
            None => return -1,
        };
    }

    unsafe {
        out_partition_count.write_unaligned(thread_count as u32);
    }

    total_bytes as i64
}
