#[cfg(test)]
mod tests {
    use super::super::codec::{self, DeflateFormat};
    use super::super::{STATUS_BAD_DATA, STATUS_INVALID_ARGUMENT};
    use super::super::stream::{totem_inflate_stream_tls, totem_inflate_trim_tls_result};

    #[test]
    fn test_stream_tls_zlib_and_truncation() {
        let payload: Vec<u8> = (0..300_000u32)
            .map(|index| ((index * 17 + (index >> 6)) & 0x7F) as u8)
            .collect();
        let mut compressed = vec![0u8; codec::deflate_bound(DeflateFormat::Zlib, payload.len())];
        let produced = codec::deflate_into_slice(DeflateFormat::Zlib, 1, &payload, &mut compressed).unwrap();

        let mut address = 0u64;
        let restored_len = unsafe {
            totem_inflate_stream_tls(1, compressed.as_ptr(), produced as u64, &mut address)
        };
        assert_eq!(restored_len, payload.len() as i64);
        assert_ne!(address, 0);

        let restored = unsafe { core::slice::from_raw_parts(address as *const u8, restored_len as usize) };
        assert_eq!(restored, payload.as_slice());

        let truncated_status = unsafe {
            totem_inflate_stream_tls(1, compressed.as_ptr(), (produced - 10) as u64, &mut address)
        };
        assert_eq!(truncated_status, STATUS_BAD_DATA);

        let bad_format = unsafe { totem_inflate_stream_tls(9, compressed.as_ptr(), produced as u64, &mut address) };
        assert_eq!(bad_format, STATUS_INVALID_ARGUMENT);

        totem_inflate_trim_tls_result(1024);
    }

    #[test]
    fn test_stream_tls_multi_member_gzip_and_corruption_checks() {
        let mut stream = Vec::new();
        let mut expected = Vec::new();
        for member in 0..4u8 {
            let chunk = vec![member.wrapping_add(11); 8192];
            expected.extend_from_slice(&chunk);
            let mut compressed = vec![0u8; codec::deflate_bound(DeflateFormat::Gzip, chunk.len())];
            let len = codec::deflate_into_slice(DeflateFormat::Gzip, 2, &chunk, &mut compressed).unwrap();
            stream.extend_from_slice(&compressed[..len]);
        }

        let mut address = 0u64;
        let restored_len = unsafe {
            totem_inflate_stream_tls(2, stream.as_ptr(), stream.len() as u64, &mut address)
        };
        assert_eq!(restored_len, expected.len() as i64);
        let restored = unsafe { core::slice::from_raw_parts(address as *const u8, restored_len as usize) };
        assert_eq!(restored, expected.as_slice());

        let mut bad_crc = stream.clone();
        let crc_idx = bad_crc.len() - 8;
        bad_crc[crc_idx] ^= 0xFF;
        assert_eq!(
            unsafe { totem_inflate_stream_tls(2, bad_crc.as_ptr(), bad_crc.len() as u64, &mut address) },
            STATUS_BAD_DATA
        );

        let mut bad_isize = stream.clone();
        let isize_idx = bad_isize.len() - 4;
        bad_isize[isize_idx] ^= 0x01;
        assert_eq!(
            unsafe { totem_inflate_stream_tls(2, bad_isize.as_ptr(), bad_isize.len() as u64, &mut address) },
            STATUS_BAD_DATA
        );

        let truncated = &stream[..stream.len() - 5];
        assert_eq!(
            unsafe { totem_inflate_stream_tls(2, truncated.as_ptr(), truncated.len() as u64, &mut address) },
            STATUS_BAD_DATA
        );

        totem_inflate_trim_tls_result(1024);
    }

    #[test]
    fn test_stream_tls_corrupt_large_gzip_shrinks_tls_buffer_on_error() {
        let large_payload: Vec<u8> = (0..200_000u32).map(|index| ((index * 11) & 0x7F) as u8).collect();
        let mut compressed = vec![0u8; codec::deflate_bound(DeflateFormat::Gzip, large_payload.len())];
        let produced = codec::deflate_into_slice(DeflateFormat::Gzip, 1, &large_payload, &mut compressed).unwrap();
        let mut corrupt_crc = compressed[..produced].to_vec();
        let crc_idx = corrupt_crc.len() - 8;
        corrupt_crc[crc_idx] ^= 0xFF;

        let mut address = 0u64;
        let status = unsafe {
            totem_inflate_stream_tls(2, corrupt_crc.as_ptr(), corrupt_crc.len() as u64, &mut address)
        };
        assert_eq!(status, STATUS_BAD_DATA);
        assert!(super::super::stream::tls_result_capacity_bytes() <= 64 * 1024);
    }
}
