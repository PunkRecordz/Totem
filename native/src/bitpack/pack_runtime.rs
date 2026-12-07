use super::element::{encode_u64, PackElement};
use super::pack::pack_spanning_tail;

#[inline(always)]
pub(super) fn pack_runtime<T: PackElement, const BIG_ENDIAN: bool>(
    source: &[T],
    destination_longs: &mut [u64],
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
        let mut source_iter = source.iter();

        for dest_word in destination_longs.iter_mut() {
            let mut word: u64 = 0;
            let mut bit_index = 0;

            for _ in 0..entries_per_long {
                let Some(&element) = source_iter.next() else {
                    break;
                };
                let value = element.to_u64() & mask;
                word |= value << bit_index;
                bit_index += bits_per_entry;
            }

            *dest_word = encode_u64::<BIG_ENDIAN>(word);
        }

        return destination_longs.len();
    }

    pack_spanning_tail::<T, BIG_ENDIAN>(source, destination_longs, bits_per_entry, mask, 0, 0, 0)
}
