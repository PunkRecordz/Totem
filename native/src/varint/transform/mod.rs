mod measure;
mod measure_ffi;
mod replace;
#[cfg(test)]
mod tests;
mod translate;
mod translate_ffi;

pub use measure_ffi::totem_varint_translate_partition_sizes;
pub use replace::totem_replace_varint_bytes_parallel;
pub use translate_ffi::totem_varint_translate_parallel;

pub(super) const PARALLEL_THRESHOLD_BYTES: usize = 65_536;
pub(super) const MAX_PARTITIONS: usize = 64;

#[repr(align(32))]
pub(super) struct AlignedTile<const N: usize>(pub(super) [u16; N]);

pub(super) fn copy_unaligned_lut(lut: *const u16) -> Vec<u16> {
    let mut buffer = vec![0u16; 65_536];
    unsafe {
        core::ptr::copy_nonoverlapping(lut as *const u8, buffer.as_mut_ptr() as *mut u8, 65_536 * 2);
    }
    buffer
}
