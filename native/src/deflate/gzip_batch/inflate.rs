use std::sync::atomic::{AtomicBool, Ordering};

use rayon::prelude::*;

use super::super::codec::{self, DeflateFormat};
use super::super::{STATUS_BAD_DATA, STATUS_INSUFFICIENT_SPACE, STATUS_INVALID_ARGUMENT};

#[unsafe(no_mangle)]
pub unsafe extern "C" fn totem_gzip_inflate_members(
    source: *const u8,
    source_length: u64,
    member_offsets: *const i64,
    member_count: u32,
    destination: *mut u8,
    destination_length: u64,
) -> i64 {
    let count = member_count as usize;
    let source_bytes = source_length as usize;
    let destination_bytes = destination_length as usize;

    if count == 0
        || source.is_null()
        || member_offsets.is_null()
        || !member_offsets.is_aligned()
        || (destination.is_null() && destination_bytes > 0)
    {
        return STATUS_INVALID_ARGUMENT;
    }

    let source_slice = unsafe { core::slice::from_raw_parts(source, source_bytes) };
    let offsets = unsafe { core::slice::from_raw_parts(member_offsets, count) };
    if offsets[0] != 0 {
        return STATUS_BAD_DATA;
    }

    let mut member_ranges = Vec::with_capacity(count);
    let mut current_destination_offset = 0usize;

    for (index, &raw_start) in offsets.iter().enumerate() {
        if raw_start < 0 {
            return STATUS_BAD_DATA;
        }
        let start = raw_start as usize;
        let end = if index + 1 < count {
            let next_raw = offsets[index + 1];
            if next_raw < 0 {
                return STATUS_BAD_DATA;
            }
            next_raw as usize
        } else {
            source_bytes
        };

        if start >= end || end > source_bytes || end - start < 18 {
            return STATUS_BAD_DATA;
        }

        let trailer: [u8; 4] = source_slice[end - 4..end].try_into().unwrap();
        let member_uncompressed_length = u32::from_le_bytes(trailer) as usize;
        let Some(next_destination_offset) = current_destination_offset.checked_add(member_uncompressed_length) else {
            return STATUS_INSUFFICIENT_SPACE;
        };
        if next_destination_offset > destination_bytes {
            return STATUS_INSUFFICIENT_SPACE;
        }

        member_ranges.push((start, end, member_uncompressed_length));
        current_destination_offset = next_destination_offset;
    }

    if current_destination_offset != destination_bytes {
        return STATUS_BAD_DATA;
    }

    let destination_slice = match destination_bytes {
        0 => &mut [][..],
        length => unsafe { core::slice::from_raw_parts_mut(destination, length) },
    };

    let mut work_items: Vec<(&[u8], &mut [u8])> = Vec::with_capacity(count);
    let mut remaining_destination = destination_slice;
    for &(start, end, expected_length) in &member_ranges {
        let (member_destination, rest) = remaining_destination.split_at_mut(expected_length);
        remaining_destination = rest;
        work_items.push((&source_slice[start..end], member_destination));
    }

    let failed = AtomicBool::new(false);

    crate::pool::install(|| {
        work_items.into_par_iter().for_each(|(member_bytes, member_destination)| {
            if failed.load(Ordering::Relaxed) {
                return;
            }
            let expected_length = member_destination.len();
            match codec::inflate_into_slice_ex(DeflateFormat::Gzip, member_bytes, member_destination) {
                Ok((consumed, produced)) if consumed == member_bytes.len() && produced == expected_length => {}
                _ => failed.store(true, Ordering::Relaxed),
            }
        });
    });

    if failed.load(Ordering::Relaxed) {
        return STATUS_BAD_DATA;
    }

    destination_bytes as i64
}
