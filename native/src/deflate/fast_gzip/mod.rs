mod bit_writer;
mod encode;
mod scan;
mod tables;
#[cfg(test)]
mod tests;

use core::ffi::c_void;

use libdeflate_sys::libdeflate_adler32;

use super::crc32;
use bit_writer::{write_stored_gzip, write_stored_zlib};
use encode::encode_fixed_deflate;

pub fn compress_gzip_fast(source: &[u8], destination: &mut [u8]) -> Option<usize> {
    if destination.len() < 23 {
        return None;
    }

    let crc = crc32::crc32_slice(source);
    let len = source.len();
    let deflate_limit = destination.len() - 8;

    destination[..10].copy_from_slice(&[0x1F, 0x8B, 0x08, 0x00, 0, 0, 0, 0, 0x04, 0xFF]);

    let encoded_end = encode_fixed_deflate(source, &mut destination[..deflate_limit], 10);

    match encoded_end {
        Some(deflate_end) if deflate_end <= deflate_limit && (deflate_end - 10) <= len + 16 => {
            destination[deflate_end..deflate_end + 4].copy_from_slice(&crc.to_le_bytes());
            destination[deflate_end + 4..deflate_end + 8].copy_from_slice(&(len as u32).to_le_bytes());
            Some(deflate_end + 8)
        }
        _ => write_stored_gzip(source, crc, destination),
    }
}

pub fn compress_zlib_fast(source: &[u8], destination: &mut [u8]) -> Option<usize> {
    if destination.len() < 11 {
        return None;
    }

    let adler = if source.is_empty() {
        1u32
    } else {
        unsafe { libdeflate_adler32(1, source.as_ptr() as *const c_void, source.len()) }
    };
    let len = source.len();
    let deflate_limit = destination.len() - 4;

    destination[..2].copy_from_slice(&[0x78, 0x01]);

    let encoded_end = encode_fixed_deflate(source, &mut destination[..deflate_limit], 2);

    match encoded_end {
        Some(deflate_end) if deflate_end <= deflate_limit && (deflate_end - 2) <= len + 16 => {
            destination[deflate_end..deflate_end + 4].copy_from_slice(&adler.to_be_bytes());
            Some(deflate_end + 4)
        }
        _ => write_stored_zlib(source, adler, destination),
    }
}
