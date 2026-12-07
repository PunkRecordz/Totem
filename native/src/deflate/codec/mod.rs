mod cache;
mod deflate;
mod parallel_crc;

use core::ffi::c_void;

use cache::{CODEC_CACHE, INSUFFICIENT_SPACE, SUCCESS};
pub use deflate::{deflate_bound, deflate_into, deflate_into_slice, deflate_into_slice_libdeflate};
use libdeflate_sys::{
    libdeflate_deflate_decompress_ex, libdeflate_gzip_decompress_ex, libdeflate_result,
    libdeflate_zlib_decompress_ex,
};

pub const MIN_LEVEL: i32 = 0;
pub const MAX_LEVEL: i32 = 12;
const PARALLEL_CRC_INFLATE_THRESHOLD_BYTES: usize = 256 * 1024;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum DeflateFormat {
    Raw,
    Zlib,
    Gzip,
}

impl DeflateFormat {
    pub fn from_code(code: u32) -> Option<Self> {
        match code {
            0 => Some(Self::Raw),
            1 => Some(Self::Zlib),
            2 => Some(Self::Gzip),
            _ => None,
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum InflateError {
    BadData,
    InsufficientSpace,
}

pub fn is_valid_level(level: i32) -> bool {
    (MIN_LEVEL..=MAX_LEVEL).contains(&level)
}

pub fn inflate_into_slice_ex(
    format: DeflateFormat,
    source: &[u8],
    destination: &mut [u8],
) -> Result<(usize, usize), InflateError> {
    unsafe { inflate_into_ex(format, source, destination.as_mut_ptr(), destination.len()) }
}

pub unsafe fn inflate_into(
    format: DeflateFormat,
    source: &[u8],
    destination: *mut u8,
    capacity: usize,
) -> Result<usize, InflateError> {
    unsafe { inflate_into_ex(format, source, destination, capacity) }.map(|(_, produced)| produced)
}

pub unsafe fn inflate_into_ex(
    format: DeflateFormat,
    source: &[u8],
    destination: *mut u8,
    capacity: usize,
) -> Result<(usize, usize), InflateError> {
    if format == DeflateFormat::Gzip
        && capacity >= PARALLEL_CRC_INFLATE_THRESHOLD_BYTES
        && source.len() >= 18
        && !destination.is_null()
    {
        return unsafe { parallel_crc::inflate_gzip_parallel_crc(source, destination, capacity) };
    }

    CODEC_CACHE.with_borrow_mut(|cache| {
        let decompressor = cache.decompressor();
        let mut consumed = 0usize;
        let mut produced = 0usize;
        let input = source.as_ptr() as *const c_void;
        let output = destination as *mut c_void;

        let result: libdeflate_result = unsafe {
            match format {
                DeflateFormat::Raw => libdeflate_deflate_decompress_ex(
                    decompressor, input, source.len(), output, capacity, &mut consumed, &mut produced,
                ),
                DeflateFormat::Zlib => libdeflate_zlib_decompress_ex(
                    decompressor, input, source.len(), output, capacity, &mut consumed, &mut produced,
                ),
                DeflateFormat::Gzip => libdeflate_gzip_decompress_ex(
                    decompressor, input, source.len(), output, capacity, &mut consumed, &mut produced,
                ),
            }
        };

        match result {
            SUCCESS => Ok((consumed, produced)),
            INSUFFICIENT_SPACE => Err(InflateError::InsufficientSpace),
            _ => Err(InflateError::BadData),
        }
    })
}

pub fn inflate_into_vec(
    format: DeflateFormat,
    source: &[u8],
    scratch: &mut Vec<u8>,
    max_capacity: usize,
) -> Result<usize, InflateError> {
    loop {
        let capacity = scratch.capacity();
        match unsafe { inflate_into(format, source, scratch.as_mut_ptr(), capacity) } {
            Ok(produced) => {
                unsafe { scratch.set_len(produced) };
                return Ok(produced);
            }
            Err(InflateError::InsufficientSpace) if capacity < max_capacity => {
                let next_capacity = (capacity.max(64 * 1024) * 2).min(max_capacity);
                scratch.clear();
                scratch.reserve_exact(next_capacity);
            }
            Err(error) => return Err(error),
        }
    }
}
