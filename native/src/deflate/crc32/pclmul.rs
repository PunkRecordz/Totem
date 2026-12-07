use super::crc32_scalar;

#[target_feature(enable = "pclmulqdq,sse4.1")]
pub(super) unsafe fn crc32_pclmulqdq(initial: u32, data: &[u8]) -> u32 {
    use core::arch::x86_64::*;

    const K1: i64 = 0x154442bd4_u64 as i64;
    const K2: i64 = 0x1c6e41596_u64 as i64;
    const K3: i64 = 0x1751997d0_u64 as i64;
    const K4: i64 = 0x0ccaa009e_u64 as i64;
    const K5: i64 = 0x163cd6124_u64 as i64;
    const MU: i64 = 0x1f7011641_u64 as i64;
    const POLY: i64 = 0x1db710641_u64 as i64;

    let mut ptr = data.as_ptr();
    let mut len = data.len();

    let mut x0 = unsafe { _mm_loadu_si128(ptr as *const __m128i) };
    let mut x1 = unsafe { _mm_loadu_si128(ptr.add(16) as *const __m128i) };
    let mut x2 = unsafe { _mm_loadu_si128(ptr.add(32) as *const __m128i) };
    let mut x3 = unsafe { _mm_loadu_si128(ptr.add(48) as *const __m128i) };

    x0 = _mm_xor_si128(x0, _mm_cvtsi32_si128((!initial) as i32));
    ptr = unsafe { ptr.add(64) };
    len -= 64;

    let k12 = _mm_set_epi64x(K2, K1);
    while len >= 64 {
        let y0 = unsafe { _mm_loadu_si128(ptr as *const __m128i) };
        let y1 = unsafe { _mm_loadu_si128(ptr.add(16) as *const __m128i) };
        let y2 = unsafe { _mm_loadu_si128(ptr.add(32) as *const __m128i) };
        let y3 = unsafe { _mm_loadu_si128(ptr.add(48) as *const __m128i) };

        let t0 = _mm_clmulepi64_si128(x0, k12, 0x11);
        let t1 = _mm_clmulepi64_si128(x1, k12, 0x11);
        let t2 = _mm_clmulepi64_si128(x2, k12, 0x11);
        let t3 = _mm_clmulepi64_si128(x3, k12, 0x11);

        x0 = _mm_xor_si128(y0, _mm_xor_si128(t0, _mm_clmulepi64_si128(x0, k12, 0x00)));
        x1 = _mm_xor_si128(y1, _mm_xor_si128(t1, _mm_clmulepi64_si128(x1, k12, 0x00)));
        x2 = _mm_xor_si128(y2, _mm_xor_si128(t2, _mm_clmulepi64_si128(x2, k12, 0x00)));
        x3 = _mm_xor_si128(y3, _mm_xor_si128(t3, _mm_clmulepi64_si128(x3, k12, 0x00)));

        ptr = unsafe { ptr.add(64) };
        len -= 64;
    }

    let k34 = _mm_set_epi64x(K4, K3);

    let mut t = _mm_clmulepi64_si128(x0, k34, 0x11);
    x1 = _mm_xor_si128(x1, _mm_xor_si128(t, _mm_clmulepi64_si128(x0, k34, 0x00)));

    t = _mm_clmulepi64_si128(x1, k34, 0x11);
    x2 = _mm_xor_si128(x2, _mm_xor_si128(t, _mm_clmulepi64_si128(x1, k34, 0x00)));

    t = _mm_clmulepi64_si128(x2, k34, 0x11);
    let mut acc = _mm_xor_si128(x3, _mm_xor_si128(t, _mm_clmulepi64_si128(x2, k34, 0x00)));

    while len >= 16 {
        let y = unsafe { _mm_loadu_si128(ptr as *const __m128i) };
        let hi = _mm_clmulepi64_si128(acc, k34, 0x11);
        acc = _mm_xor_si128(y, _mm_xor_si128(hi, _mm_clmulepi64_si128(acc, k34, 0x00)));
        ptr = unsafe { ptr.add(16) };
        len -= 16;
    }

    let fold_lo = _mm_clmulepi64_si128(acc, k34, 0x10);
    let x = _mm_xor_si128(_mm_srli_si128(acc, 8), fold_lo);

    let mask32 = _mm_set_epi32(0, 0, 0, -1);
    let k5 = _mm_set_epi64x(0, K5);
    let x_lo32 = _mm_and_si128(x, mask32);
    let x64 = _mm_xor_si128(_mm_srli_si128(x, 4), _mm_clmulepi64_si128(x_lo32, k5, 0x00));

    let poly_mu = _mm_set_epi64x(POLY, MU);
    let q1 = _mm_clmulepi64_si128(_mm_and_si128(x64, mask32), poly_mu, 0x00);
    let q2 = _mm_clmulepi64_si128(_mm_and_si128(q1, mask32), poly_mu, 0x10);
    let reduced = _mm_xor_si128(x64, q2);
    let crc = !(_mm_extract_epi32(reduced, 1) as u32);

    if len == 0 {
        return crc;
    }

    let tail = unsafe { core::slice::from_raw_parts(ptr, len) };
    crc32_scalar(crc, tail)
}
