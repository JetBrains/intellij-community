// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use testkit::{TempDir, read_text, run_tool, write_file};

use crate::run;

#[test]
fn artifact_directory_default_mode_copies_files_and_trees_and_refuses_invalid_inputs() {
    let temporary = TempDir::new();
    let build_number = temporary.path().join("build-number.txt");
    write_file(&build_number, "271.4694\n");
    let source_file = temporary.path().join("input.txt");
    write_file(&source_file, "payload");
    let tree = temporary.path().join("tree");
    write_file(tree.join("sub/file.txt"), "nested");
    let out = temporary.path().join("out");

    run_tool(
        run,
        &[
            format!("--build-number={}", build_number.display()),
            format!("--out={}", out.display()),
            format!("--file=idea-@BUILD_NUMBER@.txt={}", source_file.display()),
            format!("--tree={}", tree.display()),
        ],
    )
    .assert_success();
    assert_eq!(read_text(out.join("idea-271.4694.txt")), "payload");
    assert_eq!(read_text(out.join("sub/file.txt")), "nested");

    run_tool(
        run,
        &[
            format!("--out={}", out.display()),
            format!("--file=a.txt={}", source_file.display()),
        ],
    )
    .assert_error("is not empty");

    run_tool(
        run,
        &[
            format!("--out={}", temporary.path().join("out2").display()),
            "--file=missing-equals".to_owned(),
        ],
    )
    .assert_error("is not <destination>=<file>");
}

#[test]
fn marketplace_platform_build_mode_writes_file_and_validates_stability() {
    let temporary = TempDir::new();
    let build_number = temporary.path().join("build-number.txt");
    write_file(&build_number, "271.4694\n");

    let eap_out = temporary.path().join("eap");
    run_tool(
        run,
        &[
            "marketplace-platform-build".to_owned(),
            format!("--build-number={}", build_number.display()),
            "--stability=EAP".to_owned(),
            format!("--out={}", eap_out.display()),
        ],
    )
    .assert_success();
    assert_eq!(read_text(eap_out.join("platform-build.txt")), "271.4694\n271.4694.*");

    let release_out = temporary.path().join("release");
    run_tool(
        run,
        &[
            "marketplace-platform-build".to_owned(),
            format!("--build-number={}", build_number.display()),
            "--stability=release".to_owned(),
            format!("--out={}", release_out.display()),
        ],
    )
    .assert_success();
    assert_eq!(read_text(release_out.join("platform-build.txt")), "271.4694\n271.*");

    run_tool(
        run,
        &[
            "marketplace-platform-build".to_owned(),
            format!("--build-number={}", build_number.display()),
            "--stability=beta".to_owned(),
            format!("--out={}", temporary.path().join("bad").display()),
        ],
    )
    .assert_error("--stability=beta must be snapshot, nightly, EAP or release");

    run_tool(
        run,
        &[
            "marketplace-platform-build".to_owned(),
            format!("--build-number={}", build_number.display()),
            format!("--out={}", temporary.path().join("missing").display()),
        ],
    )
    .assert_error("--stability is required");
}

#[test]
fn help_succeeds_in_both_modes() {
    run_tool(run, &["--help"]).assert_success();
    run_tool(run, &["marketplace-platform-build", "--help"]).assert_success();
}
