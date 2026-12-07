use std::sync::atomic::{AtomicI64, Ordering};

use rayon::prelude::*;

use super::single_byte::try_decode_all_single_byte_parallel;
use super::{MAX_PARTITIONS, NT_THRESHOLD_BYTES, PARALLEL_THRESHOLD_ELEMENTS};
use super::super::decode::{decode_varint_shorts, decode_varint_shorts_slice_with_nt};
use super::super::partition::{count_varint_terminals_slice, find_varint_boundaries_slice};

fn decode_parallel_slices(source: &[u8], destination: &mut [u16], thread_count: usize) -> i64 {
    let expected_count = destination.len();
    let use_nt = expected_count.saturating_mul(2) >= NT_THRESHOLD_BYTES;

    if let Some(decoded_bytes) = try_decode_all_single_byte_parallel(source, destination, thread_count, use_nt) {
        return decoded_bytes;
    }

    let mut byte_boundaries = [0u64; MAX_PARTITIONS + 1];
    find_varint_boundaries_slice(source, thread_count, &mut byte_boundaries);

    let mut terminal_counts = [0usize; MAX_PARTITIONS];
    crate::pool::install(|| {
        terminal_counts[..thread_count].par_iter_mut().enumerate().for_each(|(idx, slot)| {
            let (start, end) = (byte_boundaries[idx] as usize, byte_boundaries[idx + 1] as usize);
            if end > start {
                *slot = count_varint_terminals_slice(&source[start..end]);
            }
        });
    });

    let mut assigned_counts = [0usize; MAX_PARTITIONS];
    let mut total_decoded = 0usize;
    for (assigned_slot, &terminals) in assigned_counts[..thread_count].iter_mut().zip(&terminal_counts[..thread_count]) {
        let assigned = terminals.min(expected_count.saturating_sub(total_decoded));
        *assigned_slot = assigned;
        total_decoded += assigned;
    }
    if total_decoded < expected_count {
        return -2;
    }

    let mut destination_parts: Vec<&mut [u16]> = Vec::with_capacity(thread_count);
    let mut remaining_destination = destination;
    for &assigned_count in &assigned_counts[..thread_count] {
        let (part, rest) = remaining_destination.split_at_mut(assigned_count);
        destination_parts.push(part);
        remaining_destination = rest;
    }

    let error_code = AtomicI64::new(0);
    let mut consumed_per_partition = [0u64; MAX_PARTITIONS];

    crate::pool::install(|| {
        destination_parts
            .into_par_iter()
            .zip(&mut consumed_per_partition[..thread_count])
            .enumerate()
            .for_each(|(idx, (destination_part, consumed_slot))| {
                if destination_part.is_empty() || error_code.load(Ordering::Relaxed) < 0 {
                    return;
                }
                let status = decode_varint_shorts_slice_with_nt(
                    &source[byte_boundaries[idx] as usize..byte_boundaries[idx + 1] as usize],
                    destination_part,
                    use_nt,
                );
                if status < 0 {
                    let _ = error_code.compare_exchange(0, status, Ordering::Relaxed, Ordering::Relaxed);
                } else {
                    *consumed_slot = status as u64;
                }
            });
    });

    let recorded_error = error_code.load(Ordering::Relaxed);
    if recorded_error < 0 {
        return recorded_error;
    }

    let mut last_active = 0usize;
    for (idx, &count) in assigned_counts[..thread_count].iter().enumerate() {
        if count > 0 {
            last_active = idx;
        }
    }

    (byte_boundaries[last_active] + consumed_per_partition[last_active]) as i64
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn totem_decode_varint_shorts_parallel(
    source: *const u8,
    source_length: u64,
    destination: *mut u16,
    expected_length: u32,
) -> i64 {
    let expected_count = expected_length as usize;
    let byte_length = source_length as usize;
    if expected_count == 0 {
        return 0;
    }
    if source.is_null() || destination.is_null() {
        return -1;
    }

    let thread_count = crate::pool::bandwidth_worker_count().clamp(1, MAX_PARTITIONS);
    if expected_count < PARALLEL_THRESHOLD_ELEMENTS || byte_length < PARALLEL_THRESHOLD_ELEMENTS || thread_count <= 1 {
        return unsafe { decode_varint_shorts(source, source_length, destination, expected_length) };
    }

    let source_slice = unsafe { core::slice::from_raw_parts(source, byte_length) };
    if !destination.is_aligned() {
        let mut aligned_destination = vec![0u16; expected_count];
        let status = decode_parallel_slices(source_slice, &mut aligned_destination, thread_count);
        if status >= 0 {
            unsafe {
                core::ptr::copy_nonoverlapping(
                    aligned_destination.as_ptr() as *const u8,
                    destination as *mut u8,
                    expected_count * core::mem::size_of::<u16>(),
                );
            }
        }
        return status;
    }

    let destination_slice = unsafe { core::slice::from_raw_parts_mut(destination, expected_count) };
    decode_parallel_slices(source_slice, destination_slice, thread_count)
}
