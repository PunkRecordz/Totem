use std::cell::RefCell;

use rayon::prelude::*;

use super::plan::{PlannedChunk, plan_slice_chunks};
use super::super::codec::{self, DeflateFormat};
use super::super::{STATUS_INSUFFICIENT_SPACE, STATUS_INVALID_ARGUMENT};
use crate::ByteSliceDescriptor;

thread_local! {
    static WORKER_COMPRESS_SCRATCH: RefCell<Vec<u8>> = const { RefCell::new(Vec::new()) };
    static TLS_GZIP_RESULT: RefCell<Vec<u8>> = const { RefCell::new(Vec::new()) };
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn totem_gzip_compress_slices_tls(
    level: i32,
    descriptors: *const ByteSliceDescriptor,
    slice_count: u32,
    out_address: *mut u64,
) -> i64 {
    if !codec::is_valid_level(level) || out_address.is_null() {
        return STATUS_INVALID_ARGUMENT;
    }
    if slice_count == 0 {
        unsafe { out_address.write_unaligned(0) };
        return 0;
    }
    if descriptors.is_null() || !descriptors.is_aligned() {
        return STATUS_INVALID_ARGUMENT;
    }

    let slices = unsafe { core::slice::from_raw_parts(descriptors, slice_count as usize) };
    let parallelism = crate::pool::worker_count().max(1);
    let (planned_chunks, _) = match plan_slice_chunks(slices, parallelism) {
        Ok(planned) => planned,
        Err(status) => return status,
    };

    if planned_chunks.is_empty() {
        unsafe { out_address.write_unaligned(0) };
        return 0;
    }

    if planned_chunks.len() == 1 {
        return compress_single_tls(level, planned_chunks[0], out_address);
    }

    let compressed_chunks: Vec<Option<Vec<u8>>> = crate::pool::install(|| {
        planned_chunks
            .par_iter()
            .map(|chunk| {
                let source_slice =
                    unsafe { core::slice::from_raw_parts(chunk.address as *const u8, chunk.length) };
                let bound = chunk.staging_bound;
                WORKER_COMPRESS_SCRATCH.with_borrow_mut(|scratch| {
                    if scratch.len() < bound {
                        scratch.resize(bound, 0);
                    }
                    codec::deflate_into_slice(DeflateFormat::Gzip, level, source_slice, &mut scratch[..bound])
                        .map(|produced| scratch[..produced].to_vec())
                })
            })
            .collect()
    });

    let mut total_bytes = 0usize;
    for maybe_chunk in &compressed_chunks {
        let Some(chunk_bytes) = maybe_chunk.as_ref() else {
            return STATUS_INSUFFICIENT_SPACE;
        };
        total_bytes = match total_bytes.checked_add(chunk_bytes.len()) {
            Some(sum) => sum,
            None => return STATUS_INVALID_ARGUMENT,
        };
    }

    let result_ptr = TLS_GZIP_RESULT.with_borrow_mut(|result| {
        result.clear();
        result.reserve(total_bytes);
        for chunk_bytes in compressed_chunks.into_iter().flatten() {
            result.extend_from_slice(&chunk_bytes);
        }
        result.as_ptr() as u64
    });

    unsafe { out_address.write_unaligned(result_ptr) };
    total_bytes as i64
}

fn compress_single_tls(level: i32, chunk: PlannedChunk, out_address: *mut u64) -> i64 {
    let source_slice = unsafe { core::slice::from_raw_parts(chunk.address as *const u8, chunk.length) };
    let bound = chunk.staging_bound;
    let mut result_ptr = 0u64;
    let produced = TLS_GZIP_RESULT.with_borrow_mut(|result| {
        if result.len() < bound {
            result.resize(bound, 0);
        }
        let written = codec::deflate_into_slice(DeflateFormat::Gzip, level, source_slice, &mut result[..bound]);
        if let Some(bytes) = written {
            result_ptr = result.as_ptr() as u64;
            Some(bytes)
        } else {
            None
        }
    });

    match produced {
        Some(bytes) => {
            unsafe { out_address.write_unaligned(result_ptr) };
            bytes as i64
        }
        None => STATUS_INSUFFICIENT_SPACE,
    }
}

#[unsafe(no_mangle)]
pub extern "C" fn totem_gzip_trim_tls_result(max_retain_bytes: u64) {
    let max_retain = max_retain_bytes as usize;
    TLS_GZIP_RESULT.with_borrow_mut(|result| {
        result.clear();
        if result.capacity() > max_retain {
            result.shrink_to(max_retain);
        }
    });
}
