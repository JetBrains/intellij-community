// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::fs::File;
use std::io::{Cursor, Read as _};
use std::path::Path;

use testkit::{TempDir, write_file};

use super::{NativeOverlay, apply, read_overlay_list};
use crate::plugin_repository::{ZipItem, pool_entries};
use crate::test_support::write_pool;

/// Writes the signed overlay `overlay` with the entries `entries`, as the native files tool writes it.
fn write_overlay(overlay: &Path, entries: &[(&str, &[u8])]) {
    let mut writer = jarpack::Writer::new(File::create(overlay).unwrap());
    for (name, data) in entries {
        writer.add(name, data, crc32(data), false).unwrap();
    }
    writer.close().unwrap();
}

fn crc32(data: &[u8]) -> u32 {
    let mut crc = flate2::Crc::new();
    crc.update(data);
    crc.sum()
}

fn jar_entry(jar: &[u8], name: &str) -> (Vec<u8>, zip::CompressionMethod) {
    let mut archive = zip::ZipArchive::new(Cursor::new(jar)).unwrap();
    let mut entry = archive.by_name(name).unwrap();
    let method = entry.compression();
    let mut data = Vec::new();
    entry.read_to_end(&mut data).unwrap();
    (data, method)
}

fn jar_names(jar: &[u8]) -> Vec<String> {
    let archive = zip::ZipArchive::new(Cursor::new(jar)).unwrap();
    archive.file_names().map(|name| name.unwrap().into_owned()).collect()
}

/// A signed loose file keeps the mode of the pool. A jar with a signed entry keeps its other entries, their order and
/// the compression method of the signed entry.
#[test]
fn the_signed_candidates_replace_the_pool_files_and_the_jar_entries() {
    let temporary = TempDir::new();
    let pool = write_pool(temporary.path());
    let mut entries = pool_entries(&pool.directory, &pool.manifest, &pool.executables).unwrap();
    let index = temporary.path().join("candidates.tsv");
    write_file(&index, "tool/lib/other.jar!/b/B.class\tbb/B.class\ntool/native/bin/tool\taa/tool\n");
    let overlay = temporary.path().join("signed.zip");
    write_overlay(
        &overlay,
        &[("aa/tool", b"tool signed"), ("bb/B.class", b"b signed"), ("cc/unused", b"unused")],
    );

    apply(&mut entries, &NativeOverlay { index, overlay }).unwrap();

    assert_eq!(
        entries["tool/native/bin/tool"],
        ZipItem::Bytes {
            data: b"tool signed".to_vec(),
            mode: 0o755
        }
    );
    let ZipItem::Bytes { data, mode } = &entries["tool/lib/other.jar"] else {
        panic!("{:?}", entries["tool/lib/other.jar"]);
    };
    assert_eq!(*mode, 0o644);
    assert_eq!(jar_names(data), ["b/B.class"]);
    assert_eq!(
        jar_entry(data, "b/B.class"),
        (b"b signed".to_vec(), zip::CompressionMethod::Deflated)
    );
    assert!(
        matches!(entries["tool/lib/tool.jar"], ZipItem::File { .. }),
        "a jar without a candidate stays"
    );
}

/// A candidate that the signed overlay lacks, a pool path that the pool does not place and an entry that the jar lacks
/// fail.
#[test]
fn a_stale_overlay_fails() {
    let temporary = TempDir::new();
    let pool = write_pool(temporary.path());
    let entries = pool_entries(&pool.directory, &pool.manifest, &pool.executables).unwrap();
    let overlay = temporary.path().join("signed.zip");
    write_overlay(&overlay, &[("aa/tool", b"tool signed")]);
    let index = temporary.path().join("candidates.tsv");
    let error = |lines: &str| {
        write_file(&index, lines);
        let mut copy = entries.clone();
        let result = apply(
            &mut copy,
            &NativeOverlay {
                index: index.clone(),
                overlay: overlay.clone(),
            },
        );
        format!("{:#}", result.unwrap_err())
    };
    let text = error("tool/native/bin/tool\tbb/tool\n");
    assert!(text.contains("holds no candidate bb/tool of tool/native/bin/tool"), "{text}");
    let text = error("tool/native/bin/absent\taa/tool\n");
    assert!(
        text.contains("names tool/native/bin/absent, and the pool places no such file"),
        "{text}"
    );
    let text = error("tool/lib/other.jar!/absent.dll\taa/tool\n");
    assert!(text.contains("holds no entry [\"absent.dll\"]"), "{text}");
}

