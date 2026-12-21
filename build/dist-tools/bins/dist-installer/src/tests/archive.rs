// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::fs;

use serde_json::json;
use tararchive::{TarEntry, write_tar_gz};
use testkit::{TempDir, write_file};
use ziparchive::{LINK_MODE, PlannedZipEntry, S_IFLNK, S_IFREG, ZipEntryContent, write_planned_zip};

use super::run_json;

const MTIME: u64 = 1_767_225_600;

#[test]
fn check_archive_cli_returns_product_info_and_unmatched_patterns_as_json() {
    let temp = TempDir::new();
    let product_info_text = json!({
        "launch": [{
            "os": "macOS",
            "launcherPath": "../MacOS/idea",
            "vmOptionsFilePath": "../bin/idea.vmoptions",
            "additionalJvmArguments": [
                "-Djna.boot.library.path=$APP_PACKAGE/Contents/lib/jna/aarch64"
            ]
        }]
    })
    .to_string();

    let pi = temp.path().join("product-info.json");
    let launcher = temp.path().join("idea");
    let vmopts = temp.path().join("idea.vmoptions");
    let jna = temp.path().join("libjnidispatch.jnilib");
    write_file(&pi, &product_info_text);
    write_file(&launcher, "macho");
    write_file(&vmopts, "-Xmx2g\n");
    write_file(&jna, "jnilib");

    let archive = temp.path().join("idea.sit");
    write_planned_zip(
        &[
            PlannedZipEntry {
                archive_name: "IDEA.app/Contents/Resources/product-info.json".to_owned(),
                content: ZipEntryContent::File(pi),
                unix_mode: S_IFREG | 0o644,
                size_hint: 128,
            },
            PlannedZipEntry {
                archive_name: "IDEA.app/Contents/MacOS/idea".to_owned(),
                content: ZipEntryContent::File(launcher),
                unix_mode: S_IFREG | 0o755,
                size_hint: 16,
            },
            PlannedZipEntry {
                archive_name: "IDEA.app/Contents/bin/idea.vmoptions".to_owned(),
                content: ZipEntryContent::File(vmopts),
                unix_mode: S_IFREG | 0o644,
                size_hint: 16,
            },
            PlannedZipEntry {
                archive_name: "IDEA.app/Contents/lib/jna/aarch64/libjnidispatch.jnilib".to_owned(),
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

    let (code, report, stderr) = run_json(&[
        "check-archive".to_owned(),
        format!("--archive={}", archive.display()),
        "--root=IDEA.app/Contents".to_owned(),
        "--product-info-path=Resources/product-info.json".to_owned(),
        "--exec-glob=MacOS/*".to_owned(),
        "--exec-glob=bin/*.sh".to_owned(),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0, "stderr={stderr}");
    assert_eq!(report["ok"], true);
    assert_eq!(report["command"], "check-archive");
    assert_eq!(report["productInfoJson"], product_info_text);
    assert_eq!(report["matchedExecFiles"], json!(["IDEA.app/Contents/MacOS/idea"]));
    assert_eq!(report["unmatchedPatterns"], json!(["bin/*.sh"]));
}

#[test]
fn unzip_and_untar_cli_extract_archives_with_stripping() {
    let temp = TempDir::new();
    let file = temp.path().join("hello.txt");
    write_file(&file, "hello");

    let zip_path = temp.path().join("bundle.sit");
    write_planned_zip(
        &[
            PlannedZipEntry {
                archive_name: "root/bin/hello.txt".to_owned(),
                content: ZipEntryContent::File(file.clone()),
                unix_mode: S_IFREG | 0o755,
                size_hint: 5,
            },
            PlannedZipEntry {
                archive_name: "root/bin/link.txt".to_owned(),
                content: ZipEntryContent::Symlink("hello.txt".to_owned()),
                unix_mode: S_IFLNK | LINK_MODE,
                size_hint: 9,
            },
        ],
        MTIME,
        6,
        &zip_path,
    )
    .unwrap();

    let unzip_out = temp.path().join("unzipped");
    let (code, report, stderr) = run_json(&[
        "unzip".to_owned(),
        format!("--archive={}", zip_path.display()),
        format!("--out={}", unzip_out.display()),
        "--strip-prefix=root".to_owned(),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0, "stderr={stderr}");
    assert_eq!(report["ok"], true);
    assert_eq!(report["command"], "unzip");
    assert_eq!(report["entries"], 2);
    assert_eq!(fs::read_to_string(unzip_out.join("bin/hello.txt")).unwrap(), "hello");

    let tar_path = temp.path().join("bundle.tar.gz");
    write_tar_gz(
        &tar_path,
        "top-1.0",
        MTIME,
        &[("bin/hello.txt".to_owned(), TarEntry::File { source: file, mode: 0o755 })],
    )
    .unwrap();

    let untar_out = temp.path().join("untarred");
    let (code, report, stderr) = run_json(&[
        "untar".to_owned(),
        format!("--archive={}", tar_path.display()),
        format!("--out={}", untar_out.display()),
        "--strip-components=1".to_owned(),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0, "stderr={stderr}");
    assert_eq!(report["ok"], true);
    assert_eq!(report["command"], "untar");
    assert_eq!(fs::read_to_string(untar_out.join("bin/hello.txt")).unwrap(), "hello");

    // Mutually exclusive strip options are refused.
    let (code, report, _) = run_json(&[
        "untar".to_owned(),
        format!("--archive={}", tar_path.display()),
        format!("--out={}", untar_out.display()),
        "--strip-prefix=top-1.0".to_owned(),
        "--strip-components=1".to_owned(),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 1);
    assert_eq!(report["ok"], false);
    assert!(report["error"].as_str().unwrap().contains("mutually exclusive"));
}
