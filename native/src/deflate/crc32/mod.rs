mod combine;
#[cfg(target_arch = "x86_64")]
mod pclmul;
#[cfg(test)]
mod tests;

use rayon::prelude::*;

pub use combine::crc32_combine;

pub(crate) const CRC32_POLY: u32 = 0xEDB8_8320;
const PARALLEL_CRC32_THRESHOLD_BYTES: usize = 512 * 1024;

const fn build_slice_by_8_tables() -> [[u32; 256]; 8] {
    let mut tables = [[0u32; 256]; 8];

    let mut byte_index = 0usize;
    while byte_index < 256 {
        let mut crc = byte_index as u32;
        let mut bit = 0;
        while bit < 8 {
            crc = if (crc & 1) != 0 {
                (crc >> 1) ^ CRC32_POLY
            } else {
                crc >> 1
            };
            bit += 1;
        }
        tables[0][byte_index] = crc;
        byte_index += 1;
    }

    let mut table_index = 1usize;
    while table_index < 8 {
        let mut i = 0usize;
        while i < 256 {
            let prev = tables[table_index - 1][i];
            tables[table_index][i] = (prev >> 8) ^ tables[0][(prev & 0xFF) as usize];
            i += 1;
        }
        table_index += 1;
    }

    tables
}

const CRC_TABLES: [[u32; 256]; 8] = build_slice_by_8_tables();

pub fn crc32_scalar(initial: u32, data: &[u8]) -> u32 {
    let mut crc = !initial;
    let (chunks, remainder) = data.as_chunks::<8>();

    for chunk in chunks {
        let lo = u32::from_le_bytes([chunk[0], chunk[1], chunk[2], chunk[3]]) ^ crc;
        let hi = u32::from_le_bytes([chunk[4], chunk[5], chunk[6], chunk[7]]);

        crc = CRC_TABLES[7][(lo & 0xFF) as usize]
            ^ CRC_TABLES[6][((lo >> 8) & 0xFF) as usize]
            ^ CRC_TABLES[5][((lo >> 16) & 0xFF) as usize]
            ^ CRC_TABLES[4][(lo >> 24) as usize]
            ^ CRC_TABLES[3][(hi & 0xFF) as usize]
            ^ CRC_TABLES[2][((hi >> 8) & 0xFF) as usize]
            ^ CRC_TABLES[1][((hi >> 16) & 0xFF) as usize]
            ^ CRC_TABLES[0][(hi >> 24) as usize];
    }

    for &byte in remainder {
        crc = (crc >> 8) ^ CRC_TABLES[0][((crc ^ (byte as u32)) & 0xFF) as usize];
    }

    !crc
}

#[inline]
pub fn crc32_slice(data: &[u8]) -> u32 {
    crc32_update(0, data)
}

#[inline]
pub fn crc32_update(initial: u32, data: &[u8]) -> u32 {
    #[cfg(target_arch = "x86_64")]
    if data.len() >= 64
        && is_x86_feature_detected!("pclmulqdq")
        && is_x86_feature_detected!("sse4.1")
    {
        return unsafe { pclmul::crc32_pclmulqdq(initial, data) };
    }

    crc32_scalar(initial, data)
}

pub fn crc32_parallel(data: &[u8]) -> u32 {
    let threads = crate::pool::bandwidth_worker_count();
    if data.len() < PARALLEL_CRC32_THRESHOLD_BYTES
        || threads <= 1
        || rayon::current_thread_index().is_some()
    {
        return crc32_slice(data);
    }

    let chunk_size = data.len().div_ceil(threads);
    let results: Vec<(u32, usize)> = crate::pool::install(|| {
        data.par_chunks(chunk_size)
            .map(|chunk| (crc32_slice(chunk), chunk.len()))
            .collect()
    });

    let mut combined = 0u32;
    for (part_crc, part_len) in results {
        combined = crc32_combine(combined, part_crc, part_len);
    }
    combined
}
