use crate::shorts::lut::translate_u16_lut_slice;

use super::AlignedTile;
use super::super::decode::decode_varint_tile;
use super::super::size::varint_encoded_size_slice;

const MEASURE_TILE_ELEMENTS: usize = 1024;

fn measure_translated_varint_tiled(source: &[u8], lut: &[u16; 65536]) -> Result<usize, ()> {
    let mut tile = AlignedTile([0u16; MEASURE_TILE_ELEMENTS]);
    let mut offset = 0usize;
    let mut out_bytes = 0usize;

    while offset < source.len() {
        let (consumed, decoded) = decode_varint_tile(&source[offset..], &mut tile.0)?;
        if decoded == 0 {
            return Err(());
        }
        translate_u16_lut_slice(&mut tile.0[..decoded], lut);
        out_bytes += varint_encoded_size_slice(&tile.0[..decoded]) as usize;
        offset += consumed;
    }

    Ok(out_bytes)
}

#[cfg(target_arch = "x86_64")]
#[target_feature(enable = "avx2")]
fn measure_translated_varint_avx2(
    source: &[u8],
    lut: &[u16; 65536],
    all_one_byte_stay_one_byte: bool,
) -> Result<usize, ()> {
    use crate::simd::load_u8x32;
    use core::arch::x86_64::*;

    let mut one_byte_lens = [1u8; 128];
    if !all_one_byte_stay_one_byte {
        for (index, slot) in one_byte_lens.iter_mut().enumerate() {
            let mapped = lut[index];
            *slot = if mapped < 128 {
                1
            } else if mapped < 16_384 {
                2
            } else {
                3
            };
        }
    }

    let msb_mask = _mm256_set1_epi8(-128i8);
    let all_ones = _mm256_set1_epi8(-1i8);
    let len = source.len();
    let mut offset = 0usize;
    let mut out_bytes = 0usize;
    let mut tile = AlignedTile([0u16; MEASURE_TILE_ELEMENTS]);

    while offset < len {
        while let Some(in_64) = source
            .get(offset..offset + 64)
            .and_then(|s| s.first_chunk::<64>())
        {
            let (b0, b1_slice) = in_64.split_first_chunk::<32>().unwrap();
            let b1: &[u8; 32] = b1_slice.try_into().unwrap();
            let c0 = load_u8x32(b0);
            let c1 = load_u8x32(b1);

            if _mm256_testz_si256(_mm256_or_si256(c0, c1), msb_mask) == 0 {
                break;
            }

            if all_one_byte_stay_one_byte {
                out_bytes += 64;
                offset += 64;
                continue;
            }

            let first = in_64[0];
            let splat = _mm256_set1_epi8(first as i8);
            let diff0 = _mm256_xor_si256(c0, splat);
            let diff1 = _mm256_xor_si256(c1, splat);
            if _mm256_testz_si256(_mm256_or_si256(diff0, diff1), all_ones) != 0 {
                out_bytes += 64 * (one_byte_lens[first as usize] as usize);
                offset += 64;
                continue;
            }

            let mut chunk_bytes = 0usize;
            for &byte in in_64 {
                chunk_bytes += one_byte_lens[byte as usize] as usize;
            }
            out_bytes += chunk_bytes;
            offset += 64;
        }

        if offset >= len {
            break;
        }

        let (consumed, decoded) = decode_varint_tile(&source[offset..], &mut tile.0)?;
        if decoded == 0 {
            return Err(());
        }
        translate_u16_lut_slice(&mut tile.0[..decoded], lut);
        out_bytes += varint_encoded_size_slice(&tile.0[..decoded]) as usize;
        offset += consumed;
    }

    Ok(out_bytes)
}

pub(super) fn measure_translated_varint_slice(
    source: &[u8],
    lut: &[u16; 65536],
    all_one_byte_stay_one_byte: bool,
) -> Result<usize, ()> {
    #[cfg(target_arch = "x86_64")]
    if is_x86_feature_detected!("avx2") {
        return unsafe { measure_translated_varint_avx2(source, lut, all_one_byte_stay_one_byte) };
    }

    let _ = all_one_byte_stay_one_byte;
    measure_translated_varint_tiled(source, lut)
}
