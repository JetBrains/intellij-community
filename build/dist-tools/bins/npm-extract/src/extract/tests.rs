// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::fs;
use std::path::Path;

use flate2::Compression;
use flate2::write::GzEncoder;
use tar::{Builder, EntryType, Header};
use testkit::{TempDir, read_text, require_absent};

use crate::extract::extract;
use crate::pattern::Pattern;

/// Writes a gzip tarball with the entries `(name, kind, content)`.
pub(crate) fn write_tarball(path: &Path, entries: &[(&str, EntryType, &str)]) {
    let mut builder = Builder::new(GzEncoder::new(fs::File::create(path).unwrap(), Compression::fast()));
    for (name, kind, content) in entries {
        let mut header = Header::new_gnu();
        header.set_entry_type(*kind);
        header.set_size(content.len() as u64);
        header.set_mode(if *kind == EntryType::Directory { 0o755 } else { 0o644 });
        if *kind == EntryType::Symlink {
            header.set_link_name(content).unwrap();
            header.set_size(0);
        }
        builder.append_data(&mut header, name, content.as_bytes()).unwrap();
    }
    builder.into_inner().unwrap().finish().unwrap();
}

#[test]
fn the_top_directory_is_stripped_and_the_excluded_entries_are_skipped() {
    let temp = TempDir::new();
    let tarball = temp.path().join("package.tgz");
    write_tarball(
        &tarball,
        &[
            ("package/", EntryType::Directory, ""),
            ("package/package.json", EntryType::Regular, "{}"),
            ("package/README.md", EntryType::Regular, "readme"),
            ("package/lib/index.js", EntryType::Regular, "index"),
            ("package/lib/.npmignore", EntryType::Regular, "x"),
            ("top-level-file", EntryType::Regular, "dropped"),
        ],
    );
    let destination = temp.path().join("node_modules").join("a");
    let exclude = [Pattern::parse("*.md").unwrap(), Pattern::parse(".*ignore").unwrap()];
    extract(&tarball, &destination, &exclude).unwrap();

    assert_eq!(read_text(destination.join("package.json")), "{}");
    assert_eq!(read_text(destination.join("lib").join("index.js")), "index");
    require_absent(destination.join("README.md"));
    require_absent(destination.join("lib").join(".npmignore"));
    require_absent(destination.join("top-level-file"));
}

#[test]
fn a_types_package_with_another_top_directory_is_stripped_too() {
    let temp = TempDir::new();
    let tarball = temp.path().join("package.tgz");
    write_tarball(&tarball, &[("node/index.d.ts", EntryType::Regular, "types")]);
    let destination = temp.path().join("types");
    extract(&tarball, &destination, &[]).unwrap();
    assert_eq!(read_text(destination.join("index.d.ts")), "types");
}

#[test]
fn a_link_entry_is_refused() {
    let temp = TempDir::new();
    let tarball = temp.path().join("package.tgz");
    write_tarball(&tarball, &[("package/link", EntryType::Symlink, "target")]);
    let error = extract(&tarball, &temp.path().join("out"), &[]).unwrap_err();
    assert_eq!(
        format!("{error:#}"),
        format!(
            "{}: the entry package/link is of the kind Symlink, but a package holds only files and directories",
            tarball.display()
        )
    );
}

#[test]
fn a_parent_element_is_refused() {
    let temp = TempDir::new();
    let tarball = temp.path().join("package.tgz");
    // `Builder::append_data` refuses `..`, so the name goes into the header directly.
    let mut builder = Builder::new(GzEncoder::new(fs::File::create(&tarball).unwrap(), Compression::fast()));
    let mut header = Header::new_gnu();
    header.as_gnu_mut().unwrap().name[..15].copy_from_slice(b"package/../evil");
    header.set_entry_type(EntryType::Regular);
    header.set_size(0);
    header.set_mode(0o644);
    header.set_cksum();
    builder.append(&header, &[][..]).unwrap();
    builder.into_inner().unwrap().finish().unwrap();

    let error = extract(&tarball, &temp.path().join("out"), &[]).unwrap_err();
    assert_eq!(
        format!("{error:#}"),
        format!("{}: entry package/../evil: the name contains `..`", tarball.display())
    );
}
