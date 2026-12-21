// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use serde_json::json;
use tararchive::{TarEntry, write_tar_gz};
use testkit::{TempDir, write_file};
use ziparchive::{PlannedZipEntry, S_IFREG, ZipEntryContent, write_planned_zip};

use super::{CheckArchiveRequest, check};

const MTIME: u64 = 1_767_225_600;

#[test]
fn check_tar_gz_validates_product_info_and_exec_globs_in_one_pass() {
    let temp = TempDir::new();
    let product_info_text = json!({
        "svgIconPath": "bin/idea.svg",
        "launch": [{
            "os": "Linux",
            "launcherPath": "bin/idea",
            "javaExecutablePath": "jbr/bin/java",
            "vmOptionsFilePath": "bin/idea64.vmoptions",
            "additionalJvmArguments": [
                "-Djna.boot.library.path=$IDE_HOME/lib/jna/amd64",
                "-Dpty4j.preferred.native.folder=$IDE_HOME/lib/pty4j"
            ],
            "customCommands": [{
                "additionalJvmArguments": [
                    "-Dskiko.library.path=$IDE_HOME/lib/skiko"
                ]
            }]
        }]
    })
    .to_string();

    let pi = temp.path().join("product-info.json");
    let svg = temp.path().join("idea.svg");
    let launcher = temp.path().join("idea");
    let java = temp.path().join("java");
    let vmopts = temp.path().join("idea64.vmoptions");
    let jna = temp.path().join("libjnidispatch.so");
    let pty = temp.path().join("libpty.so");
    let skiko = temp.path().join("libskiko.so");
    write_file(&pi, &product_info_text);
    write_file(&svg, "<svg/>");
    write_file(&launcher, "#!/bin/sh\n");
    write_file(&java, "elf");
    write_file(&vmopts, "-Xmx2g\n");
    write_file(&jna, "so");
    write_file(&pty, "so");
    write_file(&skiko, "so");

    let archive = temp.path().join("idea-271.tar.gz");
    write_tar_gz(
        &archive,
        "idea-271",
        MTIME,
        &[
            ("product-info.json".to_owned(), TarEntry::File { source: pi, mode: 0o644 }),
            ("bin/idea.svg".to_owned(), TarEntry::File { source: svg, mode: 0o644 }),
            (
                "bin/idea".to_owned(),
                TarEntry::File {
                    source: launcher,
                    mode: 0o755,
                },
            ),
            ("jbr/bin/java".to_owned(), TarEntry::File { source: java, mode: 0o755 }),
            (
                "bin/idea64.vmoptions".to_owned(),
                TarEntry::File {
                    source: vmopts,
                    mode: 0o644,
                },
            ),
            (
                "lib/jna/amd64/libjnidispatch.so".to_owned(),
                TarEntry::File { source: jna, mode: 0o644 },
            ),
            (
                "lib/pty4j/linux/x86-64/libpty.so".to_owned(),
                TarEntry::File { source: pty, mode: 0o644 },
            ),
            (
                "lib/skiko/libskiko.so".to_owned(),
                TarEntry::File {
                    source: skiko,
                    mode: 0o644,
                },
            ),
        ],
    )
    .unwrap();

    let summary = check(&CheckArchiveRequest {
        archive,
        root: "idea-271".to_owned(),
        product_info_path: Some("product-info.json".to_owned()),
        is_language_server: false,
        exec_globs: vec!["bin/idea".to_owned(), "jbr/bin/*".to_owned(), "bin/missing-*".to_owned()],
    })
    .unwrap();

    assert_eq!(summary.product_info_json.as_deref(), Some(product_info_text.as_str()));
    assert_eq!(summary.matched_exec_files, vec!["idea-271/bin/idea", "idea-271/jbr/bin/java"]);
    assert_eq!(summary.unmatched_patterns, vec!["bin/missing-*"]);
}

#[test]
fn check_mac_sit_handles_app_package_macro_and_language_server_mode() {
    let temp = TempDir::new();
    let product_info_text = json!({
        "svgIconPath": "../Resources/missing.svg",
        "launch": [{
            "os": "macOS",
            "launcherPath": "MacOS/ls",
            "vmOptionsFilePath": "bin/ls.vmoptions",
            "additionalJvmArguments": [
                "-Djna.boot.library.path=$APP_PACKAGE/Contents/lib/jna/aarch64"
            ]
        }]
    })
    .to_string();

    let pi = temp.path().join("product-info.json");
    let launcher = temp.path().join("ls");
    let vmopts = temp.path().join("ls.vmoptions");
    let jna = temp.path().join("libjnidispatch.jnilib");
    write_file(&pi, &product_info_text);
    write_file(&launcher, "macho");
    write_file(&vmopts, "-Xmx1g\n");
    write_file(&jna, "jnilib");

    let archive = temp.path().join("ls.sit");
    write_planned_zip(
        &[
            PlannedZipEntry {
                archive_name: "LS.app/Contents/product-info.json".to_owned(),
                content: ZipEntryContent::File(pi),
                unix_mode: S_IFREG | 0o644,
                size_hint: 128,
            },
            PlannedZipEntry {
                archive_name: "LS.app/Contents/MacOS/ls".to_owned(),
                content: ZipEntryContent::File(launcher),
                unix_mode: S_IFREG | 0o755,
                size_hint: 16,
            },
            PlannedZipEntry {
                archive_name: "LS.app/Contents/bin/ls.vmoptions".to_owned(),
                content: ZipEntryContent::File(vmopts),
                unix_mode: S_IFREG | 0o644,
                size_hint: 16,
            },
            PlannedZipEntry {
                archive_name: "LS.app/Contents/lib/jna/aarch64/libjnidispatch.jnilib".to_owned(),
                content: ZipEntryContent::File(jna),
                unix_mode: S_IFREG | 0o644,
                size_hint: 16,
            },
        ],
        MTIME,
        6,
        &archive,
    )
    .unwrap();

    // Language server mode skips svgIconPath and maps $APP_PACKAGE/Contents/ to root.
    let summary = check(&CheckArchiveRequest {
        archive: archive.clone(),
        root: "LS.app/Contents".to_owned(),
        product_info_path: Some("product-info.json".to_owned()),
        is_language_server: true,
        exec_globs: vec!["MacOS/*".to_owned()],
    })
    .unwrap();
    assert_eq!(summary.unmatched_patterns, Vec::<String>::new());

    // Non-language-server mode fails on missing svgIconPath and different macro mapping.
    let err = check(&CheckArchiveRequest {
        archive,
        root: "LS.app/Contents".to_owned(),
        product_info_path: Some("product-info.json".to_owned()),
        is_language_server: false,
        exec_globs: vec!["MacOS/*".to_owned()],
    })
    .unwrap_err();
    let msg = format!("{err:#}");
    assert!(msg.contains("svg icon"), "{msg}");
}

