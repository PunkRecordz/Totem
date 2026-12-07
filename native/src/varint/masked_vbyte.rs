#[repr(C, align(16))]
#[derive(Copy, Clone)]
pub struct ShuffleLutEntry {
    pub shuffle: [u8; 16],
    pub in_advance: u8,
    pub out_advance: u8,
}

const fn build_decode_lut() -> [ShuffleLutEntry; 256] {
    let mut table = [ShuffleLutEntry {
        shuffle: [0x80; 16],
        in_advance: 0,
        out_advance: 0,
    }; 256];

    let mut mask = 0usize;
    while mask < 256 {
        let mut shuffle = [0x80u8; 16];
        let mut pos = 0usize;
        let mut out = 0usize;

        while pos < 8 {
            if ((mask >> pos) & 1) != 0 {
                if pos + 1 >= 8 {
                    break;
                }
                shuffle[out * 2] = pos as u8;
                shuffle[out * 2 + 1] = (pos + 1) as u8;
                pos += 2;
                out += 1;
            } else {
                shuffle[out * 2] = pos as u8;
                shuffle[out * 2 + 1] = 0x80;
                pos += 1;
                out += 1;
            }
        }

        table[mask] = ShuffleLutEntry {
            shuffle,
            in_advance: pos as u8,
            out_advance: out as u8,
        };
        mask += 1;
    }

    table
}

const fn build_encode_lut() -> [ShuffleLutEntry; 256] {
    let mut table = [ShuffleLutEntry {
        shuffle: [0x80; 16],
        in_advance: 8,
        out_advance: 0,
    }; 256];

    let mut mask = 0usize;
    while mask < 256 {
        let mut shuffle = [0x80u8; 16];
        let mut lane = 0usize;
        let mut out_byte = 0usize;

        while lane < 8 {
            shuffle[out_byte] = (lane * 2) as u8;
            out_byte += 1;
            if ((mask >> lane) & 1) != 0 {
                shuffle[out_byte] = (lane * 2 + 1) as u8;
                out_byte += 1;
            }
            lane += 1;
        }

        table[mask] = ShuffleLutEntry {
            shuffle,
            in_advance: 8,
            out_advance: out_byte as u8,
        };
        mask += 1;
    }

    table
}

pub const DECODE_LUT_256: [ShuffleLutEntry; 256] = build_decode_lut();
pub const ENCODE_LUT_256: [ShuffleLutEntry; 256] = build_encode_lut();

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_decode_lut_matches_scalar_for_all_valid_1_or_2_byte_masks() {
        for mask in 0u32..256 {
            if (mask & (mask >> 1)) != 0 {
                continue;
            }

            let entry = DECODE_LUT_256[mask as usize];
            let mut bytes = [0u8; 8];
            for (i, slot) in bytes.iter_mut().enumerate() {
                if ((mask >> i) & 1) != 0 {
                    *slot = 0x80 | ((i as u8 + 1) * 7);
                } else {
                    *slot = (i as u8 + 1) * 9;
                }
            }

            let mut expected = Vec::new();
            let mut pos = 0usize;
            while pos < 8 {
                if (bytes[pos] & 0x80) != 0 {
                    if pos + 1 >= 8 {
                        break;
                    }
                    let v = ((bytes[pos] & 0x7F) as u16) | (((bytes[pos + 1] & 0x7F) as u16) << 7);
                    expected.push(v);
                    pos += 2;
                } else {
                    expected.push(bytes[pos] as u16);
                    pos += 1;
                }
            }

            assert_eq!(entry.in_advance as usize, pos);
            assert_eq!(entry.out_advance as usize, expected.len());

            for (out_idx, &exp_val) in expected.iter().enumerate() {
                let s0 = entry.shuffle[out_idx * 2];
                let s1 = entry.shuffle[out_idx * 2 + 1];
                let b0 = if (s0 & 0x80) != 0 { 0 } else { bytes[s0 as usize] };
                let b1 = if (s1 & 0x80) != 0 { 0 } else { bytes[s1 as usize] };
                let lane = u16::from_le_bytes([b0, b1]);
                let decoded = (lane & 0x007F) | ((lane >> 1) & 0x3F80);
                assert_eq!(decoded, exp_val, "mask={mask:#04x} out_idx={out_idx}");
            }
        }
    }

    #[test]
    fn test_encode_lut_matches_scalar_for_all_256_masks() {
        for (mask, entry) in ENCODE_LUT_256.iter().enumerate() {
            let mut values = [0u16; 8];
            for (lane, slot) in values.iter_mut().enumerate() {
                *slot = if ((mask >> lane) & 1) != 0 {
                    128 + (lane as u16) * 513 + 7
                } else {
                    (lane as u16) * 13 + 3
                };
            }

            let mut expanded = [0u8; 16];
            let mut expected = Vec::new();
            for lane in 0..8 {
                let x = values[lane];
                let is_two = x >= 128;
                expanded[lane * 2] = ((x & 0x7F) as u8) | if is_two { 0x80 } else { 0 };
                expanded[lane * 2 + 1] = ((x >> 7) & 0x7F) as u8;

                expected.push(expanded[lane * 2]);
                if is_two {
                    expected.push(expanded[lane * 2 + 1]);
                }
            }

            assert_eq!(entry.in_advance, 8);
            assert_eq!(entry.out_advance as usize, expected.len());
            for (idx, &exp_byte) in expected.iter().enumerate() {
                let sel = entry.shuffle[idx];
                assert!(sel < 16);
                assert_eq!(expanded[sel as usize], exp_byte);
            }
        }
    }
}
