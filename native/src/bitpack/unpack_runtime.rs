use super::element::{decode_u64, UnpackElement};
use super::unpack::unpack_spanning_tail;

#[inline(always)]
pub(super) fn unpack_runtime<T: UnpackElement, const BIG_ENDIAN: bool>(
    source_longs: &[u64],
    destination: &mut [T],
    bits_per_entry: usize,
    precise: bool,
) -> usize {
    let mask: u64 = if bits_per_entry >= 64 {
        u64::MAX
    } else {
        (1u64 << bits_per_entry) - 1
    };

    if !precise {
        let entries_per_long = 64 / bits_per_entry;
        let unpacked_size = core::cmp::min(
            source_longs.len().saturating_mul(entries_per_long),
            destination.len(),
        );
        let mut out_iter = destination[..unpacked_size].iter_mut();

        for &raw_word in source_longs {
            let word = decode_u64::<BIG_ENDIAN>(raw_word);
            let mut bit_index = 0;

            for _ in 0..entries_per_long {
                let Some(slot) = out_iter.next() else {
                    break;
                };
                *slot = T::from_u64((word >> bit_index) & mask);
                bit_index += bits_per_entry;
            }
        }

        destination[unpacked_size..].fill(T::ZERO);
        return unpacked_size;
    }

    let (remaining_longs, current_word) = if let Some((&first, rest)) = source_longs.split_first() {
        (rest, decode_u64::<BIG_ENDIAN>(first))
    } else {
        (&[][..], 0)
    };

    unpack_spanning_tail::<T, BIG_ENDIAN>(
        remaining_longs,
        destination,
        bits_per_entry,
        mask,
        current_word,
        0,
    );

    destination.len()
}
