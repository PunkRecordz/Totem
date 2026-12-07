use super::{compress_gzip_fast, compress_zlib_fast};
use super::super::codec::{self, DeflateFormat};

fn verify_roundtrip(payload: &[u8]) {
    verify_format(DeflateFormat::Gzip, payload);
    verify_format(DeflateFormat::Zlib, payload);
}

fn verify_format(format: DeflateFormat, payload: &[u8]) {
    let bound = codec::deflate_bound(format, payload.len()).max(payload.len() + 64);
    let mut compressed = vec![0u8; bound];
    let written = match format {
        DeflateFormat::Gzip => compress_gzip_fast(payload, &mut compressed),
        DeflateFormat::Zlib => compress_zlib_fast(payload, &mut compressed),
        DeflateFormat::Raw => unreachable!(),
    }
    .expect("compression failed");

    let mut restored = vec![0u8; payload.len()];
    let (consumed, produced) =
        codec::inflate_into_slice_ex(format, &compressed[..written], &mut restored)
            .expect("libdeflate failed to decode fast output");
    assert_eq!(consumed, written);
    assert_eq!(produced, payload.len());
    assert_eq!(&restored[..], payload);
}

#[test]
fn test_fast_gzip_and_zlib_roundtrip_runs_matches_and_incompressible() {
    verify_roundtrip(&[]);
    verify_roundtrip(&[42u8; 1]);
    verify_roundtrip(&[0u8; 4096]);
    verify_roundtrip(&[7u8; 65_535]);
    verify_roundtrip(&[7u8; 65_536]);
    verify_roundtrip(&[0x5Au8; 1_100_000]);

    for edge_run in [3usize, 4, 10, 257, 258, 259, 1032, 1035] {
        let mut buf = vec![1u8; edge_run];
        buf.extend_from_slice(&[2u8; 5]);
        buf.resize(4096, 3);
        verify_roundtrip(&buf);
    }

    for dist in [1usize, 2, 512, 513, 32768, 32769] {
        let mut buf = Vec::with_capacity(dist + 64);
        for i in 0..dist {
            buf.push(((i * 37 + 11) & 0x7F) as u8);
        }
        buf.extend_from_within(..dist.min(32));
        verify_roundtrip(&buf);
    }

    // pseudorandom incompressible bytes -> triggers stored-block fallback
    let mut state = 0x9E37_79B9_7F4A_7C15u64;
    let random_bytes: Vec<u8> = (0..200_000)
        .map(|_| {
            state ^= state << 13;
            state ^= state >> 7;
            state ^= state << 17;
            (state >> 24) as u8
        })
        .collect();
    verify_roundtrip(&random_bytes);
}
