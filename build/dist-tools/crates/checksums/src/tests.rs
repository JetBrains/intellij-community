// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use testkit::{TempDir, require_error, write_file};

use crate::{Checksums, JarChecksums, sha1_hex};

const SHA256_ABC: &str = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
const SHA1_ABC: &str = "a9993e364706816aba3e25717850c26c9cd0d89d";

#[test]
fn sha1_matches_rfc_3174_vectors() {
    assert_eq!(sha1_hex(b""), "da39a3ee5e6b4b0d3255bfef95601890afd80709");
    assert_eq!(sha1_hex(b"abc"), SHA1_ABC);
    assert_eq!(
        sha1_hex(b"abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq"),
        "84983e441c3bd26ebaae4aa1f95129e5e54670f1"
    );
    assert_eq!(sha1_hex(&vec![b'a'; 1_000_000]), "34aa973cd4c4daa4f61eeb2bdbad27316534016f");
}

#[test]
fn a_file_has_both_checksums() {
    let temp = TempDir::new();
    let file = temp.path().join("abc");
    write_file(&file, "abc");
    let expected = Checksums {
        sha256: SHA256_ABC.to_owned(),
        sha1: SHA1_ABC.to_owned(),
    };
    assert_eq!(Checksums::of_file(&file).unwrap(), expected);
}

#[test]
fn a_table_with_an_invalid_value_fails() {
    let temp = TempDir::new();
    let file = temp.path().join("table.json");
    let table =
        |version: u32, sha1: &str| format!(r#"{{"version":{version},"jars":{{"lib/a.jar":{{"sha256":"{SHA256_ABC}","sha1":"{sha1}"}}}}}}"#);

    write_file(&file, table(1, SHA1_ABC));
    assert_eq!(JarChecksums::read(&file).unwrap().jars["lib/a.jar"].sha1, SHA1_ABC);

    write_file(&file, table(2, SHA1_ABC));
    require_error(
        JarChecksums::read(&file),
        &format!("{} has the unsupported version 2", file.display()),
    );

    write_file(&file, table(1, "ABC"));
    let error = JarChecksums::read(&file).unwrap_err();
    assert_eq!(
        format!("{error:#}"),
        format!("{}: lib/a.jar: \"ABC\" is not a SHA-1 checksum", file.display())
    );
}
