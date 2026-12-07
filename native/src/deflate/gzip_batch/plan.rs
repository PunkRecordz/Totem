use super::super::codec::{self, DeflateFormat};
use super::super::STATUS_INVALID_ARGUMENT;
use crate::ByteSliceDescriptor;

const PARALLEL_THRESHOLD_BYTES: usize = 256 * 1024;
const MIN_CHUNK_SIZE_BYTES: usize = 128 * 1024;
const MAX_CHUNK_SIZE_BYTES: usize = 4 * 1024 * 1024;

#[derive(Clone, Copy)]
pub(super) struct PlannedChunk {
    pub(super) address: usize,
    pub(super) length: usize,
    pub(super) staging_bound: usize,
}

pub(super) fn plan_slice_chunks(
    slices: &[ByteSliceDescriptor],
    parallelism: usize,
) -> Result<(Vec<PlannedChunk>, usize), i64> {
    let mut planned_chunks = Vec::with_capacity(slices.len().saturating_mul(2).max(16));
    let mut current_staging_offset = 0usize;

    for descriptor in slices {
        let slice_length = descriptor.length as usize;
        if slice_length == 0 {
            continue;
        }
        if descriptor.address == 0 {
            return Err(STATUS_INVALID_ARGUMENT);
        }

        let base_address = descriptor.address as usize;
        let mut overflowed = false;

        for_each_part(slice_length, parallelism, |part_offset, part_length| {
            if overflowed {
                return;
            }
            let bound = codec::deflate_bound(DeflateFormat::Gzip, part_length);
            let Some(next_offset) = current_staging_offset.checked_add(bound) else {
                overflowed = true;
                return;
            };
            planned_chunks.push(PlannedChunk {
                address: base_address + part_offset,
                length: part_length,
                staging_bound: bound,
            });
            current_staging_offset = next_offset;
        });

        if overflowed {
            return Err(STATUS_INVALID_ARGUMENT);
        }
    }

    Ok((planned_chunks, current_staging_offset))
}

#[inline]
fn for_each_part(slice_length: usize, parallelism: usize, mut action: impl FnMut(usize, usize)) {
    if slice_length == 0 {
        return;
    }
    if slice_length < PARALLEL_THRESHOLD_BYTES || parallelism <= 1 {
        action(0, slice_length);
        return;
    }

    let max_allowed = MAX_CHUNK_SIZE_BYTES.max(slice_length.div_ceil(512));
    let ideal = (slice_length / (parallelism * 2)).clamp(MIN_CHUNK_SIZE_BYTES, max_allowed);
    let partition_count = slice_length.div_ceil(ideal).max(1);
    let chunk_size = slice_length.div_ceil(partition_count);
    for chunk_index in 0..partition_count {
        let start = chunk_index * chunk_size;
        let length = chunk_size.min(slice_length.saturating_sub(start));
        if length > 0 {
            action(start, length);
        }
    }
}
