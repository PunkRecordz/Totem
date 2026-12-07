mod decode;
mod encode;
mod single_byte;
#[cfg(test)]
mod tests;

pub use decode::totem_decode_varint_shorts_parallel;
pub use encode::{totem_encode_shorts_varint_parallel, totem_varint_partition_sizes};

pub(super) const PARALLEL_THRESHOLD_ELEMENTS: usize = 65_536;
pub(super) const MAX_PARTITIONS: usize = 64;
pub(super) const NT_THRESHOLD_BYTES: usize = 16 * 1024 * 1024;
