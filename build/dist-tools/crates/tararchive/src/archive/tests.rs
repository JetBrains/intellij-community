// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::collections::BTreeMap;
use std::fs::File;
use std::io::{BufReader, Read};
use std::path::Path;

use flate2::read::GzDecoder;
use tar::{Archive, EntryType};
use testkit::{TempDir, require_error, write_file};

use crate::archive::{
    DirectoryTarGz, ROOT_MODE, ReadTarEntry, TarEntry, TarEntryKind, pax_record, visit_tar_gz_entries, write_directory_tar_gz, write_tar_gz,
};

const MTIME: u64 = 1_767_225_600;

/// One entry of an archive as a reader sees it.
#[derive(Debug, PartialEq, Eq)]
struct ArchiveEntry {
    path: String,
    kind: &'static str,
    mode: u32,
    link: Option<String>,
    content: Vec<u8>,
}

/// Each entry of the `.tar.gz` file `file`, in archive order. Each entry must have [`MTIME`] and owner `0`.
fn read_entries(file: &Path) -> Vec<ArchiveEntry> {
    let mut reader = Archive::new(GzDecoder::new(File::open(file).unwrap()));
    let mut result = Vec::new();
    for entry in reader.entries().unwrap() {
        let mut entry = entry.unwrap();
        let header = entry.header();
        assert_eq!(header.mtime().unwrap(), MTIME);
        assert_eq!((header.uid().unwrap(), header.gid().unwrap()), (0, 0));
        assert_eq!(header.username().unwrap(), Some(""));
        let kind = match header.entry_type() {
            EntryType::Directory => "directory",
            EntryType::Symlink => "link",
            EntryType::Regular => "file",
            other => panic!("unexpected entry type {other:?}"),
        };
        let mode = header.mode().unwrap();
        let path = entry.path().unwrap().to_string_lossy().into_owned();
        let link = entry.link_name().unwrap().map(|link| link.to_string_lossy().into_owned());
        let mut content = Vec::new();
        entry.read_to_end(&mut content).unwrap();
        result.push(ArchiveEntry {
            path,
            kind,
            mode,
            link,
            content,
        });
    }
    result
}

/// A path or a link target longer than its ustar field gets a pax record, and a reader sees the whole value.
#[test]
fn a_long_path_and_a_long_link_target_get_a_pax_record() {
    let temporary = TempDir::new();
    let long = format!("lib/{}.jar", "a".repeat(120));
    let long_file = temporary.path().join("long.jar");
    write_file(&long_file, "long");
    let target = format!("../{long}");
    let out = temporary.path().join("light.tar.gz");
    write_tar_gz(
        &out,
        "light-1.2",
        MTIME,
        &[
            ("bin".to_owned(), TarEntry::Directory { mode: 0o755 }),
            ("bin/long.jar".to_owned(), TarEntry::Link { target: target.clone() }),
            ("lib".to_owned(), TarEntry::Directory { mode: 0o755 }),
            (
                long.clone(),
                TarEntry::File {
                    source: long_file,
                    mode: 0o644,
                },
            ),
        ],
    )
    .unwrap();

    let entries = read_entries(&out);
    let file = entries.iter().find(|item| item.path == format!("light-1.2/{long}")).unwrap();
    assert_eq!(file.content, b"long");
    assert_eq!(file.mode, 0o644);
    let link = entries.iter().find(|item| item.path == "light-1.2/bin/long.jar").unwrap();
    assert_eq!(link.link.as_deref(), Some(target.as_str()));
    assert_eq!(link.mode, 0o777);
}

/// The length of a pax record counts the record with its own digits, also where the digits grow.
#[test]
fn a_pax_record_states_its_own_length() {
    for size in [1, 80, 89, 90, 91, 94, 95, 96, 990, 994, 995, 996] {
        let mut records = Vec::new();
        pax_record(&mut records, "path", &"p".repeat(size));
        let text = String::from_utf8(records).unwrap();
        let (length, _) = text.split_once(' ').unwrap();
        assert_eq!(length.parse::<usize>().unwrap(), text.len(), "{text}");
    }
}

