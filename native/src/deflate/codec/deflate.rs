use core::ffi::c_void;
use core::ptr;

use super::cache::CODEC_CACHE;
use super::{DeflateFormat, is_valid_level};
use super::super::fast_gzip;
use libdeflate_sys::{
    libdeflate_deflate_compress, libdeflate_deflate_compress_bound, libdeflate_gzip_compress,
    libdeflate_gzip_compress_bound, libdeflate_zlib_compress, libdeflate_zlib_compress_bound,
};

pub fn deflate_bound(format: DeflateFormat, length: usize) -> usize {
    // libdeflate bounds are compressor-independent since 1.16; a null compressor is explicitly valid
    unsafe {
        match format {
            DeflateFormat::Raw => libdeflate_deflate_compress_bound(ptr::null_mut(), length),
            DeflateFormat::Zlib => libdeflate_zlib_compress_bound(ptr::null_mut(), length),
            DeflateFormat::Gzip => libdeflate_gzip_compress_bound(ptr::null_mut(), length),
        }
    }
}

pub fn deflate_into_slice(
    format: DeflateFormat,
    level: i32,
    source: &[u8],
    destination: &mut [u8],
) -> Option<usize> {
    unsafe { deflate_into(format, level, source, destination.as_mut_ptr(), destination.len()) }
}

pub fn deflate_into_slice_libdeflate(
    format: DeflateFormat,
    level: i32,
    source: &[u8],
    destination: &mut [u8],
) -> Option<usize> {
    unsafe { deflate_into_libdeflate(format, level, source, destination.as_mut_ptr(), destination.len()) }
}

pub unsafe fn deflate_into(
    format: DeflateFormat,
    level: i32,
    source: &[u8],
    destination: *mut u8,
    capacity: usize,
) -> Option<usize> {
    debug_assert!(is_valid_level(level));

    if level == 1 && !destination.is_null() {
        if format == DeflateFormat::Gzip && source.len() >= 65_536 {
            let dest_slice = unsafe { core::slice::from_raw_parts_mut(destination, capacity) };
            return fast_gzip::compress_gzip_fast(source, dest_slice);
        }
        if format == DeflateFormat::Zlib && source.len() >= 4_096 {
            let dest_slice = unsafe { core::slice::from_raw_parts_mut(destination, capacity) };
            return fast_gzip::compress_zlib_fast(source, dest_slice);
        }
    }

    unsafe { deflate_into_libdeflate(format, level, source, destination, capacity) }
}

unsafe fn deflate_into_libdeflate(
    format: DeflateFormat,
    level: i32,
    source: &[u8],
    destination: *mut u8,
    capacity: usize,
) -> Option<usize> {
    debug_assert!(is_valid_level(level));

    CODEC_CACHE.with_borrow_mut(|cache| {
        let compressor = cache.compressor(level);
        let input = source.as_ptr() as *const c_void;
        let output = destination as *mut c_void;

        let produced = unsafe {
            match format {
                DeflateFormat::Raw => libdeflate_deflate_compress(compressor, input, source.len(), output, capacity),
                DeflateFormat::Zlib => libdeflate_zlib_compress(compressor, input, source.len(), output, capacity),
                DeflateFormat::Gzip => libdeflate_gzip_compress(compressor, input, source.len(), output, capacity),
            }
        };

        (produced != 0).then_some(produced)
    })
}