/// A distribution jar is written again with a new package index, as the packer writes it.
#[test]
fn a_distribution_jar_gets_a_new_package_index() {
    let temporary = TempDir::new();
    let pool = write_pool(temporary.path());
    let jar = temporary.path().join("pool/tool/lib/other.jar");
    let mut writer = jarpack::Writer::new(File::create(&jar).unwrap());
    for (name, data) in [("b/B.class", b"b".as_slice()), ("bin/helper", b"unsigned")] {
        writer.add(name, data, crc32(data), true).unwrap();
    }
    writer.close().unwrap();
    let mut entries = pool_entries(&pool.directory, &pool.manifest, &pool.executables).unwrap();
    let index = temporary.path().join("candidates.tsv");
    write_file(&index, "tool/lib/other.jar!/bin/helper\taa/helper\n");
    let overlay = temporary.path().join("signed.zip");
    write_overlay(&overlay, &[("aa/helper", b"helper signed")]);

    apply(&mut entries, &NativeOverlay { index, overlay }).unwrap();

    let ZipItem::Bytes { data, .. } = &entries["tool/lib/other.jar"] else {
        panic!("{:?}", entries["tool/lib/other.jar"]);
    };
    let expected = {
        let mut writer = jarpack::Writer::new(Cursor::new(Vec::new()));
        for (name, data) in [("b/B.class", b"b".as_slice()), ("bin/helper", b"helper signed")] {
            writer.add(name, data, crc32(data), true).unwrap();
        }
        writer.close().unwrap().0.into_inner()
    };
    assert_eq!(data.as_slice(), expected.as_slice());
    assert_eq!(
        jar_entry(data, "bin/helper"),
        (b"helper signed".to_vec(), zip::CompressionMethod::Stored)
    );
}

#[test]
fn the_overlay_list_resolves_against_the_root_and_refuses_a_label_twice() {
    let temporary = TempDir::new();
    let list = temporary.path().join("overlays.tsv");
    write_file(&list, "//build:pool\tbuild/pool.tsv\tbuild/pool.zip\n");
    let overlays = read_overlay_list(&list, Path::new("root")).unwrap();
    assert_eq!(
        overlays["//build:pool"],
        NativeOverlay {
            index: Path::new("root/build/pool.tsv").to_owned(),
            overlay: Path::new("root/build/pool.zip").to_owned(),
        }
    );
    write_file(&list, "//build:pool\ta\tb\n//build:pool\tc\td\n");
    let text = format!("{:#}", read_overlay_list(&list, Path::new("root")).unwrap_err());
    assert!(text.contains("names the pool //build:pool twice"), "{text}");
    write_file(&list, "//build:pool\ta\n");
    let text = format!("{:#}", read_overlay_list(&list, Path::new("root")).unwrap_err());
    assert!(text.contains("expected <pool label>"), "{text}");
}

/// A jar that the repository wrote already, such as the stamped main jar, takes the signed entries too.
#[test]
fn a_jar_in_memory_takes_the_signed_entries() {
    let temporary = TempDir::new();
    let pool = write_pool(temporary.path());
    let mut entries = pool_entries(&pool.directory, &pool.manifest, &pool.executables).unwrap();
    let ZipItem::File { source, mode } = entries["tool/lib/tool.jar"].clone() else {
        panic!("the main jar is a file of the pool");
    };
    entries.insert(
        "tool/lib/tool.jar".to_owned(),
        ZipItem::Bytes {
            data: std::fs::read(source).unwrap(),
            mode,
        },
    );
    let index = temporary.path().join("candidates.tsv");
    write_file(&index, "tool/lib/tool.jar!/a/A.class\taa/A.class\n");
    let overlay = temporary.path().join("signed.zip");
    write_overlay(&overlay, &[("aa/A.class", b"a signed")]);

    apply(&mut entries, &NativeOverlay { index, overlay }).unwrap();

    let ZipItem::Bytes { data, .. } = &entries["tool/lib/tool.jar"] else {
        panic!("{:?}", entries["tool/lib/tool.jar"]);
    };
    assert_eq!(jar_entry(data, "a/A.class").0, b"a signed");
    assert!(jar_names(data).contains(&"META-INF/plugin.xml".to_owned()));
}
