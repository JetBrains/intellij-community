// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

#[cfg(unix)]
use std::borrow::Cow;
use std::fs;
use std::io::Read as _;
#[cfg(unix)]
use std::path::PathBuf;

use flate2::read::GzDecoder;
#[cfg(unix)]
use jarpack::NativeFile;
use testkit::TempDir;
#[cfg(unix)]
use testkit::native::{MH_DYLIB, MachOSignature, mac_signature, mach_o};

#[cfg(unix)]
use crate::PlannedFile;
#[cfg(unix)]
use crate::signing::{MAX_CONCURRENT_SIGNINGS, SignPolicy, Signing, sign_with_policy_with_sleep};
use crate::signing::{base64, encode_file_extension};
#[cfg(unix)]
use crate::test_support::options_text;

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

#[cfg(unix)]
fn write_executable_script(path: &std::path::Path, script: &str) {
    fs::write(path, script).unwrap();
    testkit::set_mode(path, 0o755);
}

#[cfg(unix)]
fn write_signing_config(dir: &TempDir, client: PathBuf) -> Signing {
    let entitlements = dir.path().join("entitlements.xml");
    fs::write(&entitlements, "<plist/>\n").unwrap();
    let options = dir.path().join("options.txt");
    fs::write(&options, options_text(&entitlements)).unwrap();
    let credentials = dir.path().join("credentials");
    fs::write(&credentials, "SERVICE_ACCOUNT_NAME=intellij\nSERVICE_ACCOUNT_TOKEN=token\n").unwrap();
    Signing {
        client,
        options,
        credentials,
        signed_files: dir.path().join("signed.txt"),
    }
}

#[cfg(unix)]
fn planned_file(relative_path: String, data: Vec<u8>) -> PlannedFile<'static> {
    PlannedFile {
        file: NativeFile {
            entry_name: relative_path.clone(),
            relative_path,
            mode: 0o644,
        },
        data: Cow::Owned(data),
    }
}

#[cfg(unix)]
#[test]
fn sign_with_policy_limits_concurrency_and_preserves_order() {
    let dir = TempDir::new();
    let state_dir = dir.path().join("state");
    fs::create_dir_all(&state_dir).unwrap();
    let client = dir.path().join("codesign-client");
    write_executable_script(
        &client,
        &format!(
            "#!/bin/sh\n\
             set -eu\n\
             for arg in \"$@\"; do\n\
               case \"$arg\" in\n\
                 -signed-files-dir=*) out=\"${{arg#-signed-files-dir=}}\" ;;\n\
                 -*) ;;\n\
                 *) file=\"$arg\" ;;\n\
               esac\n\
             done\n\
             lock_dir='{state}/lock'\n\
             acquire() {{\n\
               while ! mkdir \"$lock_dir\" 2>/dev/null; do\n\
                 sleep 0.005\n\
               done\n\
             }}\n\
             release() {{\n\
               rmdir \"$lock_dir\"\n\
             }}\n\
             acquire\n\
             active=0\n\
             if [ -f '{state}/active' ]; then active=$(cat '{state}/active'); fi\n\
             active=$((active + 1))\n\
             printf '%s' \"$active\" > '{state}/active'\n\
             peak=0\n\
             if [ -f '{state}/peak' ]; then peak=$(cat '{state}/peak'); fi\n\
             if [ \"$active\" -gt \"$peak\" ]; then printf '%s' \"$active\" > '{state}/peak'; fi\n\
             release\n\
             sleep 0.05\n\
             name=$(basename \"$file\")\n\
             {{ cat \"$file\"; printf ':%s' \"$name\"; }} > \"$out/$name\"\n\
             acquire\n\
             active=$(cat '{state}/active')\n\
             active=$((active - 1))\n\
             printf '%s' \"$active\" > '{state}/active'\n\
             release\n",
            state = state_dir.display()
        ),
    );

    let unsigned = mach_o(MH_DYLIB, &MachOSignature::AdHoc);
    let presigned = mach_o(MH_DYLIB, &MachOSignature::Cms(&mac_signature()));
    let mut files = Vec::new();
    let mut expected_signed = Vec::new();
    for index in 0..16 {
        if index == 4 || index == 11 {
            files.push(planned_file(format!("bin/presigned-{index:02}.dylib"), presigned.clone()));
        }
        let path = format!("bin/file-{index:02}.dylib");
        expected_signed.push(path.clone());
        files.push(planned_file(path, unsigned.clone()));
    }

    let signing = write_signing_config(&dir, client);
    let signed = sign_with_policy_with_sleep(&mut files, &signing, SignPolicy::default(), &|_| {}).unwrap();

    assert_eq!(signed, expected_signed);
    let peak: usize = fs::read_to_string(state_dir.join("peak")).unwrap().parse().unwrap();
    let active: usize = fs::read_to_string(state_dir.join("active")).unwrap().parse().unwrap();
    assert_eq!(active, 0);
    assert!(
        (2..=MAX_CONCURRENT_SIGNINGS).contains(&peak),
        "peak concurrency {peak} should be in 2..={MAX_CONCURRENT_SIGNINGS}"
    );

    for planned in &files {
        let name = planned.file.relative_path.rsplit('/').next().unwrap();
        if name.starts_with("presigned-") {
            assert_eq!(planned.data.as_ref(), presigned.as_slice());
        } else {
            let mut expected = unsigned.clone();
            expected.extend_from_slice(format!(":{name}").as_bytes());
            assert_eq!(planned.data.as_ref(), expected.as_slice(), "mismatched bytes for {name}");
        }
    }
}

#[cfg(unix)]
#[test]
fn sign_with_policy_reports_worker_failure_without_mutating_files() {
    let dir = TempDir::new();
    let client = dir.path().join("codesign-client");
    write_executable_script(
        &client,
        "#!/bin/sh\n\
         set -eu\n\
         for arg in \"$@\"; do\n\
           case \"$arg\" in\n\
             -signed-files-dir=*) out=\"${arg#-signed-files-dir=}\" ;;\n\
             -*) ;;\n\
             *) file=\"$arg\" ;;\n\
           esac\n\
         done\n\
         name=$(basename \"$file\")\n\
         if [ \"$name\" = 'file-02.dylib' ]; then\n\
           echo 'HTTP/1.1 401 Unauthorized' >&2\n\
           exit 1\n\
         fi\n\
         { cat \"$file\"; printf ':ok'; } > \"$out/$name\"\n",
    );

    let unsigned = mach_o(MH_DYLIB, &MachOSignature::AdHoc);
    let mut files: Vec<_> = (0..10)
        .map(|index| planned_file(format!("bin/file-{index:02}.dylib"), unsigned.clone()))
        .collect();

    let signing = write_signing_config(&dir, client);
    let error = sign_with_policy_with_sleep(&mut files, &signing, SignPolicy::default(), &|_| {}).unwrap_err();

    let message = format!("{error:#}");
    assert!(
        message.contains("cannot sign bin/file-02.dylib") && message.contains("401 Unauthorized"),
        "{message}"
    );
    for planned in &files {
        assert_eq!(planned.data.as_ref(), unsigned.as_slice());
    }
}
