// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::ffi::OsString;
use std::fs::{self, File};
use std::io::Write as _;
use std::path::Path;

use testkit::native::{
    MH_DYLIB, MH_EXECUTE, MH_OBJECT, MachOSignature, mac_signature, mach_o, pe, powershell_script, universal, windows_signature,
};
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

/// A home with signed native files in jars and loose files, plus non-signable files.
fn signed_home(temporary: &TempDir) -> std::path::PathBuf {
    let home = temporary.path().join("home");
    let signed_dylib = mach_o(MH_DYLIB, &MachOSignature::Cms(&mac_signature()));
    let signed_exec = mach_o(MH_EXECUTE, &MachOSignature::Cms(&mac_signature()));
    write_jar(
        &home.join("lib/sqlite.jar"),
        &[
            ("org/sqlite/native/Mac/aarch64/libsqlitejdbc.dylib", &signed_dylib),
            (
                "org/sqlite/native/Mac/universal/libsqlitejdbc.dylib",
                &universal(&[signed_dylib.clone(), signed_dylib.clone()]),
            ),
            ("org/sqlite/native/Windows/x86_64/sqlitejdbc.dll", &pe(Some(&windows_signature()))),
            ("org/sqlite/native/Linux/x86_64/libsqlitejdbc.so", b"\x7fELF unsigned"),
            ("org/sqlite/native/Mac/aarch64/libfoo.o", &mach_o(MH_OBJECT, &MachOSignature::None)),
            ("org/sqlite/JDBC.class", &[0xca, 0xfe, 0xba, 0xbe, 0, 0, 0, 52]),
        ],
    );
    write_jar(&home.join("plugins/x/lib/x.jar"), &[("x/X.txt", b"text")]);
    write_file(home.join("lib/libjnidispatch.dylib"), &signed_dylib);
    write_file(home.join("MacOS/goland"), &signed_exec);
    write_file(home.join("bin/goland64.exe"), pe(Some(&windows_signature())));
    write_file(
        home.join("bin/defender-exclusions.ps1"),
        powershell_script("Write-Host ok\n", Some(&windows_signature())),
    );
    // `.ps1` outside `bin/` is not checked.
    write_file(home.join("plugins/python/Activate.ps1"), b"Write-Host venv\n");
    write_file(home.join("plugins/go/lib/obj.o"), mach_o(MH_OBJECT, &MachOSignature::None));
    home
}

#[test]
fn a_home_whose_jars_and_loose_files_hold_only_signed_native_files_passes() {
    let temporary = TempDir::new();
    check(&signed_home(&temporary)).unwrap();
}

#[test]
fn every_unsigned_native_entry_and_loose_file_is_named() {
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
    write_file(home.join("plugins/go/lib/dlv/windows/dlv.exe"), pe(None));
    write_file(
        home.join("MacOS/unsigned-helper"),
        mach_o(MH_EXECUTE, &MachOSignature::CmsWithoutHardenedRuntime(&mac_signature())),
    );
    write_file(home.join("bin/unsigned.ps1"), powershell_script("Write-Host no\n", None));
    let error = format!("{:#}", check(&home).unwrap_err());
    let expected = "has 6 unsigned native file(s):\n\
                    MacOS/unsigned-helper\n\
                    bin/unsigned.ps1\n\
                    plugins/air/lib/kmermaid.jar!/mac/libkmermaid.dylib\n\
                    plugins/air/lib/kmermaid.jar!/win/broken.dll: the file is not a PE file\n\
                    plugins/air/lib/kmermaid.jar!/win/x64/kmermaid.dll\n\
                    plugins/go/lib/dlv/windows/dlv.exe";
    assert!(error.ends_with(expected), "{error}");
}

#[test]
fn the_check_reads_the_entries_of_an_egg() {
    let temporary = TempDir::new();
    let home = signed_home(&temporary);
    write_jar(
        &home.join("plugins/python/debugger-eggs-output/pydevd-pycharm.egg"),
        &[
            ("pydevd.py", b"import sys\n"),
            ("_pydevd_bundle/cython.so", &mach_o(MH_DYLIB, &MachOSignature::AdHoc)),
        ],
    );
    let error = format!("{:#}", check(&home).unwrap_err());
    let expected = "has 1 unsigned native file(s):\nplugins/python/debugger-eggs-output/pydevd-pycharm.egg!/_pydevd_bundle/cython.so";
    assert!(error.ends_with(expected), "{error}");
}

#[test]
fn only_an_unsigned_mach_o_binary_of_a_framework_is_named() {
    let temporary = TempDir::new();
    let home = signed_home(&temporary);
    let framework = home.join("bin/lldb/mac/aarch64/Python.framework");
    write_file(
        framework.join("lib/python3.12/venv/scripts/common/Activate.ps1"),
        powershell_script("Write-Host venv\n", None),
    );
    write_file(framework.join("lib/t64.exe"), pe(None));
    write_file(framework.join("lib/tool.dll"), pe(None));
    check(&home).unwrap();

    write_file(framework.join("Python"), mach_o(MH_DYLIB, &MachOSignature::AdHoc));
    let error = format!("{:#}", check(&home).unwrap_err());
    let expected = "has 1 unsigned native file(s):\nbin/lldb/mac/aarch64/Python.framework/Python";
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

#[test]
fn layout_check_validates_signed_and_catches_unsigned_native_files() {
    let temporary = TempDir::new();
    let signed_exe = temporary.path().join("src/signed.exe");
    write_file(&signed_exe, pe(Some(&windows_signature())));
    let unsigned_jar = temporary.path().join("src/unsigned.jar");
    write_jar(&unsigned_jar, &[("win/a.dll", &pe(None))]);

    let ok_layout = temporary.path().join("ok.resolved-layout.json");
    write_file(
        &ok_layout,
        serde_json::json!({
            "version": 1,
            "entries": [{"kind": "file", "path": "bin/app64.exe", "source": signed_exe.to_string_lossy(), "mode": 420}]
        })
        .to_string(),
    );
    super::check_layout(&ok_layout).unwrap();

    let bad_layout = temporary.path().join("bad.resolved-layout.json");
    write_file(
        &bad_layout,
        serde_json::json!({
            "version": 1,
            "entries": [
                {"kind": "file", "path": "bin/app64.exe", "source": signed_exe.to_string_lossy(), "mode": 420},
                {"kind": "file", "path": "lib/unsigned.jar", "source": unsigned_jar.to_string_lossy(), "mode": 420}
            ]
        })
        .to_string(),
    );
    let error = format!("{:#}", super::check_layout(&bad_layout).unwrap_err());
    assert!(error.contains("lib/unsigned.jar!/win/a.dll"), "{error}");
}
