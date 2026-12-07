use rayon::prelude::*;

use super::encode_batch::encode_chunk_group;
use super::frame::{self, CHUNK_HEADER_BYTES, COMPRESSION_ZLIB, MAX_CHUNK_SECTORS, SECTOR_BYTES};
use crate::ByteSliceDescriptor;
use crate::deflate::codec::{self, DeflateFormat};
use crate::deflate::{STATUS_INSUFFICIENT_SPACE, STATUS_INVALID_ARGUMENT};

pub const STATUS_CHUNK_TOO_LARGE: i64 = -5;
const BATCH_CHUNK_GROUP: usize = 16;

pub fn frame_bound(raw_length: usize) -> usize {
    frame::round_up(
        CHUNK_HEADER_BYTES + codec::deflate_bound(DeflateFormat::Zlib, raw_length),
        SECTOR_BYTES,
    )
}

pub(super) fn frame_into_slice(level: i32, raw: &[u8], slot: &mut [u8]) -> i64 {
    if slot.len() < CHUNK_HEADER_BYTES {
        return STATUS_INSUFFICIENT_SPACE;
    }

    let first_attempt = codec::deflate_into_slice(
        DeflateFormat::Zlib,
        level,
        raw,
        &mut slot[CHUNK_HEADER_BYTES..],
    );

    let compressed = match first_attempt {
        Some(len)
            if frame::round_up(CHUNK_HEADER_BYTES + len, SECTOR_BYTES) / SECTOR_BYTES
                <= MAX_CHUNK_SECTORS =>
        {
            len
        }
        _ if level == 1 => {
            let Some(len) = codec::deflate_into_slice_libdeflate(
                DeflateFormat::Zlib,
                1,
                raw,
                &mut slot[CHUNK_HEADER_BYTES..],
            ) else {
                return STATUS_INSUFFICIENT_SPACE;
            };
            len
        }
        Some(len) => len,
        None => return STATUS_INSUFFICIENT_SPACE,
    };

    let framed_length = CHUNK_HEADER_BYTES + compressed;
    let padded_length = frame::round_up(framed_length, SECTOR_BYTES);
    if padded_length / SECTOR_BYTES > MAX_CHUNK_SECTORS {
        return STATUS_CHUNK_TOO_LARGE;
    }
    if padded_length > slot.len() {
        return STATUS_INSUFFICIENT_SPACE;
    }

    let header = ((compressed + 1) as u32).to_be_bytes();
    slot[..4].copy_from_slice(&header);
    slot[4] = COMPRESSION_ZLIB;
    slot[framed_length..padded_length].fill(0);

    padded_length as i64
}

#[unsafe(no_mangle)]
pub extern "C" fn totem_anvil_frame_bound(raw_length: u64) -> i64 {
    frame_bound(raw_length as usize) as i64
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn totem_anvil_frame_chunk(
    level: i32,
    source: *const u8,
    source_length: u64,
    destination: *mut u8,
    destination_capacity: u64,
) -> i64 {
    if !codec::is_valid_level(level) || source.is_null() || destination.is_null() {
        return STATUS_INVALID_ARGUMENT;
    }

    let raw = match source_length {
        0 => &[][..],
        length => unsafe { core::slice::from_raw_parts(source, length as usize) },
    };
    let slot = match destination_capacity {
        0 => &mut [][..],
        capacity => unsafe { core::slice::from_raw_parts_mut(destination, capacity as usize) },
    };

    frame_into_slice(level, raw, slot)
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn totem_anvil_frame_chunks(
    level: i32,
    sources: *const ByteSliceDescriptor,
    count: u32,
    destination: *mut u8,
    destination_capacity: u64,
    sector_counts: *mut i32,
    parallel: u32,
) -> i64 {
    let count = count as usize;
    if count == 0 {
        return 0;
    }
    if !codec::is_valid_level(level)
        || sources.is_null()
        || !sources.is_aligned()
        || sector_counts.is_null()
        || !sector_counts.is_aligned()
    {
        return STATUS_INVALID_ARGUMENT;
    }

    let descriptors = unsafe { core::slice::from_raw_parts(sources, count) };
    let sector_counts = unsafe { core::slice::from_raw_parts_mut(sector_counts, count) };
    let mut raw_descriptors = Vec::with_capacity(count);
    for descriptor in descriptors {
        if descriptor.address == 0 {
            return STATUS_INVALID_ARGUMENT;
        }
        raw_descriptors.push((descriptor.address as usize, descriptor.length as usize));
    }

    let groups: Vec<Vec<u8>> = match parallel != 0 && count > 1 {
        true => crate::pool::install(|| {
            raw_descriptors
                .par_chunks(BATCH_CHUNK_GROUP)
                .zip(sector_counts.par_chunks_mut(BATCH_CHUNK_GROUP))
                .map(|(chunk_srcs, chunk_sectors)| encode_chunk_group(level, chunk_srcs, chunk_sectors))
                .collect()
        }),
        false => vec![encode_chunk_group(level, &raw_descriptors, sector_counts)],
    };

    let mut total_compact_bytes = 0usize;
    for group in &groups {
        total_compact_bytes = match total_compact_bytes.checked_add(group.len()) {
            Some(sum) => sum,
            None => return STATUS_INVALID_ARGUMENT,
        };
    }

    if total_compact_bytes > 0
        && (destination.is_null() || total_compact_bytes > destination_capacity as usize)
    {
        return -(total_compact_bytes as i64);
    }

    if total_compact_bytes > 0 {
        let dest_slice = unsafe { core::slice::from_raw_parts_mut(destination, total_compact_bytes) };
        let mut cursor = 0usize;
        for group in &groups {
            let end = cursor + group.len();
            dest_slice[cursor..end].copy_from_slice(group);
            cursor = end;
        }
    }

    total_compact_bytes as i64
}

#[cfg(test)]
#[path = "encode_tests.rs"]
mod tests;
