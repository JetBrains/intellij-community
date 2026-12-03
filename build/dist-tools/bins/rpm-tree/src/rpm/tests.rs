// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use testkit::testdata;

use super::*;

/// One `newc` header with its name and data, padded as the format requires.
fn entry(name: &str, mode: u32, data: &[u8]) -> Vec<u8> {
    let mut result = format!(
        "070701{:08X}{mode:08X}{:08X}{:08X}{:08X}{:08X}{:08X}{:08X}{:08X}{:08X}{:08X}{:08X}{:08X}",
        1,
        0,
        0,
        1,
        0,
        data.len(),
        0,
        0,
        0,
        0,
        name.len() + 1,
        0
    )
    .into_bytes();
    result.extend_from_slice(name.as_bytes());
    result.push(0);
    while result.len() % 4 != 0 {
        result.push(0);
    }
    result.extend_from_slice(data);
    while result.len() % 4 != 0 {
        result.push(0);
    }
    result
}

#[test]
fn the_archive_gives_files_and_links_without_directories() {
    let mut archive = Vec::new();
    archive.extend(entry("./usr", 0o040_755, b""));
    archive.extend(entry("./usr/lib64/libz.so.1.2.7", 0o100_755, b"zlib"));
    archive.extend(entry("./usr/lib64/libz.so.1", 0o120_777, b"libz.so.1.2.7"));
    archive.extend(entry("TRAILER!!!", 0, b""));
    archive.extend(b"\0\0\0\0trailing padding");
    let entries = cpio_entries(&archive).unwrap();
    assert_eq!(
        entries,
        [
            PayloadEntry {
                path: "usr/lib64/libz.so.1.2.7".to_owned(),
                symlink: false,
                data: b"zlib".to_vec()
            },
            PayloadEntry {
                path: "usr/lib64/libz.so.1".to_owned(),
                symlink: true,
                data: b"libz.so.1.2.7".to_vec()
            },
        ]
    );
}

#[test]
fn an_entry_without_the_dot_prefix_fails() {
    let mut archive = entry("usr/bin/tool", 0o100_755, b"x");
    archive.extend(entry("TRAILER!!!", 0, b""));
    assert_eq!(
        cpio_entries(&archive).unwrap_err().to_string(),
        "the CPIO entry usr/bin/tool does not start with ./"
    );
}

/// `package.rpm` is a lead, a header and an XZ payload of one file, `./usr/share/doc/README` with `hello`.
#[test]
fn the_payload_of_a_package_starts_at_the_xz_magic() {
    let package = std::fs::read(testdata("package.rpm")).unwrap();
    let entries = payload_entries(&package).unwrap();
    assert_eq!(entries.len(), 1);
    assert_eq!(entries[0].path, "usr/share/doc/README");
    assert_eq!(entries[0].data, b"hello\n");
    assert_eq!(
        payload_entries(b"no payload").unwrap_err().to_string(),
        "the package has no XZ payload"
    );
}
