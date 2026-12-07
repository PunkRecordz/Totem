use super::*;
use crate::ByteSliceDescriptor;
use crate::gzip::scan_gzip_members;

#[test]
fn test_tls_gzip_slices_and_trim() {
    let part_a: Vec<u8> = (0..450_000u32).map(|index| ((index * 11) % 251) as u8).collect();
    let part_b: Vec<u8> = (0..380_000u32).map(|index| ((index * 23 + 3) % 253) as u8).collect();
    let descriptors = [
        ByteSliceDescriptor { address: part_a.as_ptr() as u64, length: part_a.len() as u64 },
        ByteSliceDescriptor { address: part_b.as_ptr() as u64, length: part_b.len() as u64 },
    ];

    let mut address = 0u64;
    let compressed_length = unsafe {
        totem_gzip_compress_slices_tls(1, descriptors.as_ptr(), descriptors.len() as u32, &mut address)
    };
    assert!(compressed_length > 0);
    assert_ne!(address, 0);

    let compressed = unsafe { core::slice::from_raw_parts(address as *const u8, compressed_length as usize) };
    let mut offsets = [0i64; 64];
    let member_count = unsafe {
        scan_gzip_members(compressed.as_ptr(), compressed.len() as u64, offsets.as_mut_ptr(), offsets.len() as u32)
    };
    assert!(member_count >= 2);

    let expected_length = part_a.len() + part_b.len();
    let mut restored = vec![0u8; expected_length];
    let inflated = unsafe {
        totem_gzip_inflate_members(
            compressed.as_ptr(),
            compressed.len() as u64,
            offsets.as_ptr(),
            member_count as u32,
            restored.as_mut_ptr(),
            restored.len() as u64,
        )
    };
    assert_eq!(inflated, expected_length as i64);
    assert_eq!(&restored[..part_a.len()], &part_a[..]);
    assert_eq!(&restored[part_a.len()..], &part_b[..]);

    totem_gzip_trim_tls_result(1024);
}
