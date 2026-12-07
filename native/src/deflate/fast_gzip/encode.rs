use std::cell::RefCell;

use super::bit_writer::{BitWriter, emit_rle_run};
use super::scan::{count_run_len, extend_match, load_u32_le};
use super::tables::{
    EOB_BITS, LEN_TABLE, LIT_TABLE, MAX_MATCH_DIST, MAX_MATCH_LEN, encode_distance,
};

const SMALL_HASH_BITS: usize = 12;
const LARGE_HASH_BITS: usize = 14;
const SMALL_LIMIT_BYTES: usize = 65_535;
const MEDIUM_LIMIT_BYTES: usize = 262_144;

thread_local! {
    static SMALL_HASH_TABLE: RefCell<[u16; 1 << SMALL_HASH_BITS]> =
        const { RefCell::new([0u16; 1 << SMALL_HASH_BITS]) };
    static MEDIUM_HASH_TABLE: RefCell<[u32; 1 << SMALL_HASH_BITS]> =
        const { RefCell::new([0u32; 1 << SMALL_HASH_BITS]) };
    static LARGE_HASH_TABLE: RefCell<[u32; 1 << LARGE_HASH_BITS]> =
        const { RefCell::new([0u32; 1 << LARGE_HASH_BITS]) };
}

trait HashIndex: Copy {
    fn zero() -> Self;
    fn to_usize(self) -> usize;
    fn from_usize(pos: usize) -> Self;
}

impl HashIndex for u16 {
    #[inline(always)]
    fn zero() -> Self {
        0
    }
    #[inline(always)]
    fn to_usize(self) -> usize {
        self as usize
    }
    #[inline(always)]
    fn from_usize(pos: usize) -> Self {
        pos as u16
    }
}

impl HashIndex for u32 {
    #[inline(always)]
    fn zero() -> Self {
        0
    }
    #[inline(always)]
    fn to_usize(self) -> usize {
        self as usize
    }
    #[inline(always)]
    fn from_usize(pos: usize) -> Self {
        pos as u32
    }
}

#[inline(always)]
fn hash4<const HASH_BITS: usize>(bytes: u32) -> usize {
    ((bytes.wrapping_mul(0x1E35_A7BD)) >> (32 - HASH_BITS)) as usize & ((1 << HASH_BITS) - 1)
}

pub(super) fn encode_fixed_deflate(
    source: &[u8],
    destination: &mut [u8],
    start_pos: usize,
) -> Option<usize> {
    if source.len() <= SMALL_LIMIT_BYTES {
        return SMALL_HASH_TABLE.with_borrow_mut(|table| {
            encode_with_table::<u16, SMALL_HASH_BITS>(source, destination, start_pos, table)
        });
    }
    if source.len() <= MEDIUM_LIMIT_BYTES {
        return MEDIUM_HASH_TABLE.with_borrow_mut(|table| {
            encode_with_table::<u32, SMALL_HASH_BITS>(source, destination, start_pos, table)
        });
    }
    LARGE_HASH_TABLE.with_borrow_mut(|table| {
        encode_with_table::<u32, LARGE_HASH_BITS>(source, destination, start_pos, table)
    })
}

fn encode_with_table<T: HashIndex, const HASH_BITS: usize>(
    source: &[u8],
    destination: &mut [u8],
    start_pos: usize,
    table: &mut [T],
) -> Option<usize> {
    table.fill(T::zero());

    let len = source.len();
    let mut writer = BitWriter::new(destination, start_pos);
    // bfinal = 1, btype = 01 (fixed huffman)
    writer.write_bits(0b011, 3);

    let mut pos = 0usize;
    while pos + 4 <= len && !writer.overflowed {
        let v = load_u32_le(source, pos);

        if pos > 0 && (v & 0x00FF_FFFF) == (source[pos - 1] as u32).wrapping_mul(0x0001_0101) {
            let prev = source[pos - 1];
            let run = count_run_len(&source[pos..], prev);
            emit_rle_run(&mut writer, run, prev);
            pos += run;
            if pos + 4 <= len {
                let h = hash4::<HASH_BITS>(load_u32_le(source, pos - 1));
                table[h] = T::from_usize(pos - 1);
            }
            continue;
        }

        if (v ^ v.rotate_right(8)) == 0 {
            let byte = source[pos];
            let (lit_code, lit_bits) = LIT_TABLE[byte as usize];
            writer.write_bits(lit_code as u64, lit_bits as u32);
            pos += 1;

            let run = count_run_len(&source[pos..], byte);
            emit_rle_run(&mut writer, run, byte);
            pos += run;
            if pos + 4 <= len {
                let h = hash4::<HASH_BITS>(load_u32_le(source, pos - 1));
                table[h] = T::from_usize(pos - 1);
            }
            continue;
        }

        let h = hash4::<HASH_BITS>(v);
        let cand = table[h].to_usize();
        table[h] = T::from_usize(pos);

        if cand < pos && pos - cand <= MAX_MATCH_DIST && load_u32_le(source, cand) == v {
            let max_len = MAX_MATCH_LEN.min(len - pos);
            let mlen = extend_match(source, cand, pos, max_len);
            let (len_bits_val, len_bits_count) = LEN_TABLE[mlen];
            let (dist_bits_val, dist_bits_count) = encode_distance(pos - cand);
            let combined = (len_bits_val as u64) | ((dist_bits_val as u64) << len_bits_count);
            writer.write_bits(combined, (len_bits_count + dist_bits_count) as u32);

            pos += mlen;
            if pos + 4 <= len {
                let h_prev2 = hash4::<HASH_BITS>(load_u32_le(source, pos - 2));
                table[h_prev2] = T::from_usize(pos - 2);
                let h_prev1 = hash4::<HASH_BITS>(load_u32_le(source, pos - 1));
                table[h_prev1] = T::from_usize(pos - 1);
            }
            continue;
        }

        let (lit_code, lit_bits) = LIT_TABLE[v as u8 as usize];
        writer.write_bits(lit_code as u64, lit_bits as u32);
        pos += 1;
    }

    while pos < len && !writer.overflowed {
        let (lit_code, lit_bits) = LIT_TABLE[source[pos] as usize];
        writer.write_bits(lit_code as u64, lit_bits as u32);
        pos += 1;
    }

    if !writer.overflowed {
        writer.write_bits(0, EOB_BITS);
    }
    writer.finish()
}
