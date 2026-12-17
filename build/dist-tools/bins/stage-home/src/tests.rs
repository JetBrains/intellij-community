// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::fs;
use std::path::{Path, PathBuf};

use testkit::{TempDir, read_text, require_absent, run_tool, write_file};

use crate::run;

fn write_export(directory: &Path) -> (PathBuf, PathBuf) {
    let export = directory.join("export");
    write_file(export.join("bin/idea"), "launcher");
    write_file(export.join("lib/app.jar"), "jar");
    write_file(export.join("fingerprint.txt"), "v5:abc\n");
    let layout = directory.join("local-layout.json");
    write_file(
        &layout,
        r#"{
  "version": 1,
  "files": [
    {"path": "bin/idea", "runfile": "_main/bin/idea", "executable": true, "hash": 1},
    {"path": "lib/app.jar", "runfile": "_main/lib/app.jar", "executable": false, "hash": 1}
  ],
  "metadata": ["fingerprint.txt"]
}"#,
    );
    (export, layout)
}

#[test]
fn stage_home_writes_export_and_refuses_non_empty_out_or_missing_layout() {
    let temporary = TempDir::new();
    let (export, layout) = write_export(temporary.path());
    let out = temporary.path().join("out");
    fs::create_dir(&out).unwrap();

    run_tool(
        run,
        &[
            format!("--export={}", export.display()),
            format!("--layout={}", layout.display()),
            format!("--out={}", out.display()),
        ],
    )
    .assert_success();
    assert_eq!(read_text(out.join("bin/idea")), "launcher");
    assert_eq!(read_text(out.join("lib/app.jar")), "jar");
    require_absent(out.join("fingerprint.txt"));

    run_tool(
        run,
        &[
            format!("--export={}", export.display()),
            format!("--layout={}", layout.display()),
            format!("--out={}", out.display()),
        ],
    )
    .assert_error("is not empty");

    run_tool(run, &[format!("--export={}", export.display())]).assert_error("--layout is required");
}

#[test]
fn stage_home_handles_help_and_refuses_positional_arguments() {
    run_tool(run, &["--help"]).assert_success();
    let temporary = TempDir::new();
    let (export, layout) = write_export(temporary.path());
    run_tool(
        run,
        &[
            "stage-home".to_owned(),
            format!("--export={}", export.display()),
            format!("--layout={}", layout.display()),
            format!("--out={}", temporary.path().join("out").display()),
        ],
    )
    .assert_error("usage: stage-home");
}
