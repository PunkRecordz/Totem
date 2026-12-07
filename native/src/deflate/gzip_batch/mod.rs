mod compress;
mod inflate;
mod plan;
#[cfg(test)]
mod tests;

pub use compress::{totem_gzip_compress_slices_tls, totem_gzip_trim_tls_result};
pub use inflate::totem_gzip_inflate_members;
