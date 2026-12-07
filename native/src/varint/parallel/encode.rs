use std::sync::atomic::{AtomicBool, Ordering};

use rayon::prelude::*;

use super::{MAX_PARTITIONS, NT_THRESHOLD_BYTES, PARALLEL_THRESHOLD_ELEMENTS};
use super::super::encode::{encode_shorts_varint, try_encode_shorts_varint_slice_with_nt};
use super::super::size::{varint_encoded_size, varint_encoded_size_slice};

fn copy_unaligned_u16(source: *const u16, count: usize) -> Vec<u16> {
    let mut aligned = vec![0u16; count];
    unsafe {
        core::ptr::copy_nonoverlapping(
            source as *const u8,
            aligned.as_mut_ptr() as *mut u8,
            count * core::mem::size_of::<u16>(),
        );
    }
    aligned
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn totem_varint_partition_sizes(
    source: *const u16,
    element_count: u64,
    out_partition_sizes: *mut u64,
    max_partitions: u32,
    out_partition_count: *mut u32,
    out_chunk_size: *mut u64,
) -> i64 {
    let count = element_count as usize;
    if count == 0 {
        if !out_partition_count.is_null() {
            unsafe { out_partition_count.write_unaligned(0) };
        }
        if !out_chunk_size.is_null() {
            unsafe { out_chunk_size.write_unaligned(0) };
        }
        return 0;
    }
    if source.is_null()
        || out_partition_sizes.is_null()
        || out_partition_count.is_null()
        || out_chunk_size.is_null()
        || max_partitions == 0
    {
        return -1;
    }

    let thread_count = crate::pool::bandwidth_worker_count()
        .clamp(1, MAX_PARTITIONS)
        .min(max_partitions as usize);

    if count < PARALLEL_THRESHOLD_ELEMENTS || thread_count <= 1 {
        let total_size = unsafe { varint_encoded_size(source, element_count) };
        unsafe {
            out_partition_sizes.write_unaligned(total_size);
            out_partition_count.write_unaligned(1);
            out_chunk_size.write_unaligned(element_count);
        }
        return total_size as i64;
    }

    let chunk_size = count.div_ceil(thread_count);
    let partition_count = count.div_ceil(chunk_size);
    let mut local_sizes = [0u64; MAX_PARTITIONS];

    if source.is_aligned() {
        let source_slice = unsafe { core::slice::from_raw_parts(source, count) };
        crate::pool::install(|| {
            source_slice
                .par_chunks(chunk_size)
                .zip(&mut local_sizes[..partition_count])
                .for_each(|(part_slice, size_slot)| {
                    *size_slot = varint_encoded_size_slice(part_slice);
                });
        });
    } else {
        let aligned_source = copy_unaligned_u16(source, count);
        crate::pool::install(|| {
            aligned_source
                .par_chunks(chunk_size)
                .zip(&mut local_sizes[..partition_count])
                .for_each(|(part_slice, size_slot)| {
                    *size_slot = varint_encoded_size_slice(part_slice);
                });
        });
    }

    let mut total_bytes = 0u64;
    for (partition_index, &partition_bytes) in local_sizes[..partition_count].iter().enumerate() {
        unsafe { out_partition_sizes.add(partition_index).write_unaligned(partition_bytes) };
        total_bytes = match total_bytes.checked_add(partition_bytes) {
            Some(sum) => sum,
            None => return -1,
        };
    }

    unsafe {
        out_partition_count.write_unaligned(partition_count as u32);
        out_chunk_size.write_unaligned(chunk_size as u64);
    }

    total_bytes as i64
}

fn encode_parallel_slices(
    source: &[u16],
    partition_sizes: &[usize],
    chunk_size: usize,
    destination: &mut [u8],
) -> bool {
    let use_nt = destination.len() >= NT_THRESHOLD_BYTES;
    let mut destination_parts: Vec<&mut [u8]> = Vec::with_capacity(partition_sizes.len());
    let mut remaining_destination = destination;
    for &partition_bytes in partition_sizes {
        let (part, rest) = remaining_destination.split_at_mut(partition_bytes);
        destination_parts.push(part);
        remaining_destination = rest;
    }

    let failed = AtomicBool::new(false);
    crate::pool::install(|| {
        source
            .par_chunks(chunk_size)
            .zip(destination_parts)
            .for_each(|(source_part, destination_part)| {
                if source_part.is_empty() || failed.load(Ordering::Relaxed) {
                    return;
                }
                if destination_part.is_empty()
                    || try_encode_shorts_varint_slice_with_nt(source_part, destination_part, use_nt).is_none()
                {
                    failed.store(true, Ordering::Relaxed);
                }
            });
    });

    !failed.load(Ordering::Relaxed)
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn totem_encode_shorts_varint_parallel(
    source: *const u16,
    element_count: u64,
    partition_sizes: *const u64,
    partition_count: u32,
    chunk_size: u64,
    destination: *mut u8,
    destination_length: u64,
) -> i64 {
    let count = element_count as usize;
    let partitions = partition_count as usize;
    let step = chunk_size as usize;
    if count == 0 || partitions == 0 {
        return 0;
    }
    if source.is_null()
        || partition_sizes.is_null()
        || destination.is_null()
        || step == 0
        || partitions > MAX_PARTITIONS
        || count.div_ceil(step) != partitions
    {
        return -1;
    }

    if partitions == 1 {
        let written = unsafe { encode_shorts_varint(source, element_count, destination, destination_length) };
        return if written == 0 { -1 } else { written as i64 };
    }

    let mut sizes = [0usize; MAX_PARTITIONS];
    let mut total_bytes = 0usize;
    for (partition_index, slot) in sizes[..partitions].iter_mut().enumerate() {
        let part_bytes = unsafe { partition_sizes.add(partition_index).read_unaligned() } as usize;
        *slot = part_bytes;
        total_bytes = match total_bytes.checked_add(part_bytes) {
            Some(sum) => sum,
            None => return -1,
        };
    }
    if total_bytes > destination_length as usize {
        return -1;
    }

    let destination_slice = unsafe { core::slice::from_raw_parts_mut(destination, total_bytes) };
    let ok = if source.is_aligned() {
        let source_slice = unsafe { core::slice::from_raw_parts(source, count) };
        encode_parallel_slices(source_slice, &sizes[..partitions], step, destination_slice)
    } else {
        let aligned_source = copy_unaligned_u16(source, count);
        encode_parallel_slices(&aligned_source, &sizes[..partitions], step, destination_slice)
    };

    if ok { total_bytes as i64 } else { -1 }
}
