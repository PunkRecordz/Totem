use core::cell::RefCell;

use super::encode::frame_into_slice;
use super::frame::SECTOR_BYTES;

const INITIAL_SCRATCH_BYTES: usize = 256 * 1024;
const MAX_RETAINED_SCRATCH_BYTES: usize = 2 * 1024 * 1024;

thread_local! {
    static FRAME_SCRATCH: RefCell<Vec<u8>> = RefCell::new(Vec::with_capacity(INITIAL_SCRATCH_BYTES));
}

pub(super) fn encode_chunk_group(
    level: i32,
    raw_descriptors: &[(usize, usize)],
    sector_counts: &mut [i32],
) -> Vec<u8> {
    let mut compacted = Vec::with_capacity(raw_descriptors.len() * 16_384);

    FRAME_SCRATCH.with_borrow_mut(|scratch| {
        for (&(address, length), sector_slot) in raw_descriptors.iter().zip(sector_counts.iter_mut()) {
            let raw = match length {
                0 => &[][..],
                size => unsafe { core::slice::from_raw_parts(address as *const u8, size) },
            };
            let bound = super::encode::frame_bound(raw.len());
            if scratch.len() < bound {
                scratch.resize(bound, 0);
            }

            let status = frame_into_slice(level, raw, &mut scratch[..bound]);
            if status < 0 {
                *sector_slot = status as i32;
                continue;
            }

            let padded_length = status as usize;
            compacted.extend_from_slice(&scratch[..padded_length]);
            *sector_slot = (padded_length / SECTOR_BYTES) as i32;
        }

        if scratch.capacity() > MAX_RETAINED_SCRATCH_BYTES {
            *scratch = Vec::with_capacity(INITIAL_SCRATCH_BYTES);
        }
    });

    compacted
}
