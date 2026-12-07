use super::*;

fn inflate_frame(frame: &[u8]) -> Vec<u8> {
    let declared = u32::from_be_bytes(frame[..4].try_into().unwrap()) as usize;
    assert_eq!(frame[4], COMPRESSION_ZLIB);
    let mut scratch = Vec::with_capacity(1 << 20);
    codec::inflate_into_vec(DeflateFormat::Zlib, &frame[5..5 + declared - 1], &mut scratch, 1 << 26).unwrap();
    scratch
}

#[test]
fn test_batch_frames_are_compacted_padded_and_round_trip() {
    let raws: Vec<Vec<u8>> = (1..30u32)
        .map(|seed| (0..(20_000 * seed)).map(|index| ((index ^ seed) % 53) as u8).collect())
        .collect();
    let sources: Vec<ByteSliceDescriptor> = raws
        .iter()
        .map(|raw| ByteSliceDescriptor {
            address: raw.as_ptr() as u64,
            length: raw.len() as u64,
        })
        .collect();

    for parallel in [0u32, 1] {
        let mut sector_counts = vec![0i32; raws.len()];
        let required = unsafe {
            totem_anvil_frame_chunks(
                1,
                sources.as_ptr(),
                raws.len() as u32,
                core::ptr::null_mut(),
                0,
                sector_counts.as_mut_ptr(),
                parallel,
            )
        };
        assert!(required < 0);

        let mut destination = vec![0xAAu8; (-required) as usize];
        let total = unsafe {
            totem_anvil_frame_chunks(
                1,
                sources.as_ptr(),
                raws.len() as u32,
                destination.as_mut_ptr(),
                destination.len() as u64,
                sector_counts.as_mut_ptr(),
                parallel,
            )
        };
        assert_eq!(total as usize % SECTOR_BYTES, 0);

        let mut cursor = 0usize;
        for (raw, &sectors) in raws.iter().zip(&sector_counts) {
            let frame_bytes = &destination[cursor..cursor + sectors as usize * SECTOR_BYTES];
            assert_eq!(&inflate_frame(frame_bytes), raw);

            let declared = u32::from_be_bytes(frame_bytes[..4].try_into().unwrap()) as usize;
            assert!(frame_bytes[4 + declared..].iter().all(|&byte| byte == 0));
            cursor += frame_bytes.len();
        }
        assert_eq!(cursor, total as usize);
    }
}

#[test]
fn test_single_frame_matches_bound_contract() {
    let raw: Vec<u8> = (0..123_456u32).map(|index| (index % 11) as u8).collect();
    let mut destination = vec![0u8; totem_anvil_frame_bound(raw.len() as u64) as usize];
    let padded = unsafe {
        totem_anvil_frame_chunk(
            1,
            raw.as_ptr(),
            raw.len() as u64,
            destination.as_mut_ptr(),
            destination.len() as u64,
        )
    };
    assert!(padded > 0 && (padded as usize).is_multiple_of(SECTOR_BYTES));
    assert_eq!(inflate_frame(&destination[..padded as usize]), raw);

    let tiny = unsafe {
        totem_anvil_frame_chunk(1, raw.as_ptr(), raw.len() as u64, destination.as_mut_ptr(), 16)
    };
    assert_eq!(tiny, STATUS_INSUFFICIENT_SPACE);
}

#[test]
fn test_level1_chunk_falls_back_to_libdeflate_before_exceeding_255_sectors() {
    // 1.3 MiB structured pattern: fast_zlib fixed huffman exceeds 255 sectors, libdeflate packs well under
    let mut pattern = [0u8; 32];
    for (index, byte) in pattern.iter_mut().enumerate() {
        *byte = (0x80 + index) as u8;
    }
    let mut raw = Vec::with_capacity(1_300_000);
    while raw.len() < 1_300_000 {
        raw.extend_from_slice(&pattern);
    }
    raw.truncate(1_300_000);

    let mut destination = vec![0u8; totem_anvil_frame_bound(raw.len() as u64) as usize];
    let padded = unsafe {
        totem_anvil_frame_chunk(
            1,
            raw.as_ptr(),
            raw.len() as u64,
            destination.as_mut_ptr(),
            destination.len() as u64,
        )
    };
    assert!(padded > 0 && (padded as usize) <= MAX_CHUNK_SECTORS * SECTOR_BYTES);
    assert_eq!(inflate_frame(&destination[..padded as usize]), raw);
}
