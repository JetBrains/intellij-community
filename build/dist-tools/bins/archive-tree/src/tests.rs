// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

#![allow(clippy::cast_possible_truncation, reason = "test fixtures write small lengths into headers")]

use std::collections::BTreeMap;
use std::ffi::OsString;
use std::fs;
use std::io::{Read as _, Write as _};
use std::path::Path;

use flate2::Compression;
use flate2::read::GzDecoder;
use flate2::write::GzEncoder;
use serde_json::json;
use tempfile::TempDir;
use zip::CompressionMethod;
use zip::write::SimpleFileOptions;

use crate::archive::GZIP_MEMBER_HEADER;
use crate::deps_json::DepsJson;
use crate::extract::{ArchiveItem, ExtraFile, Mapping, Spec};

struct ZipFixture<'a> {
    name: &'a str,
    body: &'a [u8],
    mode: u32,
    deflate: bool,
    symlink: bool,
}

impl<'a> ZipFixture<'a> {
    fn file(name: &'a str, body: &'a str) -> Self {
        Self {
            name,
            body: body.as_bytes(),
            mode: 0o644,
            deflate: false,
            symlink: false,
        }
    }

    fn exec(name: &'a str, body: &'a str) -> Self {
        Self {
            mode: 0o755,
            ..Self::file(name, body)
        }
    }

    fn dir(name: &'a str) -> Self {
        Self {
            name,
            body: &[],
            mode: 0o755,
            deflate: false,
            symlink: false,
        }
    }

    fn link(name: &'a str, target: &'a str) -> Self {
        Self {
            name,
            body: target.as_bytes(),
            mode: 0o120_777,
            deflate: false,
            symlink: true,
        }
    }
}

fn write_zip(path: &Path, entries: &[ZipFixture<'_>]) {
    let file = fs::File::create(path).unwrap();
    let mut writer = zip::ZipWriter::new(file);
    for entry in entries {
        let method = if entry.deflate {
            CompressionMethod::Deflated
        } else {
            CompressionMethod::Stored
        };
        let options = SimpleFileOptions::default().compression_method(method).unix_permissions(entry.mode);
        if entry.symlink {
            writer
                .add_symlink(entry.name, std::str::from_utf8(entry.body).unwrap(), options)
                .unwrap();
        } else if entry.name.ends_with('/') {
            writer.add_directory(entry.name, options).unwrap();
        } else {
            writer.start_file(entry.name, options).unwrap();
            writer.write_all(entry.body).unwrap();
        }
    }
    writer.finish().unwrap();
}

struct TarFixture<'a> {
    name: &'a str,
    body: &'a [u8],
    mode: u32,
    link: Option<&'a str>,
    hard: bool,
}

impl<'a> TarFixture<'a> {
    fn file(name: &'a str, body: &'a str, mode: u32) -> Self {
        Self {
            name,
            body: body.as_bytes(),
            mode,
            link: None,
            hard: false,
        }
    }

    fn dir(name: &'a str) -> Self {
        Self {
            name,
            body: &[],
            mode: 0o755,
            link: None,
            hard: false,
        }
    }

    fn symlink(name: &'a str, target: &'a str) -> Self {
        Self {
            name,
            body: &[],
            mode: 0o777,
            link: Some(target),
            hard: false,
        }
    }

    fn hard_link(name: &'a str, target: &'a str) -> Self {
        Self {
            mode: 0o755,
            hard: true,
            ..Self::symlink(name, target)
        }
    }
}

