use super::tables::{
    LEN_258_DIST_1_BITS, LEN_258_DIST_1_CODE, LEN_258_DIST_1_X2_BITS, LEN_258_DIST_1_X2_CODE,
    LEN_TABLE, LIT_TABLE, MAX_MATCH_LEN, MIN_MATCH_LEN,
};

pub(super) struct BitWriter<'a> {
    out: &'a mut [u8],
    pos: usize,
    acc: u64,
    nbits: u32,
    pub(super) overflowed: bool,
}

impl<'a> BitWriter<'a> {
    #[inline(always)]
    pub(super) fn new(out: &'a mut [u8], start_pos: usize) -> Self {
        Self {
            out,
            pos: start_pos,
            acc: 0,
            nbits: 0,
            overflowed: false,
        }
    }

    #[inline(always)]
    fn flush32(&mut self) {
        if self.pos + 4 > self.out.len() {
            self.overflowed = true;
            return;
        }
        self.out[self.pos..self.pos + 4].copy_from_slice(&(self.acc as u32).to_le_bytes());
        self.pos += 4;
        self.acc >>= 32;
        self.nbits -= 32;
    }

    #[inline(always)]
    pub(super) fn write_bits(&mut self, value: u64, count: u32) {
        debug_assert!(count <= 32);
        self.acc |= value << self.nbits;
        self.nbits += count;
        if self.nbits >= 32 {
            self.flush32();
        }
    }

    #[inline(always)]
    pub(super) fn finish(mut self) -> Option<usize> {
        if self.overflowed {
            return None;
        }
        while self.nbits > 0 {
            if self.pos >= self.out.len() {
                return None;
            }
            self.out[self.pos] = self.acc as u8;
            self.pos += 1;
            self.acc >>= 8;
            self.nbits = self.nbits.saturating_sub(8);
        }
        Some(self.pos)
    }
}

fn write_stored_blocks(source: &[u8], destination: &mut [u8]) -> Option<usize> {
    let block_count = source.len().div_ceil(65_535).max(1);
    let total_bytes = block_count * 5 + source.len();
    if total_bytes > destination.len() {
        return None;
    }

    let mut dst_pos = 0usize;
    if source.is_empty() {
        destination[..5].copy_from_slice(&[0x01, 0x00, 0x00, 0xFF, 0xFF]);
        return Some(5);
    }

    let mut src_pos = 0usize;
    while src_pos < source.len() {
        let chunk_len = (source.len() - src_pos).min(65_535);
        let is_final = if src_pos + chunk_len == source.len() { 0x01u8 } else { 0x00u8 };
        let len_u16 = chunk_len as u16;
        let nlen_u16 = !len_u16;

        destination[dst_pos] = is_final;
        destination[dst_pos + 1..dst_pos + 3].copy_from_slice(&len_u16.to_le_bytes());
        destination[dst_pos + 3..dst_pos + 5].copy_from_slice(&nlen_u16.to_le_bytes());
        dst_pos += 5;

        destination[dst_pos..dst_pos + chunk_len].copy_from_slice(&source[src_pos..src_pos + chunk_len]);
        dst_pos += chunk_len;
        src_pos += chunk_len;
    }

    Some(dst_pos)
}

pub(super) fn write_stored_gzip(source: &[u8], crc: u32, destination: &mut [u8]) -> Option<usize> {
    if destination.len() < 18 {
        return None;
    }
    destination[..10].copy_from_slice(&[0x1F, 0x8B, 0x08, 0x00, 0, 0, 0, 0, 0x04, 0xFF]);
    let limit = destination.len() - 8;
    let body_len = write_stored_blocks(source, &mut destination[10..limit])?;
    let trailer = 10 + body_len;

    destination[trailer..trailer + 4].copy_from_slice(&crc.to_le_bytes());
    destination[trailer + 4..trailer + 8].copy_from_slice(&(source.len() as u32).to_le_bytes());
    Some(trailer + 8)
}

pub(super) fn write_stored_zlib(source: &[u8], adler: u32, destination: &mut [u8]) -> Option<usize> {
    if destination.len() < 6 {
        return None;
    }
    destination[..2].copy_from_slice(&[0x78, 0x01]);
    let limit = destination.len() - 4;
    let body_len = write_stored_blocks(source, &mut destination[2..limit])?;
    let trailer = 2 + body_len;

    destination[trailer..trailer + 4].copy_from_slice(&adler.to_be_bytes());
    Some(trailer + 4)
}

#[inline(always)]
pub(super) fn emit_rle_run(writer: &mut BitWriter<'_>, mut run: usize, prev_byte: u8) {
    while run >= MAX_MATCH_LEN * 2 {
        writer.write_bits(LEN_258_DIST_1_X2_CODE, LEN_258_DIST_1_X2_BITS);
        run -= MAX_MATCH_LEN * 2;
        if writer.overflowed {
            return;
        }
    }
    if run >= MAX_MATCH_LEN {
        writer.write_bits(LEN_258_DIST_1_CODE, LEN_258_DIST_1_BITS);
        run -= MAX_MATCH_LEN;
    }
    if run >= MIN_MATCH_LEN {
        let (len_code, len_bits) = LEN_TABLE[run];
        writer.write_bits(len_code as u64, (len_bits + 5) as u32);
    } else {
        let (lit_code, lit_bits) = LIT_TABLE[prev_byte as usize];
        for _ in 0..run {
            writer.write_bits(lit_code as u64, lit_bits as u32);
        }
    }
}
