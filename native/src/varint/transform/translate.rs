use crate::shorts::lut::translate_u16_lut_slice;

use super::AlignedTile;
use super::super::decode::decode_varint_tile;
use super::super::encode::try_encode_shorts_varint_slice_with_nt;

const TRANSLATE_TILE_ELEMENTS: usize = 2048;

fn translate_varint_tiled(
    source: &[u8],
    lut: &[u16; 65536],
    destination: &mut [u8],
    use_nt: bool,
) -> Result<usize, ()> {
    let mut tile = AlignedTile([0u16; TRANSLATE_TILE_ELEMENTS]);
    let mut src_offset = 0usize;
    let mut dst_offset = 0usize;

    while src_offset < source.len() {
        let (consumed, decoded) = decode_varint_tile(&source[src_offset..], &mut tile.0)?;
        if decoded == 0 {
            return Err(());
        }
        translate_u16_lut_slice(&mut tile.0[..decoded], lut);
        let written = try_encode_shorts_varint_slice_with_nt(
            &tile.0[..decoded],
            &mut destination[dst_offset..],
            use_nt,
        )
        .ok_or(())? as usize;
        src_offset += consumed;
        dst_offset += written;
    }

    Ok(dst_offset)
}

#[cfg(target_arch = "x86_64")]
#[target_feature(enable = "avx2")]
fn translate_varint_avx2(
    source: &[u8],
    lut: &[u16; 65536],
    destination: &mut [u8],
    use_nt: bool,
) -> Result<usize, ()> {
    use crate::simd::{load_u8x32, sfence, store_u8x32, stream_u8x32};
    use core::arch::x86_64::*;

    let msb_mask = _mm256_set1_epi8(-128i8);
    let all_ones = _mm256_set1_epi8(-1i8);
    let len = source.len();
    let mut src_offset = 0usize;
    let mut dst_offset = 0usize;
    let mut used_nt = false;
    let mut tile = AlignedTile([0u16; TRANSLATE_TILE_ELEMENTS]);

    while src_offset < len {
        while let Some(in_64) = source
            .get(src_offset..src_offset + 64)
            .and_then(|s| s.first_chunk::<64>())
        {
            let (b0, b1_slice) = in_64.split_first_chunk::<32>().unwrap();
            let b1: &[u8; 32] = b1_slice.try_into().unwrap();
            let c0 = load_u8x32(b0);
            let c1 = load_u8x32(b1);

            if _mm256_testz_si256(_mm256_or_si256(c0, c1), msb_mask) == 0 {
                break;
            }

            let first = in_64[0];
            let splat = _mm256_set1_epi8(first as i8);
            let diff0 = _mm256_xor_si256(c0, splat);
            let diff1 = _mm256_xor_si256(c1, splat);
            if _mm256_testz_si256(_mm256_or_si256(diff0, diff1), all_ones) == 0 {
                break;
            }

            let mapped = lut[first as usize];
            if mapped < 128 {
                let Some(out_64) = destination
                    .get_mut(dst_offset..dst_offset + 64)
                    .and_then(|s| s.first_chunk_mut::<64>())
                else {
                    break;
                };
                let mapped_vec = _mm256_set1_epi8(mapped as i8);
                let (d0, d1_slice) = out_64.split_first_chunk_mut::<32>().unwrap();
                let d1: &mut [u8; 32] = d1_slice.try_into().unwrap();
                if use_nt && ((d0.as_ptr() as usize) & 31) == 0 {
                    unsafe {
                        stream_u8x32(d0.as_mut_ptr(), mapped_vec);
                        stream_u8x32(d1.as_mut_ptr(), mapped_vec);
                    }
                    used_nt = true;
                } else {
                    store_u8x32(d0, mapped_vec);
                    store_u8x32(d1, mapped_vec);
                }
                src_offset += 64;
                dst_offset += 64;
                continue;
            }

            if mapped < 16_384 {
                let Some(out_128) = destination
                    .get_mut(dst_offset..dst_offset + 128)
                    .and_then(|s| s.first_chunk_mut::<128>())
                else {
                    break;
                };
                let pair = ((mapped & 0x7F) | 0x80) | ((mapped >> 7) << 8);
                let mapped_vec = _mm256_set1_epi16(pair as i16);
                let (h0, h1) = out_128.split_first_chunk_mut::<64>().unwrap();
                let (d0, d1_slice) = h0.split_first_chunk_mut::<32>().unwrap();
                let d1: &mut [u8; 32] = d1_slice.try_into().unwrap();
                let (d2, d3_slice) = h1.split_first_chunk_mut::<32>().unwrap();
                let d3: &mut [u8; 32] = d3_slice.try_into().unwrap();
                if use_nt && ((d0.as_ptr() as usize) & 31) == 0 {
                    unsafe {
                        stream_u8x32(d0.as_mut_ptr(), mapped_vec);
                        stream_u8x32(d1.as_mut_ptr(), mapped_vec);
                        stream_u8x32(d2.as_mut_ptr(), mapped_vec);
                        stream_u8x32(d3.as_mut_ptr(), mapped_vec);
                    }
                    used_nt = true;
                } else {
                    store_u8x32(d0, mapped_vec);
                    store_u8x32(d1, mapped_vec);
                    store_u8x32(d2, mapped_vec);
                    store_u8x32(d3, mapped_vec);
                }
                src_offset += 64;
                dst_offset += 128;
                continue;
            }

            break;
        }

        if src_offset >= len {
            break;
        }

        let (consumed, decoded) = decode_varint_tile(&source[src_offset..], &mut tile.0)?;
        if decoded == 0 {
            return Err(());
        }
        translate_u16_lut_slice(&mut tile.0[..decoded], lut);
        let written = try_encode_shorts_varint_slice_with_nt(
            &tile.0[..decoded],
            &mut destination[dst_offset..],
            use_nt,
        )
        .ok_or(())? as usize;
        src_offset += consumed;
        dst_offset += written;
    }

    if used_nt {
        sfence();
    }

    Ok(dst_offset)
}

pub(super) fn translate_varint_slice(
    source: &[u8],
    lut: &[u16; 65536],
    destination: &mut [u8],
    use_nt: bool,
) -> Result<usize, ()> {
    #[cfg(target_arch = "x86_64")]
    if is_x86_feature_detected!("avx2") {
        return unsafe { translate_varint_avx2(source, lut, destination, use_nt) };
    }

    translate_varint_tiled(source, lut, destination, use_nt)
}
