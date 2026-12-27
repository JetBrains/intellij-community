// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::ffi::OsString;
use std::io::{Cursor, Write as _};
use std::path::PathBuf;

use tararchive::{TarEntry, write_tar_gz};
use testkit::native::{MH_DYLIB, MH_EXECUTE, MH_OBJECT, MachOSignature, mac_signature, mach_o, pe};
use testkit::{TempDir, read_text, require_absent, require_error, write_file};
use zip::ZipWriter;
use zip::write::SimpleFileOptions;

use super::{Problems, check, check_layout};
use crate::commands::run_command;

fn zip(entries: &[(&str, &[u8])]) -> Vec<u8> {
    let mut writer = ZipWriter::new(Cursor::new(Vec::new()));
    for (name, data) in entries {
        writer.start_file(*name, SimpleFileOptions::default()).unwrap();
        writer.write_all(data).unwrap();
    }
    writer.finish().unwrap().into_inner()
}

/// A `.tar.gz` with `files` below the directory `root`.
fn tar_gz(files: &[(&str, &[u8])]) -> Vec<u8> {
    let temporary = TempDir::new();
    let entries: Vec<(String, TarEntry)> = files
        .iter()
        .enumerate()
        .map(|(index, (name, data))| {
            let source = temporary.path().join(index.to_string());
            write_file(&source, data);
            ((*name).to_owned(), TarEntry::File { source, mode: 0o755 })
        })
        .collect();
    let out = temporary.path().join("out.tar.gz");
    write_tar_gz(&out, "root", 0, &entries).unwrap();
    std::fs::read(out).unwrap()
}

fn unsigned() -> Vec<u8> {
    mach_o(MH_DYLIB, &MachOSignature::AdHoc)
}

fn signed() -> Vec<u8> {
    mach_o(MH_EXECUTE, &MachOSignature::Cms(&mac_signature()))
}

fn home(temporary: &TempDir, files: &[(&str, Vec<u8>)]) -> PathBuf {
    let home = temporary.path().join("home");
    for (path, data) in files {
        write_file(home.join(path), data);
    }
    home
}

fn problems(files: &[(&str, Vec<u8>)]) -> Vec<String> {
    let temporary = TempDir::new();
    match check(&home(&temporary, files)) {
        Ok(()) => Vec::new(),
        Err(error) => error.downcast_ref::<Problems>().expect("an unsigned file").entries().to_vec(),
    }
}

#[test]
fn an_unsigned_binary_is_named_in_each_archive_format_and_depth() {
    let unsigned = unsigned();
    let inner = zip(&[("deep.dylib", &unsigned)]);
    let found = problems(&[
        ("a/server.zip", zip(&[("Contents/MacOS/server", &unsigned), ("signed", &signed())])),
        ("b/daemon.tar.gz", tar_gz(&[("daemon", &unsigned), ("tools.whl", &inner)])),
        ("c/no-extension", zip(&[("lib.so", &unsigned)])),
        (
            "d/lib.jar",
            zip(&[
                ("nested", &inner),
                ("nested.tar.gz", &tar_gz(&[("tool", &unsigned)])),
                ("nested.jar", &inner),
            ]),
        ),
        ("e/broken.zip", zip(&[("lib.dylib", &unsigned[..20])])),
    ]);
    assert_eq!(found.len(), 8, "{found:#?}");
    assert_eq!(
        found[..7],
        [
            "a/server.zip!/Contents/MacOS/server",
            "b/daemon.tar.gz!/root/daemon",
            "b/daemon.tar.gz!/root/tools.whl!/deep.dylib",
            "c/no-extension!/lib.so",
            "d/lib.jar!/nested!/deep.dylib",
            "d/lib.jar!/nested.jar!/deep.dylib",
            "d/lib.jar!/nested.tar.gz!/root/tool",
        ]
    );
    assert!(found[7].starts_with("e/broken.zip!/lib.dylib: "), "{found:#?}");
}

#[test]
fn the_check_leaves_out_what_another_check_owns_and_what_is_not_an_archive() {
    let unsigned = unsigned();
    let mut damaged = zip(&[("lib.dylib", &unsigned)]);
    damaged.truncate(damaged.len() - 30);
    let found = problems(&[
        ("signed.zip", zip(&[("server", &signed())])),
        ("loose.dylib", unsigned.clone()),
        ("lib/a.jar", zip(&[("a.dylib", &unsigned)])),
        ("lib/pydevd.egg", zip(&[("a.so", &unsigned)])),
        (
            "pip.whl",
            zip(&[("pip/t64.exe", &pe(None)), ("a.o", &mach_o(MH_OBJECT, &MachOSignature::None))]),
        ),
        ("classes.zip", zip(&[("A.class", &[0xca, 0xfe, 0xba, 0xbe, 0, 0, 0, 1])])),
        // The gzip file has the header, and no tar follows it.
        ("man.1.gz", vec![0x1f, 0x8b, 8, 0, 0, 0, 0, 0, 0, 3, 3, 0, 0, 0, 0, 0, 0, 0, 0, 0]),
        ("damaged.zip", damaged),
        ("empty", Vec::new()),
    ]);
    assert_eq!(found, Vec::<String>::new());
}

#[test]
fn the_command_checks_a_layout_and_writes_its_output_only_when_the_check_passes() {
    let temporary = TempDir::new();
    let archive = temporary.path().join("server.zip");
    write_file(&archive, zip(&[("server", &signed())]));
    let layout = temporary.path().join("resolved-layout.json");
    write_file(
        &layout,
        serde_json::json!({
            "version": 1,
            "entries": [{"kind": "file", "path": "plugins/x/server.zip", "source": archive.to_string_lossy(), "mode": 420}]
        })
        .to_string(),
    );
    let out = temporary.path().join("out.txt");
    let args: Vec<OsString> = [format!("--layout={}", layout.display()), format!("--out={}", out.display())]
        .into_iter()
        .map(OsString::from)
        .collect();
    run_command("archive-signatures", args.clone()).unwrap();
    assert_eq!(read_text(&out), "");

    std::fs::remove_file(&out).unwrap();
    write_file(&archive, zip(&[("server", &unsigned())]));
    let error = format!("{:#}", check_layout(&layout).unwrap_err());
    assert!(
        error.contains("Sign them in the build that makes the archive:\nplugins/x/server.zip!/server"),
        "{error}"
    );
    require_error(run_command("archive-signatures", args), "plugins/x/server.zip!/server");
    require_absent(&out);
}
