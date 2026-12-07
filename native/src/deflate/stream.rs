use std::cell::RefCell;

use miniz_oxide::inflate::stream::{InflateState, inflate};
use miniz_oxide::{DataFormat, MZFlush, MZStatus};

use super::codec::DeflateFormat;
use super::crc32;
use super::gzip_header::parse_gzip_header_strict;
use super::{STATUS_BAD_DATA, STATUS_INVALID_ARGUMENT};

const STREAM_WINDOW_BYTES: usize = 64 * 1024;
const INITIAL_OUTPUT_RESERVE_BYTES: usize = 64 * 1024;
const MAX_INITIAL_RESERVE_BYTES: usize = 64 * 1024 * 1024;
const MAX_ERROR_RETAIN_BYTES: usize = 64 * 1024;

fn shrink_tls_buffer(buffer: &mut Vec<u8>, max_retain: usize) {
    buffer.clear();
    if buffer.capacity() > max_retain {
        buffer.shrink_to(max_retain);
    }
}

thread_local! {
    static TLS_INFLATE_RESULT: RefCell<Vec<u8>> = const { RefCell::new(Vec::new()) };
    static TLS_INFLATE_STATE: RefCell<Option<Box<InflateState>>> = const { RefCell::new(None) };
    static TLS_STREAM_WINDOW: RefCell<Vec<u8>> = RefCell::new(vec![0u8; STREAM_WINDOW_BYTES]);
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn totem_inflate_stream_tls(
    format: u32,
    source: *const u8,
    source_length: u64,
    out_address: *mut u64,
) -> i64 {
    let Some(format) = DeflateFormat::from_code(format) else {
        return STATUS_INVALID_ARGUMENT;
    };
    if out_address.is_null() || (source.is_null() && source_length != 0) {
        return STATUS_INVALID_ARGUMENT;
    }

    let source_bytes = match source_length {
        0 => &[][..],
        length => unsafe { core::slice::from_raw_parts(source, length as usize) },
    };

    match format {
        DeflateFormat::Zlib if source_bytes.len() < 2 => return STATUS_BAD_DATA,
        DeflateFormat::Gzip if source_bytes.len() < 18 => return STATUS_BAD_DATA,
        _ => {}
    }

    TLS_INFLATE_RESULT.with_borrow_mut(|output| {
        output.clear();
        let initial_cap = source_bytes
            .len()
            .saturating_mul(4)
            .clamp(INITIAL_OUTPUT_RESERVE_BYTES, MAX_INITIAL_RESERVE_BYTES);
        if output.capacity() < initial_cap && output.try_reserve(initial_cap).is_err() {
            shrink_tls_buffer(output, MAX_ERROR_RETAIN_BYTES);
            return STATUS_BAD_DATA;
        }

        let inflate_result = match format {
            DeflateFormat::Raw => inflate_single(source_bytes, DataFormat::Raw, output),
            DeflateFormat::Zlib => inflate_single(source_bytes, DataFormat::Zlib, output),
            DeflateFormat::Gzip => inflate_gzip_members(source_bytes, output),
        };

        match inflate_result {
            Ok(()) => {
                let result_ptr = if output.is_empty() { 0u64 } else { output.as_ptr() as u64 };
                unsafe { out_address.write_unaligned(result_ptr) };
                output.len() as i64
            }
            Err(()) => {
                shrink_tls_buffer(output, MAX_ERROR_RETAIN_BYTES);
                STATUS_BAD_DATA
            }
        }
    })
}

#[unsafe(no_mangle)]
pub extern "C" fn totem_inflate_trim_tls_result(max_retain_bytes: u64) {
    let max_retain = max_retain_bytes as usize;
    TLS_INFLATE_RESULT.with_borrow_mut(|result| shrink_tls_buffer(result, max_retain));
}

#[cfg(test)]
pub(super) fn tls_result_capacity_bytes() -> usize {
    TLS_INFLATE_RESULT.with_borrow(|result| result.capacity())
}

fn inflate_single(source: &[u8], format: DataFormat, output: &mut Vec<u8>) -> Result<(), ()> {
    let _ = inflate_member(source, format, output, false)?;
    Ok(())
}

fn inflate_gzip_members(source: &[u8], output: &mut Vec<u8>) -> Result<(), ()> {
    let mut member_start = 0usize;

    while member_start < source.len() {
        let deflate_rel = parse_gzip_header_strict(&source[member_start..])?;
        let deflate_start = member_start + deflate_rel;
        let (consumed, member_written, actual_crc) =
            inflate_member(&source[deflate_start..], DataFormat::Raw, output, true)?;

        let trailer_offset = deflate_start.checked_add(consumed).ok_or(())?;
        if trailer_offset + 8 > source.len() {
            return Err(());
        }

        let expected_crc = u32::from_le_bytes(source[trailer_offset..trailer_offset + 4].try_into().unwrap());
        if expected_crc != actual_crc {
            return Err(());
        }

        let expected_isize = u32::from_le_bytes(source[trailer_offset + 4..trailer_offset + 8].try_into().unwrap());
        if expected_isize != (member_written as u32) {
            return Err(());
        }

        member_start = trailer_offset + 8;
    }

    Ok(())
}

fn inflate_member(
    source: &[u8],
    format: DataFormat,
    output: &mut Vec<u8>,
    track_crc: bool,
) -> Result<(usize, usize, u32), ()> {
    TLS_INFLATE_STATE.with_borrow_mut(|state_slot| {
        let state = state_slot.get_or_insert_with(|| InflateState::new_boxed(format));
        state.reset(format);

        TLS_STREAM_WINDOW.with_borrow_mut(|window| {
            let mut input_offset = 0usize;
            let mut total_written = 0usize;
            let mut crc = 0u32;

            loop {
                let remaining = &source[input_offset..];
                let flush = if remaining.is_empty() { MZFlush::Finish } else { MZFlush::None };
                let result = inflate(state.as_mut(), remaining, window.as_mut_slice(), flush);
                input_offset += result.bytes_consumed;

                if result.bytes_written > 0 {
                    let slice = &window[..result.bytes_written];
                    if track_crc {
                        crc = crc32::crc32_update(crc, slice);
                    }
                    if output.try_reserve(slice.len()).is_err() {
                        return Err(());
                    }
                    output.extend_from_slice(slice);
                    total_written += result.bytes_written;
                }

                match result.status {
                    Ok(MZStatus::StreamEnd) => return Ok((input_offset, total_written, crc)),
                    Ok(MZStatus::NeedDict) | Err(_) => return Err(()),
                    Ok(MZStatus::Ok) => {
                        if result.bytes_consumed == 0 && result.bytes_written == 0 {
                            return Err(());
                        }
                    }
                }
            }
        })
    })
}
