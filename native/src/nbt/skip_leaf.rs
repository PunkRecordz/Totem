#[derive(Copy, Clone, PartialEq, Eq)]
pub enum NbtSkipError {
    Truncated,
    Malformed,
    DepthExceeded,
}

#[inline(always)]
pub fn advance(rem: &[u8], bytes: usize) -> Result<&[u8], NbtSkipError> {
    rem.get(bytes..).ok_or(NbtSkipError::Truncated)
}

#[inline(always)]
pub fn read_be_u16(rem: &[u8]) -> Result<(u16, &[u8]), NbtSkipError> {
    let (bytes, rest) = rem.split_first_chunk::<2>().ok_or(NbtSkipError::Truncated)?;
    Ok((u16::from_be_bytes(*bytes), rest))
}

#[inline(always)]
pub fn read_be_i32(rem: &[u8]) -> Result<(i32, &[u8]), NbtSkipError> {
    let (bytes, rest) = rem.split_first_chunk::<4>().ok_or(NbtSkipError::Truncated)?;
    Ok((i32::from_be_bytes(*bytes), rest))
}

#[inline(always)]
pub fn skip_leaf_tag(type_id: u8, rem: &[u8]) -> Result<&[u8], NbtSkipError> {
    match type_id {
        0 => Ok(rem),
        1 => advance(rem, 1),
        2 => advance(rem, 2),
        3 | 5 => advance(rem, 4),
        4 | 6 => advance(rem, 8),
        7 => {
            let (len, payload) = read_be_i32(rem)?;
            let byte_len = usize::try_from(len).map_err(|_| NbtSkipError::Malformed)?;
            advance(payload, byte_len)
        }
        8 => {
            let (len, payload) = read_be_u16(rem)?;
            advance(payload, len as usize)
        }
        11 => {
            let (len, payload) = read_be_i32(rem)?;
            let count = usize::try_from(len).map_err(|_| NbtSkipError::Malformed)?;
            let byte_len = count.checked_mul(4).ok_or(NbtSkipError::Malformed)?;
            advance(payload, byte_len)
        }
        12 => {
            let (len, payload) = read_be_i32(rem)?;
            let count = usize::try_from(len).map_err(|_| NbtSkipError::Malformed)?;
            let byte_len = count.checked_mul(8).ok_or(NbtSkipError::Malformed)?;
            advance(payload, byte_len)
        }
        _ => Err(NbtSkipError::Malformed),
    }
}

#[inline(always)]
pub fn validate_matched_tag(type_id: u8, rem: &[u8]) -> Result<(), NbtSkipError> {
    match type_id {
        9 => {
            let (&elem_type, after_type) = rem.split_first().ok_or(NbtSkipError::Truncated)?;
            let (count, payload) = read_be_i32(after_type)?;
            let ucount = usize::try_from(count).map_err(|_| NbtSkipError::Malformed)?;
            if ucount == 0 {
                return Ok(());
            }
            if elem_type == 0 || elem_type > 12 {
                return Err(NbtSkipError::Malformed);
            }
            match elem_type {
                1 => {
                    advance(payload, ucount)?;
                }
                2 => {
                    let bytes = ucount.checked_mul(2).ok_or(NbtSkipError::Malformed)?;
                    advance(payload, bytes)?;
                }
                3 | 5 => {
                    let bytes = ucount.checked_mul(4).ok_or(NbtSkipError::Malformed)?;
                    advance(payload, bytes)?;
                }
                4 | 6 => {
                    let bytes = ucount.checked_mul(8).ok_or(NbtSkipError::Malformed)?;
                    advance(payload, bytes)?;
                }
                _ => {}
            }
            Ok(())
        }
        10 => {
            let (&first_type, _) = rem.split_first().ok_or(NbtSkipError::Truncated)?;
            if first_type > 12 {
                return Err(NbtSkipError::Malformed);
            }
            Ok(())
        }
        _ => {
            let _ = skip_leaf_tag(type_id, rem)?;
            Ok(())
        }
    }
}
