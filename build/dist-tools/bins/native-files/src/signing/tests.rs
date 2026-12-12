// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::fs;
use std::io::Read as _;

use flate2::read::GzDecoder;
use testkit::TempDir;

use crate::signing::{Credentials, base64, encode_file_extension};

#[test]
fn base64_is_the_standard_alphabet_with_padding() {
    for (bytes, text) in [
        (&b""[..], ""),
        (b"f", "Zg=="),
        (b"fo", "Zm8="),
        (b"foo", "Zm9v"),
        (b"foob", "Zm9vYg=="),
        (b"fooba", "Zm9vYmE="),
        (b"foobar", "Zm9vYmFy"),
        (b"\xfb\xff\xfe", "+//+"),
    ] {
        assert_eq!(base64(bytes), text, "{bytes:?}");
    }
}

#[test]
fn a_file_extension_is_the_base64_text_of_the_gzip_bytes() {
    let dir = TempDir::new();
    let entitlements = dir.path().join("entitlements.xml");
    fs::write(&entitlements, "<plist version=\"1.0\"/>\n").unwrap();
    let text = encode_file_extension(&entitlements).unwrap();
    assert_eq!(encode_file_extension(&entitlements).unwrap(), text, "the encoding is deterministic");
    let gzip = decode_base64(&text);
    let mut content = String::new();
    GzDecoder::new(gzip.as_slice()).read_to_string(&mut content).unwrap();
    assert_eq!(content, "<plist version=\"1.0\"/>\n");
}

fn decode_base64(text: &str) -> Vec<u8> {
    const ALPHABET: &[u8] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut bits = 0_u32;
    let mut count = 0;
    let mut bytes = Vec::new();
    for symbol in text.bytes().filter(|symbol| *symbol != b'=') {
        let value = u32::try_from(ALPHABET.iter().position(|letter| *letter == symbol).unwrap()).unwrap();
        bits = bits << 6 | value;
        count += 6;
        if count >= 8 {
            count -= 8;
            bytes.push(u8::try_from(bits >> count & 0xff).unwrap());
        }
    }
    bytes
}

#[test]
fn the_credentials_name_what_is_missing_and_never_a_value() {
    let dir = TempDir::new();
    let path = dir.path().join("credentials");
    testkit::require_error(
        Credentials::read(&path),
        &format!(
            "cannot read the signing credentials {}, which must state SERVICE_ACCOUNT_NAME and SERVICE_ACCOUNT_TOKEN",
            path.display()
        ),
    );
    fs::write(&path, "SERVICE_ACCOUNT_NAME=intellij\n").unwrap();
    testkit::require_error(
        Credentials::read(&path),
        &format!("the signing credentials {} do not state SERVICE_ACCOUNT_TOKEN", path.display()),
    );
    fs::write(&path, "SERVICE_ACCOUNT_NAME=\nSERVICE_ACCOUNT_TOKEN=\n").unwrap();
    testkit::require_error(
        Credentials::read(&path),
        "do not state SERVICE_ACCOUNT_NAME and SERVICE_ACCOUNT_TOKEN",
    );
    fs::write(&path, "SERVICE_ACCOUNT_NAME=intellij\nSERVICE_PASSWORD=secret-value\n").unwrap();
    let error = format!("{:#}", Credentials::read(&path).err().unwrap());
    assert!(
        error.contains("the unknown key SERVICE_PASSWORD") && !error.contains("secret-value"),
        "{error}"
    );
    fs::write(&path, "secret-value\n").unwrap();
    let error = format!("{:#}", Credentials::read(&path).err().unwrap());
    assert!(
        error.contains("a line that is not key=value") && !error.contains("secret-value"),
        "{error}"
    );

    fs::write(
        &path,
        "SERVICE_ACCOUNT_NAME=intellij\nSERVICE_ACCOUNT_TOKEN=token\nSERVICE_URL=https://sign.example\n",
    )
    .unwrap();
    let credentials = Credentials::read(&path).unwrap();
    assert_eq!(
        (credentials.name.as_str(), credentials.token.as_str(), credentials.url.as_deref()),
        ("intellij", "token", Some("https://sign.example"))
    );
}
