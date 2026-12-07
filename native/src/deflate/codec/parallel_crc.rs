use core::ffi::c_void;

use libdeflate_sys::{
    libdeflate_deflate_decompress_ex, libdeflate_result, libdeflate_result_LIBDEFLATE_INSUFFICIENT_SPACE,
    libdeflate_result_LIBDEFLATE_SUCCESS,
};

use super::InflateError;
use super::cache::CODEC_CACHE;
use super::super::crc32;
use super::super::gzip_header::parse_gzip_header_strict;

const SUCCESS: libdeflate_result = libdeflate_result_LIBDEFLATE_SUCCESS;
const INSUFFICIENT_SPACE: libdeflate_result = libdeflate_result_LIBDEFLATE_INSUFFICIENT_SPACE;

pub(super) unsafe fn inflate_gzip_parallel_crc(
    source: &[u8],
    destination: *mut u8,
    capacity: usize,
) -> Result<(usize, usize), InflateError> {
    let deflate_start = parse_gzip_header_strict(source).map_err(|()| InflateError::BadData)?;
    let deflate_source = &source[deflate_start..];
    let mut deflate_consumed = 0usize;
    let mut produced = 0usize;

    let result: libdeflate_result = CODEC_CACHE.with_borrow_mut(|cache| unsafe {
        libdeflate_deflate_decompress_ex(
            cache.decompressor(),
            deflate_source.as_ptr() as *const c_void,
            deflate_source.len(),
            destination as *mut c_void,
            capacity,
            &mut deflate_consumed,
            &mut produced,
        )
    });

    match result {
        SUCCESS => {
            let trailer_offset = deflate_start + deflate_consumed;
            if trailer_offset + 8 > source.len() {
                return Err(InflateError::BadData);
            }
            let expected_crc = u32::from_le_bytes(source[trailer_offset..trailer_offset + 4].try_into().unwrap());
            let expected_isize = u32::from_le_bytes(source[trailer_offset + 4..trailer_offset + 8].try_into().unwrap());
            if (produced as u32) != expected_isize {
                return Err(InflateError::BadData);
            }
            let output_slice = unsafe { core::slice::from_raw_parts(destination, produced) };
            if crc32::crc32_parallel(output_slice) != expected_crc {
                return Err(InflateError::BadData);
            }
            Ok((trailer_offset + 8, produced))
        }
        INSUFFICIENT_SPACE => Err(InflateError::InsufficientSpace),
        _ => Err(InflateError::BadData),
    }
}