fn build_tar_bytes(entries: &[TarFixture<'_>]) -> Vec<u8> {
    let mut builder = tar::Builder::new(Vec::new());
    for entry in entries {
        let mut header = tar::Header::new_gnu();
        // `set_path` refuses `..`, and a test needs such a name.
        header.as_old_mut().name[..entry.name.len()].copy_from_slice(entry.name.as_bytes());
        header.set_mode(entry.mode);
        header.set_mtime(0);
        if let Some(target) = entry.link {
            header.set_entry_type(if entry.hard {
                tar::EntryType::Link
            } else {
                tar::EntryType::Symlink
            });
            header.set_link_name_literal(target).unwrap();
            header.set_size(0);
            header.set_cksum();
            builder.append(&header, &[][..]).unwrap();
        } else if entry.name.ends_with('/') {
            header.set_entry_type(tar::EntryType::Directory);
            header.set_size(0);
            header.set_cksum();
            builder.append(&header, &[][..]).unwrap();
        } else {
            header.set_entry_type(tar::EntryType::Regular);
            header.set_size(entry.body.len() as u64);
            header.set_cksum();
            builder.append(&header, entry.body).unwrap();
        }
    }
    builder.into_inner().unwrap()
}

fn write_tar(path: &Path, entries: &[TarFixture<'_>]) {
    fs::write(path, build_tar_bytes(entries)).unwrap();
}

fn write_tar_gz(path: &Path, entries: &[TarFixture<'_>]) {
    let tar_bytes = build_tar_bytes(entries);
    let mut encoder = GzEncoder::new(Vec::new(), Compression::fast());
    encoder.write_all(&tar_bytes).unwrap();
    fs::write(path, encoder.finish().unwrap()).unwrap();
}

fn write_zip_zst(path: &Path, entries: &[ZipFixture<'_>]) {
    let raw_zip = path.with_extension("tmp.zip");
    write_zip(&raw_zip, entries);
    let zip_bytes = fs::read(&raw_zip).unwrap();
    let compressed = ruzstd::encoding::compress_to_vec(zip_bytes.as_slice(), ruzstd::encoding::CompressionLevel::Fastest);
    fs::write(path, compressed).unwrap();
}

fn item(archive: &Path) -> ArchiveItem {
    ArchiveItem {
        archive: archive.to_string_lossy().into_owned(),
        destination: String::new(),
        mode: 0,
        strip_components: 0,
        includes: Vec::new(),
        executables: Vec::new(),
        mappings: Vec::new(),
        overlay: None,
        shorten_links: false,
        copy_links: false,
    }
}

fn read_metadata(path: &Path) -> BTreeMap<String, filemeta::Entry> {
    filemeta::read(path)
        .unwrap()
        .into_iter()
        .map(|entry| (entry.relative_path.clone(), entry))
        .collect()
}

fn gunzip(data: &[u8]) -> Vec<u8> {
    let mut decoder = GzDecoder::new(data);
    let mut out = Vec::new();
    decoder.read_to_end(&mut out).unwrap();
    out
}

#[test]
fn extracts_zip_jar_tar_gz_and_zip_zst_and_rejects_plain_tar() {
    let dir = TempDir::new().unwrap();
    let zip_path = dir.path().join("a.zip");
    let jar_path = dir.path().join("b.jar");
    let targz_path = dir.path().join("c.tar.gz");
    let zipzst_path = dir.path().join("d.zip.zst");

    write_zip(&zip_path, &[ZipFixture::file("from-zip.txt", "zip")]);
    write_zip(&jar_path, &[ZipFixture::file("from-jar.txt", "jar")]);
    write_tar_gz(&targz_path, &[TarFixture::file("from-gz.txt", "gz", 0o755)]);
    write_zip_zst(&zipzst_path, &[ZipFixture::file("from-zst.txt", "zst")]);

    let output = dir.path().join("tree");
    let metadata = dir.path().join("meta.json");
    let spec = Spec {
        items: vec![item(&zip_path), item(&jar_path), item(&targz_path), item(&zipzst_path)],
        ..Spec::default()
    };
    crate::extract::run(&spec, &output, &metadata).unwrap();

    assert_eq!(fs::read_to_string(output.join("from-zip.txt")).unwrap(), "zip");
    assert_eq!(fs::read_to_string(output.join("from-jar.txt")).unwrap(), "jar");
    assert_eq!(fs::read_to_string(output.join("from-gz.txt")).unwrap(), "gz");
    assert_eq!(fs::read_to_string(output.join("from-zst.txt")).unwrap(), "zst");

    let entries = read_metadata(&metadata);
    assert!(!entries["tree/from-zip.txt"].executable);
    assert!(!entries["tree/from-jar.txt"].executable);
    assert!(entries["tree/from-gz.txt"].executable);
    assert_eq!(entries["tree/from-gz.txt"].mode, filemeta::file_mode(true));
    assert!(!entries["tree/from-zst.txt"].executable);

    let plain_tar = dir.path().join("plain.tar");
    write_tar(&plain_tar, &[TarFixture::file("a.txt", "a", 0o644)]);
    let error = crate::extract::run(
        &Spec {
            items: vec![item(&plain_tar)],
            ..Spec::default()
        },
        &dir.path().join("t2"),
        &dir.path().join("m2.json"),
    )
    .unwrap_err();
    assert!(format!("{error:#}").contains("unsupported layout archive"), "{error:#}");
}

#[test]
fn strip_components_includes_excludes_and_executables() {
    let dir = TempDir::new().unwrap();
    let archive = dir.path().join("tool.tar.gz");
    write_tar_gz(
        &archive,
        &[
            TarFixture::dir("pkg-1.0/"),
            TarFixture::file("pkg-1.0/bin/run.sh", "#!/bin/sh\n", 0o644),
            TarFixture::file("pkg-1.0/bin/ignore.sh", "skip", 0o644),
            TarFixture::file("pkg-1.0/share/data.txt", "data", 0o644),
            TarFixture::file("pkg-1.0/README.md", "readme", 0o644),
        ],
    );

    let output = dir.path().join("tree");
    let metadata = dir.path().join("meta.json");
    let spec = Spec {
        items: vec![ArchiveItem {
            destination: "sub".to_owned(),
            strip_components: 1,
            includes: vec!["bin/**".to_owned(), "share/**".to_owned(), "!bin/ignore.sh".to_owned()],
            executables: vec!["bin/*.sh".to_owned()],
            ..item(&archive)
        }],
        ..Spec::default()
    };
    crate::extract::run(&spec, &output, &metadata).unwrap();

    assert_eq!(fs::read_to_string(output.join("sub/bin/run.sh")).unwrap(), "#!/bin/sh\n");
    assert_eq!(fs::read_to_string(output.join("sub/share/data.txt")).unwrap(), "data");
    assert!(!output.join("sub/bin/ignore.sh").exists());
    assert!(!output.join("sub/README.md").exists());

    let entries = read_metadata(&metadata);
    assert!(entries["tree/sub/bin/run.sh"].executable);
    assert!(!entries["tree/sub/share/data.txt"].executable);
}

#[test]
fn mappings_select_first_matching_rule_and_rewrite_destination() {
    let dir = TempDir::new().unwrap();
    let archive = dir.path().join("bundle.zip");
    write_zip(
        &archive,
        &[
            ZipFixture::exec("linux-x64/bin/tool", "bin"),
            ZipFixture::file("linux-x64/lib/a.so", "so"),
            ZipFixture::file("other/ignored.txt", "no"),
        ],
    );

    let output = dir.path().join("tree");
    let metadata = dir.path().join("meta.json");
    let spec = Spec {
        items: vec![ArchiveItem {
            mappings: vec![
                Mapping {
                    pattern: "macos-aarch64/**".to_owned(),
                    strip_components: 1,
                    destination: "mac".to_owned(),
                },
                Mapping {
                    pattern: "linux-x64/**".to_owned(),
                    strip_components: 1,
                    destination: "native".to_owned(),
                },
            ],
            ..item(&archive)
        }],
        ..Spec::default()
    };
    crate::extract::run(&spec, &output, &metadata).unwrap();

    assert_eq!(fs::read_to_string(output.join("native/bin/tool")).unwrap(), "bin");
    assert_eq!(fs::read_to_string(output.join("native/lib/a.so")).unwrap(), "so");
    assert!(!output.join("other").exists());

    let entries = read_metadata(&metadata);
    assert!(entries["tree/native/bin/tool"].executable);
}

#[test]
fn overlay_replaces_archive_entry_bytes_and_rejects_missing_overlay_file() {
    let dir = TempDir::new().unwrap();
    let archive = dir.path().join("base.zip");
    let overlay = dir.path().join("signed.zip");
    write_zip(
        &archive,
        &[
            ZipFixture::file("lib/native.so", "unsigned"),
            ZipFixture::file("lib/keep.txt", "keep"),
        ],
    );
    write_zip(&overlay, &[ZipFixture::file("lib/native.so", "signed-bytes")]);

    let output = dir.path().join("tree");
    let metadata = dir.path().join("meta.json");
    let spec = Spec {
        items: vec![ArchiveItem {
            overlay: Some(overlay.to_string_lossy().into_owned()),
            ..item(&archive)
        }],
        ..Spec::default()
    };
    crate::extract::run(&spec, &output, &metadata).unwrap();
    assert_eq!(fs::read_to_string(output.join("lib/native.so")).unwrap(), "signed-bytes");
    assert_eq!(fs::read_to_string(output.join("lib/keep.txt")).unwrap(), "keep");

    let missing_overlay = dir.path().join("missing-overlay.zip");
    let bad_spec = Spec {
        items: vec![ArchiveItem {
            overlay: Some(missing_overlay.to_string_lossy().into_owned()),
            ..item(&archive)
        }],
        ..Spec::default()
    };
    let error = crate::extract::run(&bad_spec, &dir.path().join("tree2"), &dir.path().join("meta2.json")).unwrap_err();
    assert!(format!("{error:#}").contains("missing-overlay.zip"), "{error:#}");
}

#[test]
fn symlinks_are_extracted_and_link_graph_is_validated() {
    let dir = TempDir::new().unwrap();
    let valid = dir.path().join("valid.tar.gz");
    write_tar_gz(
        &valid,
        &[
            TarFixture::dir("Versions/"),
            TarFixture::dir("Versions/A/"),
            TarFixture::file("Versions/A/lib.dylib", "dylib", 0o644),
            TarFixture::symlink("Versions/Current", "A"),
        ],
    );
    let output = dir.path().join("tree");
    let metadata = dir.path().join("meta.json");
    crate::extract::run(
        &Spec {
            items: vec![item(&valid)],
            ..Spec::default()
        },
        &output,
        &metadata,
    )
    .unwrap();
    let entries = read_metadata(&metadata);
    assert_eq!(entries["tree/Versions/Current"].entry_type, filemeta::EntryType::Symlink);
    assert_eq!(entries["tree/Versions/Current"].symlink_target, "A");

    let escaping = dir.path().join("escaping.tar.gz");
    write_tar_gz(&escaping, &[TarFixture::symlink("escape", "../outside")]);
    let error = crate::extract::run(
        &Spec {
            items: vec![item(&escaping)],
            ..Spec::default()
        },
        &dir.path().join("bad1"),
        &dir.path().join("bad1.json"),
    )
    .unwrap_err();
    assert!(format!("{error:#}").contains("escapes"), "{error:#}");

    let broken = dir.path().join("broken.zip");
    write_zip(&broken, &[ZipFixture::link("broken", "missing-target")]);
    let error = crate::extract::run(
        &Spec {
            items: vec![item(&broken)],
            ..Spec::default()
        },
        &dir.path().join("bad2"),
        &dir.path().join("bad2.json"),
    )
    .unwrap_err();
    assert!(format!("{error:#}").contains("unresolved symlink target"), "{error:#}");

    let cycle = dir.path().join("cycle.tar.gz");
    write_tar_gz(&cycle, &[TarFixture::dir("a/"), TarFixture::symlink("a/up", "..")]);
    let error = crate::extract::run(
        &Spec {
            items: vec![item(&cycle)],
            ..Spec::default()
        },
        &dir.path().join("bad3"),
        &dir.path().join("bad3.json"),
    )
    .unwrap_err();
    assert!(format!("{error:#}").contains("symlink directory cycle"), "{error:#}");
}

#[test]
fn cli_runs_extract_with_trace_and_reports_invalid_options() {
    let dir = TempDir::new().unwrap();
    let archive = dir.path().join("a.zip");
    write_zip(&archive, &[ZipFixture::file("hello.txt", "world")]);
    let spec_path = dir.path().join("spec.json");
    fs::write(&spec_path, serde_json::to_vec(&json!({"items": [{"archive": archive}]})).unwrap()).unwrap();
    let output = dir.path().join("tree");
    let metadata = dir.path().join("meta.json");
    let trace = dir.path().join("trace.json");

    let mut stderr = Vec::new();
    let code = crate::run(
        [
            OsString::from(format!("--spec={}", spec_path.display())),
            OsString::from(format!("--output-dir={}", output.display())),
            OsString::from(format!("--metadata-file={}", metadata.display())),
            OsString::from(format!("--trace-file={}", trace.display())),
        ],
        &mut stderr,
    );
    assert_eq!(code, 0, "stderr: {}", String::from_utf8_lossy(&stderr));
    assert!(output.join("hello.txt").exists());
    assert!(metadata.exists());
    assert!(trace.exists());

    let mut stderr = Vec::new();
    let bad_code = crate::run([OsString::from("--unknown=1")], &mut stderr);
    assert_eq!(bad_code, crate::FAILURE);
    assert!(String::from_utf8_lossy(&stderr).contains("unknown option"));
}

#[test]
fn gzip_resources_accept_jar_and_zip_keep_order_and_deflate_streams() {
    let dir = TempDir::new().unwrap();
    let first = dir.path().join("first.jar");
    let second = dir.path().join("second.zip");
    let large = "<row/>".repeat(20_000);
    write_zip(
        &first,
        &[
            ZipFixture {
                deflate: true,
                ..ZipFixture::file("deflated.xml", &large)
            },
            ZipFixture::file("same.xml", "first"),
            ZipFixture::file("empty.xml", ""),
            ZipFixture::dir("dir/"),
        ],
    );
    write_zip(&second, &[ZipFixture::file("b.xml", "b"), ZipFixture::file("same.xml", "second")]);

    let output = dir.path().join("resources");
    let mut stderr = Vec::new();
    let code = crate::run(
        [
            OsString::from("gzip-resources"),
            OsString::from(format!("--output-dir={}", output.display())),
            first.as_os_str().to_os_string(),
            second.as_os_str().to_os_string(),
        ],
        &mut stderr,
    );
    assert_eq!(code, 0, "stderr: {}", String::from_utf8_lossy(&stderr));
    assert_eq!(
        String::from_utf8(gunzip(&fs::read(output.join("same.xml.gzip")).unwrap())).unwrap(),
        "first"
    );
    assert_eq!(
        String::from_utf8(gunzip(&fs::read(output.join("b.xml.gzip")).unwrap())).unwrap(),
        "b"
    );
    assert_eq!(
        String::from_utf8(gunzip(&fs::read(output.join("deflated.xml.gzip")).unwrap())).unwrap(),
        large
    );
    assert_eq!(gunzip(&fs::read(output.join("empty.xml.gzip")).unwrap()), Vec::<u8>::new());
    assert!(!output.join("dir").exists());
    assert_eq!(&fs::read(output.join("b.xml.gzip")).unwrap()[..10], &GZIP_MEMBER_HEADER);
}

#[test]
fn gzip_resources_rejects_non_zip_and_non_xml_entries() {
    let dir = TempDir::new().unwrap();
    let tar_gz = dir.path().join("bad.tar.gz");
    write_tar_gz(&tar_gz, &[TarFixture::file("a.xml", "a", 0o644)]);
    let error = crate::gzip_resources::write_gzip_resources(&[tar_gz], &dir.path().join("out1")).unwrap_err();
    assert!(format!("{error:#}").contains("zip or jar archive"), "{error:#}");

    let non_xml = dir.path().join("non-xml.zip");
    write_zip(&non_xml, &[ZipFixture::file("notes.txt", "hello")]);
    let error = crate::gzip_resources::write_gzip_resources(&[non_xml], &dir.path().join("out2")).unwrap_err();
    assert!(format!("{error:#}").contains("unexpected file"), "{error:#}");
}

/// Extracts `items` below `root` and returns the output directory and the inventory.
fn extract(root: &TempDir, items: Vec<ArchiveItem>) -> anyhow::Result<(std::path::PathBuf, BTreeMap<String, filemeta::Entry>)> {
    let output = root.path().join("tree");
    let metadata = root.path().join("meta.json");
    crate::extract::run(&Spec { items, ..Spec::default() }, &output, &metadata)?;
    Ok((output, read_metadata(&metadata)))
}

/// Expects a refusal that names `message` and leaves no output directory.
#[track_caller]
fn assert_refused(root: &TempDir, items: Vec<ArchiveItem>, message: &str) {
    let error = extract(root, items).unwrap_err();
    assert!(format!("{error:#}").contains(message), "{error:#}");
    assert!(!root.path().join("tree").exists(), "a refused archive wrote its output");
}

/// The GDB archives have such links, for example from `bin/ld.bfd` to `bin/ld`.
#[test]
fn a_hard_link_becomes_a_copy_of_its_target() {
    let dir = TempDir::new().unwrap();
    let archive = dir.path().join("gdb.tar.gz");
    write_tar_gz(
        &archive,
        &[
            TarFixture::file("bin/nm", "nm", 0o755),
            TarFixture::file("bin/ld", "ld", 0o755),
            TarFixture::hard_link("bin/ld.bfd", "bin/ld"),
            TarFixture::file("bin/objcopy", "objcopy", 0o755),
            TarFixture::hard_link("x/bin/nm", "./bin/nm"),
            TarFixture::hard_link("x/bin/ld.bfd", "bin/ld.bfd"),
            TarFixture::hard_link("x/bin/objcopy", "bin/objcopy"),
        ],
    );
    let (output, entries) = extract(&dir, vec![item(&archive)]).unwrap();
    for (name, content) in [
        ("bin/ld.bfd", "ld"),
        ("x/bin/nm", "nm"),
        ("x/bin/ld.bfd", "ld"),
        ("x/bin/objcopy", "objcopy"),
    ] {
        assert_eq!(fs::read_to_string(output.join(name)).unwrap(), content, "{name}");
        let entry = &entries[&format!("tree/{name}")];
        assert_eq!(entry.entry_type, filemeta::EntryType::File, "{name}");
        assert!(entry.executable, "{name}");
    }
}

#[test]
fn a_hard_link_keeps_its_bytes_when_the_includes_drop_its_target() {
    let dir = TempDir::new().unwrap();
    let archive = dir.path().join("gdb.tar.gz");
    write_tar_gz(
        &archive,
        &[
            TarFixture::file("bin/ld", "ld", 0o755),
            TarFixture::hard_link("bin/ld.bfd", "bin/ld"),
        ],
    );
    let filtered = ArchiveItem {
        includes: vec!["!bin/ld".to_owned()],
        ..item(&archive)
    };
    let (output, _) = extract(&dir, vec![filtered]).unwrap();
    assert_eq!(fs::read_to_string(output.join("bin/ld.bfd")).unwrap(), "ld");
    assert!(!output.join("bin/ld").exists());
}

#[test]
fn a_hard_link_without_a_file_target_fails() {
    let dir = TempDir::new().unwrap();
    let missing = dir.path().join("missing.tar.gz");
    write_tar_gz(&missing, &[TarFixture::hard_link("bin/ld.bfd", "bin/ld")]);
    let error = extract(&dir, vec![item(&missing)]).unwrap_err();
    assert!(
        format!("{error:#}").contains(r#"hard link target "bin/ld" is not a file of"#),
        "{error:#}"
    );

    let dir = TempDir::new().unwrap();
    let outside = dir.path().join("outside.tar.gz");
    write_tar_gz(&outside, &[TarFixture::hard_link("bin/ld.bfd", "../outside")]);
    assert_refused(&dir, vec![item(&outside)], "has the unsafe target");
}

#[cfg(unix)]
#[test]
fn a_link_chain_of_a_framework_becomes_short_on_request() {
    let root = TempDir::new().unwrap();
    let archive = root.path().join("framework.tar.gz");
    write_tar_gz(
        &archive,
        &[
            TarFixture::file("Versions/A/Tool", "tool", 0o755),
            TarFixture::symlink("Versions/Current", "A"),
            TarFixture::symlink("Tool", "Versions/Current/Tool"),
        ],
    );
    assert_refused(&root, vec![item(&archive)], "unsupported symbolic link chain");

    let (output, metadata) = extract(
        &root,
        vec![ArchiveItem {
            shorten_links: true,
            ..item(&archive)
        }],
    )
    .unwrap();
    assert_eq!(fs::read_link(output.join("Tool")).unwrap(), Path::new("Versions/A/Tool"));
    assert_eq!(fs::read_link(output.join("Versions/Current")).unwrap(), Path::new("A"));
    assert!(
        metadata
            .iter()
            .any(|(name, entry)| name.ends_with("/Tool") && entry.symlink_target == "Versions/A/Tool"),
        "{metadata:?}"
    );
}

#[cfg(unix)]
#[test]
fn a_link_becomes_a_copy_of_its_target_on_request() {
    let root = TempDir::new().unwrap();
    let archive = root.path().join("framework.tar.gz");
    write_tar_gz(
        &archive,
        &[
            TarFixture::file("Versions/A/Tool", "tool", 0o755),
            TarFixture::file("Versions/A/Resources/Info.plist", "plist", 0o644),
            TarFixture::symlink("Versions/Current", "A"),
            TarFixture::symlink("Resources", "Versions/Current/Resources"),
            TarFixture::symlink("Tool", "Versions/Current/Tool"),
        ],
    );
    let (output, metadata) = extract(
        &root,
        vec![ArchiveItem {
            copy_links: true,
            ..item(&archive)
        }],
    )
    .unwrap();
    for (path, content) in [
        ("Tool", "tool"),
        ("Resources/Info.plist", "plist"),
        ("Versions/Current/Tool", "tool"),
        ("Versions/Current/Resources/Info.plist", "plist"),
        ("Versions/A/Tool", "tool"),
    ] {
        assert_eq!(fs::read_to_string(output.join(path)).unwrap(), content, "{path}");
    }
    assert!(!fs::symlink_metadata(output.join("Versions/Current")).unwrap().is_symlink());
    assert!(
        metadata
            .iter()
            .any(|(name, entry)| name.ends_with("/Current/Tool") && entry.executable),
        "{metadata:?}"
    );
    assert!(metadata.iter().all(|(_, entry)| entry.symlink_target.is_empty()), "{metadata:?}");
}

#[test]
fn a_copy_of_a_link_to_its_parent_fails() {
    let root = TempDir::new().unwrap();
    let archive = root.path().join("cycle.tar.gz");
    write_tar_gz(
        &archive,
        &[
            TarFixture::file("dir/file", "file", 0o644),
            TarFixture::symlink("dir/self", "../dir"),
        ],
    );
    let copied = ArchiveItem {
        copy_links: true,
        ..item(&archive)
    };
    assert_refused(&root, vec![copied], "holds the link");
}

#[test]
fn unsafe_entry_names_are_refused_before_the_first_write() {
    for name in ["../outside.txt", "/outside.txt", "a/../../outside.txt"] {
        let dir = TempDir::new().unwrap();
        let archive = dir.path().join("unsafe.tar.gz");
        write_tar_gz(
            &archive,
            &[TarFixture::file("first.txt", "first", 0o644), TarFixture::file(name, "no", 0o644)],
        );
        assert_refused(&dir, vec![item(&archive)], "unsafe archive path");
    }
}

#[test]
fn conflicting_entry_names_are_refused_before_the_first_write() {
    let dir = TempDir::new().unwrap();
    let archive = dir.path().join("casing.tar.gz");
    write_tar_gz(
        &archive,
        &[TarFixture::file("Bin/a", "a", 0o644), TarFixture::file("bin/b", "b", 0o644)],
    );
    assert_refused(&dir, vec![item(&archive)], "ambiguous path casing");

    let archive = dir.path().join("kinds.tar.gz");
    write_tar_gz(&archive, &[TarFixture::file("a", "a", 0o644), TarFixture::file("a/b", "b", 0o644)]);
    assert_refused(&dir, vec![item(&archive)], r#"layout asset parent "a" is not a directory"#);
}

#[test]
fn a_zip_that_repeats_an_entry_name_is_refused() {
    let dir = TempDir::new().unwrap();
    let archive = dir.path().join("repeated.zip");
    write_zip(&archive, &[ZipFixture::file("one.txt", "1"), ZipFixture::file("two.txt", "2")]);
    // The zip writer refuses a repeated name, so the test renames the second entry in the bytes.
    let mut bytes = fs::read(&archive).unwrap();
    for at in 0..bytes.len() - 7 {
        if &bytes[at..at + 7] == b"two.txt" {
            bytes[at..at + 7].copy_from_slice(b"one.txt");
        }
    }
    fs::write(&archive, bytes).unwrap();
    assert_refused(&dir, vec![item(&archive)], "the zip repeats the entry name");
}

#[test]
fn a_shared_destination_takes_the_first_entry_and_fails_in_a_zip_zst() {
    let dir = TempDir::new().unwrap();
    let files = [ZipFixture::file("x/a.txt", "first"), ZipFixture::file("y/a.txt", "second")];
    let stripped = |archive: &Path| ArchiveItem {
        strip_components: 1,
        ..item(archive)
    };
    let streamed = dir.path().join("shared.zip.zst");
    write_zip_zst(&streamed, &files);
    assert_refused(&dir, vec![stripped(&streamed)], r#"duplicate archive destination "a.txt""#);

    let archive = dir.path().join("shared.zip");
    write_zip(&archive, &files);
    let (output, _) = extract(&dir, vec![stripped(&archive)]).unwrap();
    assert_eq!(fs::read_to_string(output.join("a.txt")).unwrap(), "first");
}

#[test]
fn a_zip_zst_with_data_after_its_frame_is_refused() {
    let dir = TempDir::new().unwrap();
    let archive = dir.path().join("trailing.zip.zst");
    write_zip_zst(&archive, &[ZipFixture::file("a.txt", "a")]);
    let mut bytes = fs::read(&archive).unwrap();
    bytes.push(0);
    fs::write(&archive, bytes).unwrap();
    assert_refused(&dir, vec![item(&archive)], "holds data after its zstd frame");
}

#[test]
fn a_declared_mode_replaces_the_modes_of_the_archive() {
    let dir = TempDir::new().unwrap();
    let archive = dir.path().join("modes.tar.gz");
    write_tar_gz(
        &archive,
        &[TarFixture::file("tool", "tool", 0o751), TarFixture::file("data", "data", 0o600)],
    );
    for (mode, tool, data) in [(0, true, false), (0o644, false, false), (0o755, true, true)] {
        let output = TempDir::new().unwrap();
        let (_, entries) = extract(&output, vec![ArchiveItem { mode, ..item(&archive) }]).unwrap();
        for (name, executable) in [("tree/tool", tool), ("tree/data", data)] {
            assert_eq!(entries[name].executable, executable, "{name} with the mode {mode:o}");
            assert_eq!(entries[name].mode, filemeta::file_mode(executable), "{name} with the mode {mode:o}");
        }
    }
}

fn profiler_spec(backend: &Path, profiler: &Path) -> Spec {
    Spec {
        items: vec![item(profiler)],
        deps_json: Some(DepsJson {
            backend_archives: vec![backend.to_string_lossy().into_owned()],
            backend_path: "../../DotFiles".to_owned(),
        }),
        ..Spec::default()
    }
}

#[test]
fn deps_json_takes_the_libraries_of_the_backend() {
    let dir = TempDir::new().unwrap();
    let backend = dir.path().join("backend.zip");
    let profiler = dir.path().join("profiler.zip");
    write_zip(
        &backend,
        &[
            ZipFixture::file("NetCore/Shared.dll", "shared"),
            ZipFixture::file("NetCore/Both.dll", "both"),
        ],
    );
    let deps_json = "{\n  \"NetCore/Shared.dll\": {},\n  \"NetCore/Both.dll\": {},\n  \"NetCore/Own.dll\": {}\n}";
    write_zip(
        &profiler,
        &[
            ZipFixture::file("NetCore/Both.dll", "both"),
            ZipFixture::file("NetCore/Own.dll", "own"),
            ZipFixture::file("tool.deps.json", deps_json),
            ZipFixture::file("nested/tool.deps.json", deps_json),
        ],
    );

    let output = dir.path().join("tree");
    let metadata = dir.path().join("meta.json");
    crate::extract::run(&profiler_spec(&backend, &profiler), &output, &metadata).unwrap();

    let patched = fs::read_to_string(output.join("tool.deps.json")).unwrap();
    assert_eq!(
        patched,
        "{\n  \"../../DotFiles/NetCore/Shared.dll\": {},\n  \"../../DotFiles/NetCore/Both.dll\": {},\n  \"NetCore/Own.dll\": {}\n}"
    );
    assert_eq!(fs::read_to_string(output.join("nested/tool.deps.json")).unwrap(), deps_json);
    assert_eq!(read_metadata(&metadata)["tree/tool.deps.json"].size, patched.len() as u64);
}

#[test]
fn deps_json_rejects_a_library_that_nothing_holds() {
    let dir = TempDir::new().unwrap();
    let backend = dir.path().join("backend.zip");
    let profiler = dir.path().join("profiler.zip");
    write_zip(&backend, &[ZipFixture::file("Rider.Backend.dll", "backend")]);
    write_zip(&profiler, &[ZipFixture::file("tool.deps.json", "{\"NetCore/Absent.dll\": {}}")]);

    let error = crate::extract::run(
        &profiler_spec(&backend, &profiler),
        &dir.path().join("tree"),
        &dir.path().join("meta.json"),
    )
    .unwrap_err();
    let message = format!("{error:#}");
    assert!(
        message.contains("tool.deps.json") && message.contains("NetCore/Absent.dll"),
        "{message}"
    );
}

#[test]
fn an_extra_file_joins_the_tree_and_replaces_no_file() {
    let dir = TempDir::new().unwrap();
    let archive = dir.path().join("a.zip");
    write_zip(&archive, &[ZipFixture::file("a.txt", "archive")]);
    let log = dir.path().join("source.xml");
    fs::write(&log, "log").unwrap();
    let spec = |destination: &str| Spec {
        items: vec![item(&archive)],
        files: vec![ExtraFile {
            source: log.to_string_lossy().into_owned(),
            destination: destination.to_owned(),
        }],
        ..Spec::default()
    };

    let output = dir.path().join("tree");
    let metadata = dir.path().join("meta.json");
    crate::extract::run(&spec("conf/log.xml"), &output, &metadata).unwrap();
    assert_eq!(fs::read_to_string(output.join("conf/log.xml")).unwrap(), "log");
    assert!(read_metadata(&metadata).contains_key("tree/conf/log.xml"));

    let error = crate::extract::run(&spec("a.txt"), &dir.path().join("t2"), &dir.path().join("m2.json")).unwrap_err();
    assert!(format!("{error:#}").contains("an archive also gives"), "{error:#}");
}
