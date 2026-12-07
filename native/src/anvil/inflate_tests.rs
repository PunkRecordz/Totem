use super::*;
use crate::anvil::frame::tests::build_region;

fn zlib(payload: &[u8]) -> Vec<u8> {
    let mut compressed = vec![0u8; codec::deflate_bound(DeflateFormat::Zlib, payload.len())];
    let produced = codec::deflate_into_slice(DeflateFormat::Zlib, 6, payload, &mut compressed).unwrap();
    compressed.truncate(produced);
    compressed
}

#[test]
fn test_batch_inflate_parallel_and_deferred_retry() {
    let payloads: Vec<Vec<u8>> = (0..40u32)
        .map(|seed| (0..150_000u32).map(|index| ((index * seed) % 97) as u8).collect())
        .collect();
    let compressed: Vec<Vec<u8>> = payloads.iter().map(|payload| zlib(payload)).collect();
    let chunk_specs: Vec<(usize, u8, &[u8], bool)> = compressed
        .iter()
        .enumerate()
        .map(|(index, bytes)| (index * 3, COMPRESSION_ZLIB, bytes.as_slice(), index % 2 == 0))
        .collect();
    let region = build_region(&chunk_specs);

    for parallel in [0u32, 1] {
        let mut entries = vec![0i64; 1024 * 2];
        let mut small = vec![0u8; 1 << 20];
        let first = unsafe {
            totem_anvil_inflate_chunks(
                region.as_ptr(),
                region.len() as u64,
                0,
                1024,
                small.as_mut_ptr(),
                small.len() as u64,
                entries.as_mut_ptr(),
                parallel,
            )
        };
        assert!(first < 0, "expected deferred chunks with a 1 MiB destination");

        let mut destination = vec![0u8; (-first) as usize];
        let used = unsafe {
            totem_anvil_inflate_chunks(
                region.as_ptr(),
                region.len() as u64,
                0,
                1024,
                destination.as_mut_ptr(),
                destination.len() as u64,
                entries.as_mut_ptr(),
                parallel,
            )
        };
        assert!(used > 0);

        for (chunk_index, pair) in entries.as_chunks::<2>().0.iter().enumerate() {
            let offset = pair[0] as usize;
            let length = pair[1];
            match (chunk_index % 3 == 0 && chunk_index / 3 < payloads.len()).then(|| &payloads[chunk_index / 3]) {
                Some(expected) => assert_eq!(&destination[offset..offset + length as usize], expected.as_slice()),
                None => assert_eq!(length, ENTRY_ABSENT),
            }
        }
    }
}

#[test]
fn test_batch_inflate_reports_corrupt_unknown_and_handles_null_destination_for_empty_payload() {
    let empty_zlib = zlib(&[]);
    let garbage = [0x78u8, 0x9C, 0xFF, 0xFF, 0xFF];
    let region = build_region(&[
        (0, COMPRESSION_ZLIB, &empty_zlib, true),
        (1, COMPRESSION_ZLIB, &garbage, true),
        (2, 42, b"xx", true),
        (3, COMPRESSION_NONE, b"raw!", false),
    ]);

    let mut sizing_entries = vec![0i64; 8];
    let required_neg = unsafe {
        totem_anvil_inflate_chunks(
            region.as_ptr(),
            region.len() as u64,
            0,
            4,
            core::ptr::null_mut(),
            0,
            sizing_entries.as_mut_ptr(),
            1,
        )
    };
    assert!(required_neg < 0);
    assert_eq!(sizing_entries[1], ENTRY_DEFERRED);

    for parallel in [0u32, 1] {
        let mut entries = vec![0i64; 8];
        let mut destination = vec![0u8; 4096];
        let used = unsafe {
            totem_anvil_inflate_chunks(
                region.as_ptr(),
                region.len() as u64,
                0,
                4,
                destination.as_mut_ptr(),
                destination.len() as u64,
                entries.as_mut_ptr(),
                parallel,
            )
        };
        assert!(used >= 4);
        assert_eq!(entries[1], 0);
        assert_eq!(entries[3], ENTRY_CORRUPT);
        assert_eq!(entries[4..6], [42, ENTRY_UNKNOWN_COMPRESSION]);
        assert_eq!(&destination[entries[6] as usize..entries[6] as usize + 4], b"raw!");
    }
}
