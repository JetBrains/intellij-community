// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::path::{Path, PathBuf};

use testkit::{TempDir, run_tool, write_file};

use crate::run;

fn write_export(directory: &Path) -> (PathBuf, PathBuf, PathBuf) {
    let export = directory.join("export");
    write_file(export.join("bin/idea"), "launcher");
    write_file(export.join("bin/idea.vmoptions"), "-Xmx1g\n");
    write_file(export.join("jbr/bin/java"), "java");
    write_file(export.join("lib/app.jar"), "jar");
    write_file(
        export.join("product-info.json"),
        r#"{"launch":[{"os":"Linux","launcherPath":"bin/idea","javaExecutablePath":"jbr/bin/java","vmOptionsFilePath":"bin/idea.vmoptions"}]}"#,
    );
    write_file(export.join("fingerprint.txt"), "v5:abc\n");
    let layout = directory.join("local-layout.json");
    write_file(
        &layout,
        r#"{
  "version": 1,
  "files": [
    {"path": "bin/idea", "runfile": "_main/bin/idea", "executable": true, "hash": 1},
    {"path": "bin/idea.vmoptions", "runfile": "_main/bin/idea.vmoptions", "executable": false, "hash": 1},
    {"path": "jbr/bin/java", "runfile": "_main/jbr/bin/java", "executable": true, "hash": 1},
    {"path": "lib/app.jar", "runfile": "_main/lib/app.jar", "executable": false, "hash": 1},
    {"path": "product-info.json", "runfile": "_main/product-info.json", "executable": false, "hash": 1}
  ],
  "metadata": ["fingerprint.txt"]
}"#,
    );
    let build_number = directory.join("build-number.txt");
    write_file(&build_number, "271.4694\n");
    (export, layout, build_number)
}

#[test]
fn write_and_check_modes_round_trip() {
    let temporary = TempDir::new();
    let (export, layout, build_number) = write_export(temporary.path());
    let archive = temporary.path().join("idea.tar.gz");
    let stamp = temporary.path().join("check.stamp");

    run_tool(
        run,
        &[
            format!("--export={}", export.display()),
            format!("--layout={}", layout.display()),
            "--root-directory=idea-@BUILD_NUMBER@".to_owned(),
            format!("--build-number={}", build_number.display()),
            "--mtime=1700000000".to_owned(),
            format!("--out={}", archive.display()),
        ],
    )
    .assert_success();
    assert!(archive.is_file());

    run_tool(
        run,
        &[
            "check".to_owned(),
            format!("--archive={}", archive.display()),
            format!("--export={}", export.display()),
            format!("--layout={}", layout.display()),
            "--root-directory=idea-@BUILD_NUMBER@".to_owned(),
            format!("--build-number={}", build_number.display()),
            format!("--stamp={}", stamp.display()),
        ],
    )
    .assert_success();
    assert!(stamp.is_file());
}

#[test]
fn invalid_options_are_refused_in_write_and_check_modes() {
    let temporary = TempDir::new();
    let (export, layout, build_number) = write_export(temporary.path());
    let archive = temporary.path().join("idea.tar.gz");

    run_tool(
        run,
        &[
            format!("--export={}", export.display()),
            format!("--layout={}", layout.display()),
            "--root-directory=idea-@BUILD_NUMBER@".to_owned(),
            format!("--build-number={}", build_number.display()),
            "--mtime=not-a-number".to_owned(),
            format!("--out={}", archive.display()),
        ],
    )
    .assert_error("is not a number of seconds");

    run_tool(
        run,
        &[
            "check".to_owned(),
            format!("--export={}", export.display()),
            format!("--layout={}", layout.display()),
            "--root-directory=idea-@BUILD_NUMBER@".to_owned(),
            format!("--build-number={}", build_number.display()),
        ],
    )
    .assert_error("--archive is required");

    run_tool(
        run,
        &[
            "check".to_owned(),
            format!("--archive={}", archive.display()),
            format!("--export={}", export.display()),
            format!("--layout={}", layout.display()),
            "--root-directory=idea-@BUILD_NUMBER@".to_owned(),
            format!("--build-number={}", build_number.display()),
            "--stamp=".to_owned(),
        ],
    )
    .assert_error("--stamp must not be empty");

    run_tool(run, &["check-linux-archive", "--help"]).assert_success();
    run_tool(
        run,
        &[
            "check-linux-archive".to_owned(),
            format!("--export={}", export.display()),
            format!("--layout={}", layout.display()),
            "--root-directory=idea-@BUILD_NUMBER@".to_owned(),
            format!("--build-number={}", build_number.display()),
            "--mtime=1700000000".to_owned(),
            format!("--out={}", archive.display()),
        ],
    )
    .assert_error("usage: linux-archive");
}

#[test]
fn help_succeeds_in_both_modes() {
    run_tool(run, &["--help"]).assert_success();
    run_tool(run, &["check", "--help"]).assert_success();
    run_tool(run, &["zip", "--help"]).assert_success();
    run_tool(run, &["check-zip", "--help"]).assert_success();
    run_tool(run, &["nsis", "--help"]).assert_success();
    run_tool(run, &["check-nsis-zip", "--help"]).assert_success();
}
