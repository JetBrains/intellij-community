// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::ffi::OsString;

use testkit::{TempDir, read_text, require_absent, write_file};

use super::check;
use crate::commands::run_command;

fn arguments(values: &[String]) -> Vec<OsString> {
    values.iter().map(OsString::from).collect()
}

#[test]
fn a_home_without_junk_files_passes() {
    let temporary = TempDir::new();
    let home = temporary.path().join("home");
    write_file(home.join("lib/app.jar"), "jar");
    write_file(home.join("bin/DS_Store.txt"), "not junk");
    check(&home).unwrap();
}

#[test]
fn the_root_path_is_checked_too() {
    let temporary = TempDir::new();
    let root = temporary.path().join(".DS_Store");
    std::fs::create_dir(&root).unwrap();
    let error = format!("{:#}", check(&root).unwrap_err());
    assert!(error.contains(&root.display().to_string()), "{error}");
}

#[test]
fn every_junk_file_is_named_in_any_case() {
    let temporary = TempDir::new();
    let home = temporary.path().join("home");
    write_file(home.join("lib/app.jar"), "jar");
    write_file(home.join("lib/.DS_Store"), "");
    write_file(home.join("plugins/x/.ds_store"), "");
    write_file(home.join("plugins/y/__MACOSX/file"), "");
    let error = format!("{:#}", check(&home).unwrap_err());
    assert!(error.contains("has 3 junk file(s)"), "{error}");
    for path in ["lib/.DS_Store", "plugins/x/.ds_store", "plugins/y/__MACOSX"] {
        assert!(error.contains(&home.join(path).display().to_string()), "{path}: {error}");
    }
}

#[test]
fn the_command_writes_its_output_only_when_the_check_passes() {
    let temporary = TempDir::new();
    let home = temporary.path().join("home");
    write_file(home.join("lib/app.jar"), "jar");
    let out = temporary.path().join("junk-files.txt");
    let args = [format!("--dir={}", home.display()), format!("--out={}", out.display())];
    run_command("junk-files", arguments(&args)).unwrap();
    assert_eq!(read_text(&out), "");

    std::fs::remove_file(&out).unwrap();
    write_file(home.join("lib/.DS_Store"), "");
    run_command("junk-files", arguments(&args)).unwrap_err();
    require_absent(&out);
}
