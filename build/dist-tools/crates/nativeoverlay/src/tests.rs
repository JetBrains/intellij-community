// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::collections::BTreeMap;
use std::fs::File;
use std::io::{Cursor, Read as _, Write as _};
use std::path::Path;

use testkit::{TempDir, write_file};
use zip::write::SimpleFileOptions;
use zip::{CompressionMethod, ZipArchive, ZipWriter};

use crate::{JAR_ENTRY_SEPARATOR, OverlayEntries, rewrite_jar, visit_jar_entries};

fn crc32(data: &[u8]) -> u32 {
    let mut crc = flate2::Crc::new();
    crc.update(data);
    crc.sum()
}

fn write_overlay(overlay: &Path, entries: &[(&str, &[u8])]) {
    let mut writer = jarpack::Writer::new(File::create(overlay).unwrap());
    for (name, data) in entries {
        writer.add(name, data, crc32(data), false).unwrap();
    }
    writer.close().unwrap();
}

fn write_zip(path: &Path, entries: &[(&str, &[u8], CompressionMethod, Option<u32>)]) {
    let mut writer = ZipWriter::new(File::create(path).unwrap());
    for (name, data, method, mode) in entries {
        let mut options = SimpleFileOptions::default().compression_method(*method);
        if let Some(mode) = mode {
            options = options.unix_permissions(*mode);
        }
        writer.start_file(*name, options).unwrap();
        writer.write_all(data).unwrap();
    }
    writer.finish().unwrap();
}

fn zip_entry(bytes: &[u8], name: &str) -> (Vec<u8>, CompressionMethod, Option<u32>) {
    let mut archive = ZipArchive::new(Cursor::new(bytes)).unwrap();
    let mut entry = archive.by_name(name).unwrap();
    let method = entry.compression();
    let mode = entry.unix_mode();
    let mut data = Vec::new();
    entry.read_to_end(&mut data).unwrap();
    (data, method, mode)
}

#[test]
fn overlay_entries_splits_loose_and_jar_and_detects_errors() {
    let dir = TempDir::new();
    let idx1 = dir.path().join("stable.tsv");
    let ov1 = dir.path().join("stable.zip");
    let idx2 = dir.path().join("bin.tsv");
    let ov2 = dir.path().join("bin.zip");

    write_file(&idx1, "plugins/k/lib/k.jar!/win/a.dll\th1/a.dll\nplugins/k/helper\th2/helper\n");
    write_overlay(&ov1, &[("h1/a.dll", b"signed-dll"), ("h2/helper", b"signed-helper")]);
    write_file(&idx2, "bin/app.exe\th3/app.exe\n");
    write_overlay(&ov2, &[("h3/app.exe", b"signed-exe")]);

    let entries = OverlayEntries::read_all(&[(idx1.clone(), ov1.clone()), (idx2, ov2)]).unwrap();
    assert!(!entries.is_empty());
    assert_eq!(entries.loose["plugins/k/helper"].as_ref(), b"signed-helper");
    assert_eq!(entries.loose["bin/app.exe"].as_ref(), b"signed-exe");
    assert_eq!(entries.by_jar["plugins/k/lib/k.jar"]["win/a.dll"].as_ref(), b"signed-dll");

    // Duplicate destination across pairs fails.
    let dup_idx = dir.path().join("dup.tsv");
    write_file(&dup_idx, "plugins/k/helper\th2/helper\n");
    let err = format!(
        "{:#}",
        OverlayEntries::read_all(&[(idx1, ov1.clone()), (dup_idx, ov1.clone())]).unwrap_err()
    );
    assert!(err.contains("duplicate overlay destination 'plugins/k/helper'"), "{err}");

    // Path traversal fails.
    let bad_idx = dir.path().join("bad.tsv");
    write_file(&bad_idx, "../escape\th2/helper\n");
    let err = format!("{:#}", OverlayEntries::read(&bad_idx, &ov1).unwrap_err());
    assert!(err.contains("unsafe entry name"), "{err}");

    // Empty jar entry fails.
    write_file(&bad_idx, format!("lib/a.jar{JAR_ENTRY_SEPARATOR}\th2/helper\n"));
    let err = format!("{:#}", OverlayEntries::read(&bad_idx, &ov1).unwrap_err());
    assert!(err.contains("empty jar entry"), "{err}");

    // Missing candidate fails.
    write_file(&bad_idx, "bin/missing\tno/such\n");
    let err = format!("{:#}", OverlayEntries::read(&bad_idx, &ov1).unwrap_err());
    assert!(err.contains("holds no candidate no/such of bin/missing"), "{err}");
}

