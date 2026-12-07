pub(super) const MAX_MATCH_DIST: usize = 32768;
pub(super) const MAX_MATCH_LEN: usize = 258;
pub(super) const MIN_MATCH_LEN: usize = 3;
pub(super) const EOB_BITS: u32 = 7;

const fn bit_reverse(mut code: u16, bits: u8) -> u16 {
    let mut rev = 0u16;
    let mut i = 0;
    while i < bits {
        rev = (rev << 1) | (code & 1);
        code >>= 1;
        i += 1;
    }
    rev
}

const fn build_lit_table() -> [(u16, u8); 256] {
    let mut table = [(0u16, 0u8); 256];
    let mut sym = 0usize;
    while sym < 256 {
        if sym <= 143 {
            table[sym] = (bit_reverse(0x30 + sym as u16, 8), 8);
        } else {
            table[sym] = (bit_reverse(0x190 + (sym - 144) as u16, 9), 9);
        }
        sym += 1;
    }
    table
}

const fn build_len_table() -> [(u32, u8); 259] {
    const LEN_BASES: [usize; 29] = [
        3, 4, 5, 6, 7, 8, 9, 10, 11, 13, 15, 17, 19, 23, 27, 31, 35, 43, 51, 59, 67, 83, 99, 115,
        131, 163, 195, 227, 258,
    ];
    const LEN_EXTRA: [u8; 29] = [
        0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3, 3, 4, 4, 4, 4, 5, 5, 5, 5, 0,
    ];

    let mut table = [(0u32, 0u8); 259];
    let mut len = 3usize;
    while len <= 258 {
        let mut sym_idx = 0usize;
        while sym_idx + 1 < 29 && len >= LEN_BASES[sym_idx + 1] {
            sym_idx += 1;
        }
        let sym = 257 + sym_idx;
        let extra_bits = LEN_EXTRA[sym_idx];
        let extra_val = (len - LEN_BASES[sym_idx]) as u32;
        let (raw_code, code_bits) = if sym <= 279 {
            ((sym - 256) as u16, 7u8)
        } else {
            ((0xC0 + (sym - 280)) as u16, 8u8)
        };
        let rev = bit_reverse(raw_code, code_bits) as u32;
        table[len] = (rev | (extra_val << code_bits), code_bits + extra_bits);
        len += 1;
    }
    table
}

const fn encode_dist_const(dist: usize) -> (u32, u8) {
    if dist <= 4 {
        let rev = bit_reverse((dist - 1) as u16, 5) as u32;
        return (rev, 5);
    }
    let d = (dist - 1) as u32;
    let msb = 31 - d.leading_zeros();
    let extra_bits = msb - 1;
    let second_bit = (d >> extra_bits) & 1;
    let sym = (msb << 1) + second_bit;
    let extra_val = d & ((1u32 << extra_bits) - 1);
    let rev = bit_reverse(sym as u16, 5) as u32;
    (rev | (extra_val << 5), (5 + extra_bits) as u8)
}

const fn build_dist_small_table() -> [(u32, u8); 513] {
    let mut table = [(0u32, 0u8); 513];
    let mut dist = 1usize;
    while dist <= 512 {
        table[dist] = encode_dist_const(dist);
        dist += 1;
    }
    table
}

pub(super) const LIT_TABLE: [(u16, u8); 256] = build_lit_table();
pub(super) const LEN_TABLE: [(u32, u8); 259] = build_len_table();
const DIST_SMALL: [(u32, u8); 513] = build_dist_small_table();

// length 258 (0xA3 in 8 bits) + distance 1 (0 in 5 bits) = 0xA3 in 13 bits
pub(super) const LEN_258_DIST_1_CODE: u64 = LEN_TABLE[258].0 as u64;
pub(super) const LEN_258_DIST_1_BITS: u32 = (LEN_TABLE[258].1 + 5) as u32;
pub(super) const LEN_258_DIST_1_X2_CODE: u64 =
    LEN_258_DIST_1_CODE | (LEN_258_DIST_1_CODE << LEN_258_DIST_1_BITS);
pub(super) const LEN_258_DIST_1_X2_BITS: u32 = LEN_258_DIST_1_BITS * 2;

#[inline(always)]
pub(super) fn encode_distance(dist: usize) -> (u32, u8) {
    if dist <= 512 {
        DIST_SMALL[dist]
    } else {
        encode_dist_const(dist)
    }
}
