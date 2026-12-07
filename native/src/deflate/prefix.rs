use std::cell::RefCell;

use miniz_oxide::inflate::stream::{InflateState, inflate};
use miniz_oxide::{DataFormat, MZFlush, MZStatus};

use super::STATUS_INVALID_ARGUMENT;
use super::gzip_header::parse_prefix_header;

const DISCARD_WINDOW_BYTES: usize = 64 * 1024;

thread_local! {
    static TLS_PREFIX_STATE: RefCell<Option<Box<InflateState>>> = const { RefCell::new(None) };
    static TLS_DISCARD_WINDOW: RefCell<Vec<u8>> = RefCell::new(vec![0u8; DISCARD_WINDOW_BYTES]);
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn totem_inflate_prefix(
    source: *const u8,
    source_length: u64,
    start_offset: u64,
    destination: *mut u8,
    max_bytes_to_write: u64,
    initial_bytes_to_skip: u64,
) -> i64 {
    let max_write = max_bytes_to_write as usize;
    let source_len = source_length as usize;
    let mut member_start = start_offset as usize;
    if max_write == 0 || member_start >= source_len {
        return 0;
    }
    if source.is_null() || destination.is_null() {
        return STATUS_INVALID_ARGUMENT;
    }

    let source_slice = unsafe { core::slice::from_raw_parts(source, source_len) };
    let destination_slice = unsafe { core::slice::from_raw_parts_mut(destination, max_write) };
    let mut remaining_skip = initial_bytes_to_skip as usize;
    let mut total_written = 0usize;

    TLS_PREFIX_STATE.with_borrow_mut(|state_slot| {
        let state = state_slot.get_or_insert_with(|| InflateState::new_boxed(DataFormat::Raw));

        TLS_DISCARD_WINDOW.with_borrow_mut(|discard_window| {
            while total_written < max_write {
                let Some((rel_deflate_start, is_gzip)) = parse_prefix_header(&source_slice[member_start..]) else {
                    break;
                };

                let deflate_start = member_start + rel_deflate_start;
                state.reset(DataFormat::Raw);
                let (finished, consumed) = inflate_member_prefix(
                    state.as_mut(),
                    &source_slice[deflate_start..],
                    destination_slice,
                    &mut total_written,
                    &mut remaining_skip,
                    discard_window.as_mut_slice(),
                );

                if !finished || !is_gzip {
                    break;
                }

                let next_member = deflate_start + consumed + 8;
                if next_member <= member_start
                    || next_member + 18 > source_len
                    || source_slice[next_member] != 0x1F
                    || source_slice[next_member + 1] != 0x8B
                {
                    break;
                }

                member_start = next_member;
            }
        });
    });

    total_written as i64
}

fn inflate_member_prefix(
    state: &mut InflateState,
    compressed: &[u8],
    destination: &mut [u8],
    total_written: &mut usize,
    remaining_skip: &mut usize,
    discard_window: &mut [u8],
) -> (bool, usize) {
    let mut input_offset = 0usize;

    while (*remaining_skip > 0 || *total_written < destination.len()) && input_offset <= compressed.len() {
        let remaining_in = &compressed[input_offset..];
        let flush = if remaining_in.is_empty() { MZFlush::Finish } else { MZFlush::None };

        let result = if *remaining_skip > 0 {
            let skip_cap = (*remaining_skip).min(discard_window.len());
            let res = inflate(state, remaining_in, &mut discard_window[..skip_cap], flush);
            *remaining_skip -= res.bytes_written;
            res
        } else {
            let res = inflate(state, remaining_in, &mut destination[*total_written..], flush);
            *total_written += res.bytes_written;
            res
        };

        input_offset += result.bytes_consumed;

        match result.status {
            Ok(MZStatus::StreamEnd) => return (true, input_offset),
            Ok(MZStatus::NeedDict) | Err(_) => return (false, input_offset),
            Ok(MZStatus::Ok) => {
                if result.bytes_consumed == 0 && result.bytes_written == 0 {
                    return (false, input_offset);
                }
            }
        }
    }

    (false, input_offset)
}
