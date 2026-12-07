#[forbid(unsafe_code)]
pub mod element;
#[forbid(unsafe_code)]
pub mod pack;
#[forbid(unsafe_code)]
mod pack_runtime;
#[cfg(test)]
mod tests;
#[forbid(unsafe_code)]
pub mod unpack;
#[forbid(unsafe_code)]
mod unpack_runtime;

use pack::pack_elements_dispatch;
use unpack::unpack_elements_dispatch;

#[unsafe(no_mangle)]
pub unsafe extern "C" fn unpack_longs_to_shorts(
    source_longs: *const u64,
    longs_count: usize,
    destination_shorts: *mut u16,
    element_count: usize,
    bits_per_entry: u32,
    precise: bool,
    big_endian_source: bool,
) -> usize {
    if source_longs.is_null()
        || destination_shorts.is_null()
        || element_count == 0
        || bits_per_entry == 0
        || bits_per_entry > 16
    {
        return 0;
    }

    let source = unsafe { core::slice::from_raw_parts(source_longs, longs_count) };
    let destination = unsafe { core::slice::from_raw_parts_mut(destination_shorts, element_count) };

    if big_endian_source {
        unpack_elements_dispatch::<u16, true>(source, destination, bits_per_entry as usize, precise)
    } else {
        unpack_elements_dispatch::<u16, false>(
            source,
            destination,
            bits_per_entry as usize,
            precise,
        )
    }
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn pack_shorts_to_longs(
    source_shorts: *const u16,
    element_count: usize,
    destination_longs: *mut u64,
    longs_count: usize,
    bits_per_entry: u32,
    precise: bool,
    big_endian_destination: bool,
) -> usize {
    if source_shorts.is_null()
        || destination_longs.is_null()
        || element_count == 0
        || longs_count == 0
        || bits_per_entry == 0
        || bits_per_entry > 16
    {
        return 0;
    }

    let source = unsafe { core::slice::from_raw_parts(source_shorts, element_count) };
    let destination = unsafe { core::slice::from_raw_parts_mut(destination_longs, longs_count) };

    if big_endian_destination {
        pack_elements_dispatch::<u16, true>(source, destination, bits_per_entry as usize, precise)
    } else {
        pack_elements_dispatch::<u16, false>(source, destination, bits_per_entry as usize, precise)
    }
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn unpack_longs_to_longs(
    source_longs: *const u64,
    longs_count: usize,
    destination_longs: *mut u64,
    element_count: usize,
    bits_per_entry: u32,
    precise: bool,
    big_endian_source: bool,
) -> usize {
    if source_longs.is_null()
        || destination_longs.is_null()
        || element_count == 0
        || bits_per_entry == 0
        || bits_per_entry > 64
    {
        return 0;
    }

    let source = unsafe { core::slice::from_raw_parts(source_longs, longs_count) };
    let destination = unsafe { core::slice::from_raw_parts_mut(destination_longs, element_count) };

    if big_endian_source {
        unpack_elements_dispatch::<u64, true>(source, destination, bits_per_entry as usize, precise)
    } else {
        unpack_elements_dispatch::<u64, false>(
            source,
            destination,
            bits_per_entry as usize,
            precise,
        )
    }
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn pack_longs_to_longs(
    source_longs: *const u64,
    element_count: usize,
    destination_longs: *mut u64,
    longs_count: usize,
    bits_per_entry: u32,
    precise: bool,
    big_endian_destination: bool,
) -> usize {
    if source_longs.is_null()
        || destination_longs.is_null()
        || element_count == 0
        || longs_count == 0
        || bits_per_entry == 0
        || bits_per_entry > 64
    {
        return 0;
    }

    let source = unsafe { core::slice::from_raw_parts(source_longs, element_count) };
    let destination = unsafe { core::slice::from_raw_parts_mut(destination_longs, longs_count) };

    if big_endian_destination {
        pack_elements_dispatch::<u64, true>(source, destination, bits_per_entry as usize, precise)
    } else {
        pack_elements_dispatch::<u64, false>(source, destination, bits_per_entry as usize, precise)
    }
}