/// A root that is not one path element fails.
#[test]
fn write_tar_gz_refuses_a_bad_root() {
    let temporary = TempDir::new();
    let out = temporary.path().join("light.tar.gz");
    for root in ["", ".", "..", "a/b", "a\\b"] {
        require_error(write_tar_gz(&out, root, 0, &[]), "is not one path element");
    }
}

#[test]
fn visit_tar_gz_entries_reads_metadata_and_payloads_in_order() {
    let temporary = TempDir::new();
    let file = temporary.path().join("product-info.json");
    write_file(&file, r#"{"launch":[]}"#);
    let out = temporary.path().join("demo.tar.gz");
    write_tar_gz(
        &out,
        "demo-1.0",
        MTIME,
        &[
            ("bin".to_owned(), TarEntry::Directory { mode: 0o750 }),
            (
                "bin/link".to_owned(),
                TarEntry::Link {
                    target: "../product-info.json".to_owned(),
                },
            ),
            ("product-info.json".to_owned(), TarEntry::File { source: file, mode: 0o644 }),
        ],
    )
    .unwrap();

    let mut visited = Vec::new();
    let mut product_info = None;
    visit_tar_gz_entries(&out, |entry, reader| {
        if entry.path == "demo-1.0/product-info.json" {
            let mut text = String::new();
            reader.read_to_string(&mut text)?;
            product_info = Some(text);
        }
        visited.push(entry);
        Ok(())
    })
    .unwrap();

    assert_eq!(
        visited,
        vec![
            ReadTarEntry {
                path: "demo-1.0".to_owned(),
                kind: TarEntryKind::Directory(ROOT_MODE),
                size: 0,
            },
            ReadTarEntry {
                path: "demo-1.0/bin".to_owned(),
                kind: TarEntryKind::Directory(0o750),
                size: 0,
            },
            ReadTarEntry {
                path: "demo-1.0/bin/link".to_owned(),
                kind: TarEntryKind::Link("../product-info.json".to_owned()),
                size: 0,
            },
            ReadTarEntry {
                path: "demo-1.0/product-info.json".to_owned(),
                kind: TarEntryKind::File(0o644),
                size: 13,
            },
        ]
    );
    assert_eq!(product_info.as_deref(), Some(r#"{"launch":[]}"#));
}

#[test]
fn write_directory_tar_gz_packs_multiple_dirs_exec_globs_and_symlinks() {
    let temporary = TempDir::new();
    let dir_a = temporary.path().join("a");
    let dir_b = temporary.path().join("b");
    write_file(dir_a.join("bin/idea.sh"), "#!/bin/sh\n");
    write_file(dir_a.join("lib/data.txt"), "data");
    write_file(dir_b.join("product-info.json"), "{}");
    #[cfg(unix)]
    std::os::unix::fs::symlink("idea.sh", dir_a.join("bin/idea-link")).unwrap();

    let out = temporary.path().join("nested/demo.tar.gz");
    let count = write_directory_tar_gz(&DirectoryTarGz {
        dirs: &[dir_a, dir_b],
        root: "demo-271/",
        is_executable: &|path| path.starts_with("bin/") && path.ends_with(".sh"),
        mtime: 1_700_000_000,
        out: &out,
    })
    .unwrap();
    #[cfg(unix)]
    assert_eq!(count, 6);
    #[cfg(not(unix))]
    assert_eq!(count, 5);

    let file = File::open(&out).unwrap();
    let mut reader = Archive::new(GzDecoder::new(BufReader::new(file)));
    let mut found: BTreeMap<String, (EntryType, u32)> = BTreeMap::new();
    for entry in reader.entries().unwrap() {
        let entry = entry.unwrap();
        let path = entry.path().unwrap().to_string_lossy().into_owned();
        let header = entry.header();
        found.insert(path, (header.entry_type(), header.mode().unwrap() & 0o777));
    }
    assert_eq!(found.get("demo-271/bin/idea.sh"), Some(&(EntryType::Regular, 0o755)));
    assert_eq!(found.get("demo-271/lib/data.txt"), Some(&(EntryType::Regular, 0o644)));
    assert_eq!(found.get("demo-271/product-info.json"), Some(&(EntryType::Regular, 0o644)));
    #[cfg(unix)]
    assert_eq!(found.get("demo-271/bin/idea-link"), Some(&(EntryType::Symlink, 0o777)));
}
