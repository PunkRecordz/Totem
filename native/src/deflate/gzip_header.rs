use super::crc32;

pub(crate) fn parse_gzip_header_strict(source: &[u8]) -> Result<usize, ()> {
    if source.len() < 18 || source[0] != 0x1F || source[1] != 0x8B || source[2] != 0x08 {
        return Err(());
    }

    let flags = source[3];
    if (flags & 0xE0) != 0 {
        return Err(());
    }

    let limit = source.len() - 8;
    let mut cursor = skip_gzip_options(source, flags, limit, true).ok_or(())?;

    if (flags & 0x02) != 0 {
        if cursor + 2 > limit {
            return Err(());
        }
        let expected_hcrc = u16::from_le_bytes([source[cursor], source[cursor + 1]]);
        let actual_hcrc = crc32::crc32_slice(&source[..cursor]) as u16;
        if expected_hcrc != actual_hcrc {
            return Err(());
        }
        cursor += 2;
    }

    if cursor > limit {
        return Err(());
    }

    Ok(cursor)
}

pub(crate) fn parse_prefix_header(source: &[u8]) -> Option<(usize, bool)> {
    if source.len() >= 2
        && source[0] == 0x78
        && matches!(source[1], 0x01 | 0x5E | 0x9C | 0xDA)
    {
        return Some((2, false));
    }

    if source.len() < 10 || source[0] != 0x1F || source[1] != 0x8B || source[2] != 0x08 {
        return None;
    }

    let flags = source[3];
    let mut cursor = skip_gzip_options(source, flags, source.len(), false)?;
    if (flags & 0x02) != 0 {
        cursor = cursor.checked_add(2)?;
        if cursor > source.len() {
            return None;
        }
    }

    Some((cursor, true))
}

fn skip_gzip_options(
    source: &[u8],
    flags: u8,
    limit: usize,
    validate_fhcrc_bounds: bool,
) -> Option<usize> {
    let mut cursor = 10usize;

    if (flags & 0x04) != 0 {
        if cursor + 2 > limit {
            return None;
        }
        let extra_len = u16::from_le_bytes([source[cursor], source[cursor + 1]]) as usize;
        cursor = cursor.checked_add(2)?.checked_add(extra_len)?;
        if cursor > limit {
            return None;
        }
    }

    if (flags & 0x08) != 0 {
        let nul_pos = source[cursor..limit].iter().position(|&byte| byte == 0)?;
        cursor += nul_pos + 1;
    }

    if (flags & 0x10) != 0 {
        let nul_pos = source[cursor..limit].iter().position(|&byte| byte == 0)?;
        cursor += nul_pos + 1;
    }

    if validate_fhcrc_bounds && (flags & 0x02) != 0 && cursor + 2 > limit {
        return None;
    }

    Some(cursor)
}
