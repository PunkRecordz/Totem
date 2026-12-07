use super::skip_leaf::{advance, read_be_i32, read_be_u16, skip_leaf_tag, NbtSkipError};
use super::skip_stack::{ContainerFrame, ContainerStack};

pub const MAX_NBT_DEPTH: u32 = 512;

#[inline(always)]
fn skip_or_push_tag<'a>(
    type_id: u8,
    rem: &'a [u8],
    depth: &mut u32,
    stack: &mut ContainerStack,
) -> Result<&'a [u8], NbtSkipError> {
    if *depth > MAX_NBT_DEPTH {
        return Err(NbtSkipError::DepthExceeded);
    }

    match type_id {
        9 => {
            let (&elem_type, after_type) = rem.split_first().ok_or(NbtSkipError::Truncated)?;
            let (count, payload) = read_be_i32(after_type)?;
            let ucount = usize::try_from(count).map_err(|_| NbtSkipError::Malformed)?;
            if ucount == 0 {
                return Ok(payload);
            }
            if elem_type == 0 || elem_type > 12 {
                return Err(NbtSkipError::Malformed);
            }
            if *depth + 1 > MAX_NBT_DEPTH {
                return Err(NbtSkipError::DepthExceeded);
            }
            match elem_type {
                1 => advance(payload, ucount),
                2 => advance(payload, ucount.checked_mul(2).ok_or(NbtSkipError::Malformed)?),
                3 | 5 => advance(payload, ucount.checked_mul(4).ok_or(NbtSkipError::Malformed)?),
                4 | 6 => advance(payload, ucount.checked_mul(8).ok_or(NbtSkipError::Malformed)?),
                _ => {
                    stack.push(ContainerFrame::List {
                        elem_type,
                        remaining: ucount,
                    });
                    *depth += 1;
                    Ok(payload)
                }
            }
        }
        10 => {
            stack.push(ContainerFrame::Compound);
            *depth += 1;
            Ok(rem)
        }
        _ => skip_leaf_tag(type_id, rem),
    }
}

#[inline(always)]
pub fn skip_nbt_tag(
    type_id: u8,
    rem: &[u8],
    initial_depth: u32,
) -> Result<&[u8], NbtSkipError> {
    if initial_depth > MAX_NBT_DEPTH {
        return Err(NbtSkipError::DepthExceeded);
    }
    if type_id != 9 && type_id != 10 {
        return skip_leaf_tag(type_id, rem);
    }

    let mut depth = initial_depth;
    let mut stack = ContainerStack::new();
    let mut curr = skip_or_push_tag(type_id, rem, &mut depth, &mut stack)?;

    while !stack.is_empty() {
        match stack.top() {
            ContainerFrame::Compound => {
                let (&field_type, after_type) = curr.split_first().ok_or(NbtSkipError::Truncated)?;
                if field_type == 0 {
                    curr = after_type;
                    stack.pop();
                    depth -= 1;
                    continue;
                }
                if field_type > 12 {
                    return Err(NbtSkipError::Malformed);
                }
                let (name_len, after_name_len) = read_be_u16(after_type)?;
                let value_rem = advance(after_name_len, name_len as usize)?;
                curr = skip_or_push_tag(field_type, value_rem, &mut depth, &mut stack)?;
            }
            ContainerFrame::List { elem_type, remaining } => {
                if remaining == 0 {
                    stack.pop();
                    depth -= 1;
                    continue;
                }
                if let ContainerFrame::List { remaining: slot_remaining, .. } = stack.top_mut() {
                    *slot_remaining = remaining - 1;
                }
                curr = skip_or_push_tag(elem_type, curr, &mut depth, &mut stack)?;
            }
        }
    }

    Ok(curr)
}
