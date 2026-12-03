// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::collections::BTreeMap;

use super::*;

/// A 64-bit little-endian shared object with a string table, a dynamic section that needs `needed`, and a dynamic symbol
/// table with one exported function in the section of the kind `function_section_kind`.
fn shared_object(needed: &[&str], function_section_kind: u32) -> Vec<u8> {
    let mut strings = vec![0u8];
    let mut offsets = Vec::new();
    for name in needed {
        offsets.push(strings.len() as u64);
        strings.extend_from_slice(name.as_bytes());
        strings.push(0);
    }
    let mut dynamic = Vec::new();
    for offset in &offsets {
        dynamic.extend_from_slice(&DT_NEEDED.to_le_bytes());
        dynamic.extend_from_slice(&offset.to_le_bytes());
    }
    dynamic.extend_from_slice(&[0; 16]);
    // The null symbol, then one global function in section 4.
    let mut symbols = vec![0u8; 24];
    let mut function = vec![0u8; 24];
    function[4] = (STB_GLOBAL << 4) | STT_FUNC;
    function[6..8].copy_from_slice(&4u16.to_le_bytes());
    symbols.extend(function);

    let mut file = vec![0u8; 64];
    file[..4].copy_from_slice(b"\x7fELF");
    file[4] = 2;
    file[5] = 1;
    let strings_offset = file.len();
    file.extend(&strings);
    let dynamic_offset = file.len();
    file.extend(&dynamic);
    let symbols_offset = file.len();
    file.extend(&symbols);
    let headers_offset = file.len();
    // Sections: null, the string table, the dynamic section, the symbols, the section of the function.
    let sections: [(u32, usize, usize, u32, u64); 5] = [
        (0, 0, 0, 0, 0),
        (3, strings_offset, strings.len(), 0, 0),
        (SHT_DYNAMIC, dynamic_offset, dynamic.len(), 1, 16),
        (SHT_DYNSYM, symbols_offset, symbols.len(), 1, 24),
        (function_section_kind, 0, 0, 0, 0),
    ];
    for (kind, offset, size, link, entry_size) in sections {
        let mut header = vec![0u8; 64];
        header[4..8].copy_from_slice(&kind.to_le_bytes());
        header[0x18..0x20].copy_from_slice(&(offset as u64).to_le_bytes());
        header[0x20..0x28].copy_from_slice(&(size as u64).to_le_bytes());
        header[0x28..0x2C].copy_from_slice(&link.to_le_bytes());
        header[0x38..0x40].copy_from_slice(&entry_size.to_le_bytes());
        file.extend(header);
    }
    file[0x28..0x30].copy_from_slice(&(headers_offset as u64).to_le_bytes());
    file[0x3A..0x3C].copy_from_slice(&64u16.to_le_bytes());
    file[0x3C..0x3E].copy_from_slice(&5u16.to_le_bytes());
    file
}

#[test]
fn the_needed_libraries_keep_their_order() {
    let object = shared_object(&["libz.so.1", "libc.so.6", "libz.so.1"], SHT_PROGBITS);
    assert_eq!(needed_libraries("libpng.so", &object).unwrap(), ["libz.so.1", "libc.so.6"]);
}

#[test]
fn an_exported_function_outside_a_progbits_section_fails() {
    let object = shared_object(&[], 8);
    assert_eq!(
        needed_libraries("libbad.so", &object).unwrap_err().to_string(),
        "Unhandled symbol section type 8 in libbad.so"
    );
    assert_eq!(
        needed_libraries("text", b"text file").unwrap_err().to_string(),
        "text is not an ELF file"
    );
}

fn libraries(entries: &[(&str, &[&str])]) -> BTreeMap<String, Vec<String>> {
    entries
        .iter()
        .map(|(name, needed)| ((*name).to_owned(), needed.iter().map(|needed| (*needed).to_owned()).collect()))
        .collect()
}

#[test]
fn a_library_comes_after_the_libraries_that_it_needs() {
    let order = load_order(&libraries(&[
        ("libX11.so.6", &["libxcb.so.1", "libc.so.6"]),
        ("libXau.so.6", &[]),
        ("libxcb.so.1", &["libXau.so.6"]),
        ("libEGL.so.1", &["libGLdispatch.so.0"]),
        ("libGLdispatch.so.0", &[]),
    ]))
    .unwrap();
    assert_eq!(
        order,
        ["libGLdispatch.so.0", "libEGL.so.1", "libXau.so.6", "libxcb.so.1", "libX11.so.6"]
    );
}

#[test]
fn a_cycle_fails() {
    let error = load_order(&libraries(&[("liba.so", &["libb.so"]), ("libb.so", &["liba.so"])])).unwrap_err();
    assert_eq!(
        error.to_string(),
        "Cycle detected in library dependencies: liba.so->libb.so->liba.so"
    );
}
