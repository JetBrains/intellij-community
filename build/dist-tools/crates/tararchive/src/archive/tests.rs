// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::collections::BTreeMap;
use std::fs::{self, File};
use std::io::{BufReader, Read};
use std::path::Path;

use flate2::Compression;
use flate2::read::GzDecoder;
use flate2::write::GzEncoder;
use tar::{Archive, Builder, EntryType, Header};
use testkit::{TempDir, require_error, write_file};

use crate::archive::{
    DirectoryTarGz, ExtractTarGzOptions, ROOT_MODE, ReadTarEntry, StripPath, TarEntry, TarEntryKind, extract_tar_gz, pax_record,
    visit_tar_gz_entries, visit_tar_gz_files, write_directory_tar_gz, write_tar_gz,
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

fn visited_files(gzip: &[u8]) -> anyhow::Result<Vec<(String, String)>> {
    let mut files = Vec::new();
    visit_tar_gz_files(gzip, |path, reader| {
        let mut text = String::new();
        reader.read_to_string(&mut text)?;
        files.push((path.to_owned(), text));
        Ok(())
    })?;
    Ok(files)
}

fn gzip(data: &[u8]) -> Vec<u8> {
    let mut encoder = GzEncoder::new(Vec::new(), Compression::default());
    std::io::Write::write_all(&mut encoder, data).unwrap();
    encoder.finish().unwrap()
}

#[test]
fn visit_tar_gz_files_reads_the_regular_files_and_skips_a_hard_link() {
    let mut builder = Builder::new(Vec::new());
    let mut header = Header::new_ustar();
    header.set_size(4);
    header.set_mode(0o644);
    builder.append_data(&mut header, "bin/tool", &b"tool"[..]).unwrap();
    let mut link = Header::new_ustar();
    link.set_entry_type(EntryType::Link);
    link.set_size(0);
    builder.append_link(&mut link, "bin/alias", "bin/tool").unwrap();
    let tar = builder.into_inner().unwrap();

    assert_eq!(visited_files(&gzip(&tar)).unwrap(), [("bin/tool".to_owned(), "tool".to_owned())]);
    // The payload of the first entry ends early.
    require_error(visited_files(&gzip(&tar[..514])).map(drop), "unexpected");
}

#[test]
fn visit_tar_gz_files_finds_no_file_in_a_gzip_without_a_tar() {
    for content in [&b""[..], b"a man page", &[b'x'; 2048]] {
        assert_eq!(visited_files(&gzip(content)).unwrap(), []);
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

struct RawTarEntry<'a> {
    name: &'a str,
    kind: EntryType,
    mode: u32,
    link: Option<&'a str>,
    data: &'a [u8],
}

fn write_raw_tar_gz(path: &Path, entries: &[RawTarEntry<'_>]) {
    let file = File::create(path).unwrap();
    let encoder = GzEncoder::new(file, Compression::fast());
    let mut builder = Builder::new(encoder);
    for entry in entries {
        let mut header = Header::new_ustar();
        header.as_old_mut().name[..entry.name.len()].copy_from_slice(entry.name.as_bytes());
        header.set_entry_type(entry.kind);
        header.set_mode(entry.mode);
        header.set_size(entry.data.len() as u64);
        header.set_mtime(MTIME);
        header.set_uid(0);
        header.set_gid(0);
        if let Some(target) = entry.link {
            header.as_old_mut().linkname[..target.len()].copy_from_slice(target.as_bytes());
        }
        header.set_cksum();
        builder.append(&header, entry.data).unwrap();
    }
    let encoder = builder.into_inner().unwrap();
    encoder.finish().unwrap();
}

#[test]
fn extract_tar_gz_restores_files_modes_symlinks_and_supports_stripping() {
    let temporary = TempDir::new();
    let script = temporary.path().join("idea.sh");
    let info = temporary.path().join("product-info.json");
    write_file(&script, "#!/bin/sh\necho hi\n");
    write_file(&info, r#"{"name":"IDEA"}"#);

    let archive = temporary.path().join("dist.tar.gz");
    write_tar_gz(
        &archive,
        "idea-271",
        MTIME,
        &[
            ("bin".to_owned(), TarEntry::Directory { mode: 0o755 }),
            (
                "bin/idea.sh".to_owned(),
                TarEntry::File {
                    source: script,
                    mode: 0o755,
                },
            ),
            (
                "bin/idea-link".to_owned(),
                TarEntry::Link {
                    target: "idea.sh".to_owned(),
                },
            ),
            ("product-info.json".to_owned(), TarEntry::File { source: info, mode: 0o644 }),
        ],
    )
    .unwrap();

    // Full extraction without stripping
    let full_out = temporary.path().join("full");
    let count = extract_tar_gz(&ExtractTarGzOptions {
        archive: &archive,
        out: &full_out,
        strip: StripPath::None,
    })
    .unwrap();
    assert_eq!(count, 5);
    assert_eq!(
        fs::read_to_string(full_out.join("idea-271/bin/idea.sh")).unwrap(),
        "#!/bin/sh\necho hi\n"
    );
    assert_eq!(
        fs::read_to_string(full_out.join("idea-271/product-info.json")).unwrap(),
        r#"{"name":"IDEA"}"#
    );
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt as _;
        assert_eq!(
            fs::metadata(full_out.join("idea-271/bin/idea.sh")).unwrap().permissions().mode() & 0o777,
            0o755
        );
        assert_eq!(
            fs::metadata(full_out.join("idea-271/product-info.json"))
                .unwrap()
                .permissions()
                .mode()
                & 0o777,
            0o644
        );
        assert_eq!(
            fs::read_link(full_out.join("idea-271/bin/idea-link")).unwrap(),
            Path::new("idea.sh")
        );
    }

    // Extraction with --strip-components=1
    let stripped_comp = temporary.path().join("stripped-comp");
    let count = extract_tar_gz(&ExtractTarGzOptions {
        archive: &archive,
        out: &stripped_comp,
        strip: StripPath::Components(1),
    })
    .unwrap();
    assert_eq!(count, 4);
    assert_eq!(
        fs::read_to_string(stripped_comp.join("bin/idea.sh")).unwrap(),
        "#!/bin/sh\necho hi\n"
    );
    assert_eq!(
        fs::read_to_string(stripped_comp.join("product-info.json")).unwrap(),
        r#"{"name":"IDEA"}"#
    );

    // Extraction with --strip-prefix=idea-271/bin
    let stripped_prefix = temporary.path().join("stripped-prefix");
    let count = extract_tar_gz(&ExtractTarGzOptions {
        archive: &archive,
        out: &stripped_prefix,
        strip: StripPath::Prefix("idea-271/bin".to_owned()),
    })
    .unwrap();
    assert_eq!(count, 2);
    assert_eq!(fs::read_to_string(stripped_prefix.join("idea.sh")).unwrap(), "#!/bin/sh\necho hi\n");
    assert!(!stripped_prefix.join("product-info.json").exists());
}

#[test]
fn extract_tar_gz_rejects_path_traversal_and_escaping_symlinks() {
    let temporary = TempDir::new();

    let traversal_archive = temporary.path().join("traversal.tar.gz");
    write_raw_tar_gz(
        &traversal_archive,
        &[RawTarEntry {
            name: "../escape.txt",
            kind: EntryType::Regular,
            mode: 0o644,
            link: None,
            data: b"bad",
        }],
    );
    require_error(
        extract_tar_gz(&ExtractTarGzOptions {
            archive: &traversal_archive,
            out: &temporary.path().join("out-traversal"),
            strip: StripPath::None,
        }),
        "path traversal",
    );

    let abs_archive = temporary.path().join("abs.tar.gz");
    write_raw_tar_gz(
        &abs_archive,
        &[RawTarEntry {
            name: "/etc/evil",
            kind: EntryType::Regular,
            mode: 0o644,
            link: None,
            data: b"bad",
        }],
    );
    require_error(
        extract_tar_gz(&ExtractTarGzOptions {
            archive: &abs_archive,
            out: &temporary.path().join("out-abs"),
            strip: StripPath::None,
        }),
        "unsafe entry path",
    );

    let escape_link_archive = temporary.path().join("escape-link.tar.gz");
    write_raw_tar_gz(
        &escape_link_archive,
        &[RawTarEntry {
            name: "bin/bad",
            kind: EntryType::Symlink,
            mode: 0o777,
            link: Some("../../outside"),
            data: b"",
        }],
    );
    require_error(
        extract_tar_gz(&ExtractTarGzOptions {
            archive: &escape_link_archive,
            out: &temporary.path().join("out-link"),
            strip: StripPath::None,
        }),
        "escapes the output directory",
    );
}

#[test]
fn extract_tar_gz_handles_hard_links_and_rejects_symlink_targets() {
    let temporary = TempDir::new();

    let valid_archive = temporary.path().join("hardlink.tar.gz");
    write_raw_tar_gz(
        &valid_archive,
        &[
            RawTarEntry {
                name: "bin/original",
                kind: EntryType::Regular,
                mode: 0o644,
                link: None,
                data: b"shared-content",
            },
            RawTarEntry {
                name: "bin/alias",
                kind: EntryType::Link,
                mode: 0o644,
                link: Some("bin/original"),
                data: b"",
            },
        ],
    );
    let valid_out = temporary.path().join("valid-out");
    let count = extract_tar_gz(&ExtractTarGzOptions {
        archive: &valid_archive,
        out: &valid_out,
        strip: StripPath::None,
    })
    .unwrap();
    assert_eq!(count, 2);
    assert_eq!(fs::read_to_string(valid_out.join("bin/alias")).unwrap(), "shared-content");

    #[cfg(unix)]
    {
        let outside = temporary.path().join("outside");
        write_file(outside.join("secret.txt"), "top-secret");

        // Pre-existing symlink as a parent directory of the hard-link source path.
        let symlink_parent_out = temporary.path().join("symlink-parent-out");
        fs::create_dir_all(&symlink_parent_out).unwrap();
        std::os::unix::fs::symlink(&outside, symlink_parent_out.join("sub")).unwrap();
        let parent_escape_archive = temporary.path().join("hardlink-parent-escape.tar.gz");
        write_raw_tar_gz(
            &parent_escape_archive,
            &[RawTarEntry {
                name: "stolen.txt",
                kind: EntryType::Link,
                mode: 0o644,
                link: Some("sub/secret.txt"),
                data: b"",
            }],
        );
        require_error(
            extract_tar_gz(&ExtractTarGzOptions {
                archive: &parent_escape_archive,
                out: &symlink_parent_out,
                strip: StripPath::None,
            }),
            "refusing to extract through symbolic link",
        );

        // Pre-existing symlink at the hard-link source path itself.
        let symlink_target_out = temporary.path().join("symlink-target-out");
        fs::create_dir_all(&symlink_target_out).unwrap();
        std::os::unix::fs::symlink(outside.join("secret.txt"), symlink_target_out.join("link-target")).unwrap();
        let target_escape_archive = temporary.path().join("hardlink-target-escape.tar.gz");
        write_raw_tar_gz(
            &target_escape_archive,
            &[RawTarEntry {
                name: "stolen.txt",
                kind: EntryType::Link,
                mode: 0o644,
                link: Some("link-target"),
                data: b"",
            }],
        );
        require_error(
            extract_tar_gz(&ExtractTarGzOptions {
                archive: &target_escape_archive,
                out: &symlink_target_out,
                strip: StripPath::None,
            }),
            "refusing to hard link",
        );
    }
}
