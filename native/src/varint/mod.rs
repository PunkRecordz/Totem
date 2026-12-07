pub mod decode;
#[forbid(unsafe_code)]
mod decode_swar;
pub mod encode;
#[forbid(unsafe_code)]
mod encode_swar;
#[cfg(target_arch = "x86_64")]
#[forbid(unsafe_code)]
mod masked_vbyte;
pub mod parallel;
pub mod partition;
pub mod size;
#[cfg(test)]
mod tests;
pub mod transform;

pub use decode::decode_varint_shorts;
pub use encode::encode_shorts_varint;
pub use parallel::{
    totem_decode_varint_shorts_parallel, totem_encode_shorts_varint_parallel,
    totem_varint_partition_sizes,
};
pub use size::varint_encoded_size;
pub use transform::{
    totem_replace_varint_bytes_parallel, totem_varint_translate_parallel,
    totem_varint_translate_partition_sizes,
};
