use core::ptr;
use std::cell::RefCell;

use libdeflate_sys::{
    libdeflate_alloc_compressor, libdeflate_alloc_decompressor, libdeflate_compressor,
    libdeflate_decompressor, libdeflate_free_compressor, libdeflate_free_decompressor,
    libdeflate_result, libdeflate_result_LIBDEFLATE_INSUFFICIENT_SPACE,
    libdeflate_result_LIBDEFLATE_SUCCESS,
};

use super::MAX_LEVEL;

const LEVEL_SLOTS: usize = (MAX_LEVEL + 1) as usize;
pub(super) const SUCCESS: libdeflate_result = libdeflate_result_LIBDEFLATE_SUCCESS;
pub(super) const INSUFFICIENT_SPACE: libdeflate_result = libdeflate_result_LIBDEFLATE_INSUFFICIENT_SPACE;

pub(super) struct CodecCache {
    decompressor: *mut libdeflate_decompressor,
    compressors: [*mut libdeflate_compressor; LEVEL_SLOTS],
}

impl CodecCache {
    const fn new() -> Self {
        Self {
            decompressor: ptr::null_mut(),
            compressors: [ptr::null_mut(); LEVEL_SLOTS],
        }
    }

    pub(super) fn decompressor(&mut self) -> *mut libdeflate_decompressor {
        if self.decompressor.is_null() {
            self.decompressor = unsafe { libdeflate_alloc_decompressor() };
            assert!(!self.decompressor.is_null(), "libdeflate decompressor allocation failed");
        }
        self.decompressor
    }

    pub(super) fn compressor(&mut self, level: i32) -> *mut libdeflate_compressor {
        let slot = &mut self.compressors[level as usize];
        if slot.is_null() {
            *slot = unsafe { libdeflate_alloc_compressor(level) };
            assert!(!slot.is_null(), "libdeflate compressor allocation failed");
        }
        *slot
    }
}

impl Drop for CodecCache {
    fn drop(&mut self) {
        if !self.decompressor.is_null() {
            unsafe { libdeflate_free_decompressor(self.decompressor) };
        }
        for compressor in self.compressors {
            if !compressor.is_null() {
                unsafe { libdeflate_free_compressor(compressor) };
            }
        }
    }
}

thread_local! {
    // keyed by os thread: virtual threads share their carrier's codecs safely while pinned in a downcall
    pub(super) static CODEC_CACHE: RefCell<CodecCache> = const { RefCell::new(CodecCache::new()) };
}
