// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::ffi::OsString;
use std::fs::{self, File};
use std::io::Write as _;
use std::path::Path;

use testkit::native::{MH_DYLIB, MH_OBJECT, MachOSignature, mac_signature, mach_o, pe, universal, windows_signature};
use testkit::{TempDir, read_text, require_absent, write_file};
use zip::ZipWriter;
use zip::write::SimpleFileOptions;

use super::check;
use crate::commands::run_command;

fn write_jar(path: &Path, entries: &[(&str, &[u8])]) {
    fs::create_dir_all(path.parent().unwrap()).unwrap();
    let mut writer = ZipWriter::new(File::create(path).unwrap());
    for (name, data) in entries {
        writer.start_file(*name, SimpleFileOptions::default()).unwrap();
        writer.write_all(data).unwrap();
    }
    writer.finish().unwrap();
}

/// A home with one jar of signed native files and one jar that holds no native file.
fn signed_home(temporary: &TempDir) -> std::path::PathBuf {
    let home = temporary.path().join("home");
    let signed = mach_o(MH_DYLIB, &MachOSignature::Cms(&mac_signature()));
    write_jar(
        &home.join("lib/sqlite.jar"),
        &[
            ("org/sqlite/native/Mac/aarch64/libsqlitejdbc.dylib", &signed),
            (
                "org/sqlite/native/Mac/universal/libsqlitejdbc.dylib",
                &universal(&[signed.clone(), signed.clone()]),
            ),
            ("org/sqlite/native/Windows/x86_64/sqlitejdbc.dll", &pe(Some(&windows_signature()))),
            ("org/sqlite/native/Linux/x86_64/libsqlitejdbc.so", b"\x7fELF unsigned"),
            ("org/sqlite/native/Mac/aarch64/libfoo.o", &mach_o(MH_OBJECT, &MachOSignature::None)),
            ("org/sqlite/JDBC.class", &[0xca, 0xfe, 0xba, 0xbe, 0, 0, 0, 52]),
        ],
    );
    write_jar(&home.join("plugins/x/lib/x.jar"), &[("x/X.txt", b"text")]);
    write_file(home.join("lib/libjnidispatch.dylib"), mach_o(MH_DYLIB, &MachOSignature::None));
    home
}

#[test]
fn a_home_whose_jars_hold_only_signed_native_files_passes() {
    let temporary = TempDir::new();
    check(&signed_home(&temporary)).unwrap();
}

#[test]
fn every_unsigned_native_entry_is_named_with_its_jar() {
    let temporary = TempDir::new();
    let home = signed_home(&temporary);
    write_jar(
        &home.join("plugins/air/lib/kmermaid.jar"),
        &[
            ("win/x64/kmermaid.dll", &pe(None)),
            ("mac/libkmermaid.dylib", &mach_o(MH_DYLIB, &MachOSignature::AdHoc)),
            ("win/broken.dll", b"not a PE file"),
        ],
    );
    let error = format!("{:#}", check(&home).unwrap_err());
    let expected = "has 3 unsigned native file(s) in jars:\n\
                    plugins/air/lib/kmermaid.jar!/mac/libkmermaid.dylib\n\
                    plugins/air/lib/kmermaid.jar!/win/broken.dll: the file is not a PE file\n\
                    plugins/air/lib/kmermaid.jar!/win/x64/kmermaid.dll";
    assert!(error.ends_with(expected), "{error}");
}

#[test]
fn the_command_writes_its_output_only_when_the_check_passes() {
    let temporary = TempDir::new();
    let home = signed_home(&temporary);
    let out = temporary.path().join("native-signatures.txt");
    let args: Vec<OsString> = [format!("--dir={}", home.display()), format!("--out={}", out.display())]
        .into_iter()
        .map(OsString::from)
        .collect();
    run_command("native-signatures", args.clone()).unwrap();
    assert_eq!(read_text(&out), "");

    fs::remove_file(&out).unwrap();
    write_jar(&home.join("lib/unsigned.jar"), &[("a.dll", &pe(None))]);
    testkit::require_error(run_command("native-signatures", args), "lib/unsigned.jar!/a.dll");
    require_absent(&out);
}