#[test]
fn check_archive_reports_missing_paths_and_missing_exec_bit() {
    let temp = TempDir::new();
    let product_info_text = json!({
        "launch": [{
            "os": "Windows",
            "launcherPath": "bin/missing.exe",
            "additionalJvmArguments": [
                "-Djna.boot.library.path=%IDE_HOME%/lib/jna/missing",
                "-Dskiko.library.path=/absolute/without/macro"
            ]
        }]
    })
    .to_string();

    let pi = temp.path().join("product-info.json");
    let script = temp.path().join("run.sh");
    write_file(&pi, &product_info_text);
    write_file(&script, "#!/bin/sh\n");

    let archive = temp.path().join("bad.zip");
    write_planned_zip(
        &[
            PlannedZipEntry {
                archive_name: "product-info.json".to_owned(),
                content: ZipEntryContent::File(pi),
                unix_mode: S_IFREG | 0o644,
                size_hint: 128,
            },
            PlannedZipEntry {
                archive_name: "bin/run.sh".to_owned(),
                content: ZipEntryContent::File(script),
                unix_mode: S_IFREG | 0o644,
                size_hint: 16,
            },
        ],
        MTIME,
        6,
        &archive,
    )
    .unwrap();

    let err = check(&CheckArchiveRequest {
        archive,
        root: String::new(),
        product_info_path: Some("product-info.json".to_owned()),
        is_language_server: false,
        exec_globs: vec!["bin/*.sh".to_owned()],
    })
    .unwrap_err();
    let msg = format!("{err:#}");
    assert!(msg.contains("Missing executable permissions"), "{msg}");
    assert!(msg.contains("bin/missing.exe"), "{msg}");
    assert!(msg.contains("lib/jna/missing"), "{msg}");
    assert!(msg.contains("has no home macro"), "{msg}");
}

#[test]
fn check_archive_distinguishes_files_and_directories() {
    let temp = TempDir::new();
    let product_info_text = json!({
        "launch": [{
            "os": "Linux",
            "launcherPath": "bin/idea",
            "additionalJvmArguments": [
                "-Djna.boot.library.path=$IDE_HOME/lib/jna",
                "-Dpty4j.preferred.native.folder=$IDE_HOME/lib/pty4j"
            ]
        }]
    })
    .to_string();

    let pi = temp.path().join("product-info.json");
    let regular_file = temp.path().join("not-a-dir");
    write_file(&pi, &product_info_text);
    write_file(&regular_file, "file-not-directory");

    // In this .tar.gz:
    // - bin/idea is a directory (must NOT satisfy file check for launcherPath)
    // - lib/jna is a regular file (must NOT satisfy directory check)
    // - lib/pty4j is an explicit empty directory (MUST satisfy directory check)
    let archive = temp.path().join("mismatch.tar.gz");
    write_tar_gz(
        &archive,
        "idea-271",
        MTIME,
        &[
            ("product-info.json".to_owned(), TarEntry::File { source: pi, mode: 0o644 }),
            ("bin/idea".to_owned(), TarEntry::Directory { mode: 0o755 }),
            (
                "lib/jna".to_owned(),
                TarEntry::File {
                    source: regular_file,
                    mode: 0o644,
                },
            ),
            ("lib/pty4j".to_owned(), TarEntry::Directory { mode: 0o755 }),
        ],
    )
    .unwrap();

    // Also verifies leading '/' in --root is normalized defensively.
    let err = check(&CheckArchiveRequest {
        archive,
        root: "/idea-271/".to_owned(),
        product_info_path: Some("product-info.json".to_owned()),
        is_language_server: false,
        exec_globs: Vec::new(),
    })
    .unwrap_err();
    let msg = format!("{err:#}");
    assert!(msg.contains("bin/idea"), "directory must not satisfy file check: {msg}");
    assert!(msg.contains("lib/jna"), "regular file must not satisfy directory check: {msg}");
    assert!(
        !msg.contains("lib/pty4j"),
        "explicit directory should satisfy directory check: {msg}"
    );
}
