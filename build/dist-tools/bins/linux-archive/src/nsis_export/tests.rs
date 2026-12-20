// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use component::layout::{FINGERPRINT_FILE, LocalLayout};
use testkit::{TempDir, require_error, write_file};

use crate::nsis_export::collect_bazel_export_nsis_input;
use crate::test_support::{link, runfile};

#[test]
fn collects_windows_export_files_without_dev_metadata() {
    let temporary = TempDir::new();
    let export = temporary.path().join("win.dist");
    write_file(export.join("bin/goland64.exe"), "launcher");
    write_file(export.join("lib/app.jar"), "jar");
    write_file(export.join("product-info.json"), r#"{"dataDirectoryName":"GoLand2027.1"}"#);
    write_file(export.join(FINGERPRINT_FILE), "v5:abc\n");

    let layout = LocalLayout {
        version: 1,
        files: vec![
            runfile("bin/goland64.exe", true, None),
            runfile("lib/app.jar", false, None),
            runfile("product-info.json", false, None),
        ],
        metadata: vec![FINGERPRINT_FILE.to_owned()],
    };
    let layout_file = temporary.path().join("win_launch.metadata/local-layout.json");
    write_file(&layout_file, serde_json::to_string(&layout).unwrap());

    let collected = collect_bazel_export_nsis_input(&export, &layout_file).unwrap();
    let paths: Vec<&str> = collected.files.iter().map(|(path, _)| path.as_str()).collect();
    assert_eq!(paths, vec!["bin/goland64.exe", "lib/app.jar", "product-info.json"]);
    assert_eq!(collected.product_info, Some(export.join("product-info.json")));
}

#[test]
fn refuses_macos_layout_and_symlinks() {
    let temporary = TempDir::new();
    let export = temporary.path().join("win.dist");
    write_file(export.join("lib/app.jar"), "jar");
    std::fs::create_dir_all(export.join("bin")).unwrap();
    testkit::file_symlink("../lib/app.jar", export.join("bin/app.jar"));

    let layout = LocalLayout {
        version: 1,
        files: vec![runfile("lib/app.jar", false, None), link("bin/app.jar", "../lib/app.jar")],
        metadata: Vec::new(),
    };
    let macos_layout = temporary.path().join("mac_launch.metadata/Contents/local-layout.json");
    write_file(&macos_layout, serde_json::to_string(&layout).unwrap());
    require_error(
        collect_bazel_export_nsis_input(&export, &macos_layout),
        "NSIS installer requires a Windows export at the root",
    );

    let win_layout = temporary.path().join("win_launch.metadata/local-layout.json");
    write_file(&win_layout, serde_json::to_string(&layout).unwrap());
    require_error(
        collect_bazel_export_nsis_input(&export, &win_layout),
        "contains 1 symbolic link(s), which Windows installers do not support",
    );
}