#[test]
fn visit_jar_entries_skips_dirs_and_classes_and_reads_head_before_full() {
    let dir = TempDir::new();
    let jar = dir.path().join("sample.jar");
    {
        let mut writer = ZipWriter::new(File::create(&jar).unwrap());
        writer.add_directory("dir/", SimpleFileOptions::default()).unwrap();
        writer.start_file("dir/Foo.class", SimpleFileOptions::default()).unwrap();
        writer.write_all(&[0xca, 0xfe, 0xba, 0xbe]).unwrap();
        writer.start_file("native/liba.dylib", SimpleFileOptions::default()).unwrap();
        writer.write_all(b"0123456789abcdef").unwrap();
        writer.start_file("readme.txt", SimpleFileOptions::default()).unwrap();
        writer.write_all(b"hello").unwrap();
        writer.finish().unwrap();
    }

    let mut visited = Vec::new();
    visit_jar_entries(&jar, 4, |entry| {
        let path = entry.path().to_owned();
        let file_name = entry.file_name().to_owned();
        let head = entry.head().to_vec();
        let full = if file_name.ends_with(".dylib") {
            Some(entry.read_all()?)
        } else {
            None
        };
        visited.push((path, file_name, head, full));
        Ok(())
    })
    .unwrap();

    assert_eq!(
        visited,
        vec![
            (
                "native/liba.dylib".to_owned(),
                "liba.dylib".to_owned(),
                b"0123".to_vec(),
                Some(b"0123456789abcdef".to_vec()),
            ),
            ("readme.txt".to_owned(), "readme.txt".to_owned(), b"hell".to_vec(), None),
        ]
    );
}

#[test]
fn rewrite_jar_preserves_compression_mode_and_unchanged_entries() {
    let dir = TempDir::new();
    let jar = dir.path().join("compressed.jar");
    write_zip(
        &jar,
        &[
            ("a.txt", b"unchanged-deflated", CompressionMethod::Deflated, Some(0o644)),
            ("native/tool", b"unsigned-tool", CompressionMethod::Deflated, Some(0o755)),
            ("stored.bin", b"unchanged-stored", CompressionMethod::Stored, Some(0o600)),
        ],
    );

    let bytes = std::fs::read(&jar).unwrap();
    let replacements = BTreeMap::from([("native/tool".to_owned(), b"signed-tool".as_slice())]);
    let rewritten = rewrite_jar("lib/compressed.jar", bytes, &replacements).unwrap();

    assert_eq!(
        zip_entry(&rewritten, "a.txt"),
        (b"unchanged-deflated".to_vec(), CompressionMethod::Deflated, Some(0o100_644))
    );
    assert_eq!(
        zip_entry(&rewritten, "native/tool"),
        (b"signed-tool".to_vec(), CompressionMethod::Deflated, Some(0o100_755))
    );
    assert_eq!(
        zip_entry(&rewritten, "stored.bin"),
        (b"unchanged-stored".to_vec(), CompressionMethod::Stored, Some(0o100_600))
    );

    // Absent entry fails.
    let bad = BTreeMap::from([("missing.dll".to_owned(), b"x".as_slice())]);
    let err = format!("{:#}", rewrite_jar("lib/compressed.jar", rewritten, &bad).unwrap_err());
    assert!(err.contains("holds no entry [\"missing.dll\"]"), "{err}");
}

#[test]
fn rewrite_jar_rebuilds_index_for_distribution_jar() {
    let original = {
        let mut writer = jarpack::Writer::new(Cursor::new(Vec::new()));
        for (name, data) in [("a/A.class", b"class".as_slice()), ("native/lib.dylib", b"unsigned")] {
            writer.add(name, data, crc32(data), true).unwrap();
        }
        writer.close().unwrap().0.into_inner()
    };

    let replacements = BTreeMap::from([("native/lib.dylib".to_owned(), b"signed-dylib-bytes".as_slice())]);
    let rewritten = rewrite_jar("lib/dist.jar", original, &replacements).unwrap();

    let expected = {
        let mut writer = jarpack::Writer::new(Cursor::new(Vec::new()));
        for (name, data) in [("a/A.class", b"class".as_slice()), ("native/lib.dylib", b"signed-dylib-bytes")] {
            writer.add(name, data, crc32(data), true).unwrap();
        }
        writer.close().unwrap().0.into_inner()
    };
    assert_eq!(rewritten, expected);
}
