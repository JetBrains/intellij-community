// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The tests of the tool through `run`: the options, the tree with its inventory, the archive and the skip check. The
//! signing step is in `tests/signing.rs`.

use std::collections::BTreeMap;
use std::fs::{self, File};
use std::io::{Read as _, Write as _};
use std::path::{Path, PathBuf};

use filemeta::EntryType;
use testkit::TempDir;
use zip::write::SimpleFileOptions;
use zip::{CompressionMethod, ZipWriter};

use crate::run;

mod check;
mod home;
mod pool;
#[cfg(unix)]
mod signing;

/// Writes a jar with the `zip` crate, which shares no code with the reader of `jarpack`.
fn write_jar(path: &Path, entries: &[(&str, &[u8])]) {
    let mut writer = ZipWriter::new(File::create(path).expect("a fixture jar"));
    let options = SimpleFileOptions::default().compression_method(CompressionMethod::Deflated);
    for (name, data) in entries {
        writer.start_file(*name, options).expect("an entry");
        writer.write_all(data).expect("the entry data");
    }
    writer.finish().expect("a closed fixture jar");
}

/// A jna-like library. The spawn helper of pty4j is here because it is the one name without an extension that
/// nativelib knows as a native.
const JNA_ENTRIES: [(&str, &[u8]); 6] = [
    ("com/sun/jna/Native.class", b"not really a class"),
    ("com/sun/jna/darwin-aarch64/libjnidispatch.jnilib", b"arm dispatch"),
    ("com/sun/jna/darwin-x86-64/libjnidispatch.jnilib", b"intel dispatch"),
    ("com/sun/jna/linux-x86-64/libjnidispatch.so", b"linux dispatch"),
    ("com/sun/jna/darwin-aarch64/pty4j-unix-spawn-helper", b"an executable"),
    ("com/sun/jna/win32-x86-64/jnidispatch.dll", b"windows dispatch"),
];

struct Fixture {
    dir: TempDir,
}

impl Fixture {
    fn new() -> Self {
        let fixture = Self { dir: TempDir::new() };
        write_jar(&fixture.path("jna-5.14.0.jar"), &JNA_ENTRIES);
        fixture
    }

    fn path(&self, relative: &str) -> PathBuf {
        self.dir.path().join(relative)
    }

    fn arg(&self, option: &str, relative: &str) -> String {
        format!("{option}={}", self.path(relative).display())
    }

    /// Runs the tool on the jna jar for `platform`, with the extra options `extra`.
    fn run(&self, platform: &str, extra: &[String]) -> testkit::Run {
        let mut args = vec![
            self.arg("--library", "jna-5.14.0.jar"),
            "--native-lib=jna".to_owned(),
            format!("--platform={platform}"),
        ];
        args.extend_from_slice(extra);
        testkit::run_tool(run, &args)
    }

    fn tree_args(&self) -> Vec<String> {
        vec![
            self.arg("--tree", "out/native"),
            self.arg("--metadata-file", "native.metadata.json"),
        ]
    }

    fn archive_args(&self) -> Vec<String> {
        vec![self.arg("--archive", "native.tar")]
    }
}

/// The regular files below `root` with their modes, keyed by slash path.
fn tree_files(root: &Path) -> BTreeMap<String, u32> {
    let mut files = BTreeMap::new();
    for entry in fs::read_dir(root).unwrap() {
        let path = entry.unwrap().path();
        let metadata = fs::metadata(&path).unwrap();
        let name = path.file_name().unwrap().to_string_lossy().into_owned();
        if metadata.is_dir() {
            files.extend(tree_files(&path).into_iter().map(|(key, mode)| (format!("{name}/{key}"), mode)));
        } else {
            files.insert(name, testkit::permission_bits(&metadata));
        }
    }
    files
}

/// The path and the bytes of each entry of the archive.
#[cfg(unix)]
fn archive_entries_bytes(path: &Path) -> Vec<(String, Vec<u8>)> {
    let mut archive = tar::Archive::new(File::open(path).unwrap());
    let mut result = Vec::new();
    for entry in archive.entries().unwrap() {
        let mut entry = entry.unwrap();
        let mut data = Vec::new();
        entry.read_to_end(&mut data).unwrap();
        result.push((entry.path().unwrap().to_string_lossy().into_owned(), data));
    }
    result
}

/// Each header of the archive: the path, the type, the mode, the time, the owner and the bytes.
fn archive_entries(path: &Path) -> Vec<(String, String)> {
    let mut archive = tar::Archive::new(File::open(path).unwrap());
    let mut result = Vec::new();
    for entry in archive.entries().unwrap() {
        let mut entry = entry.unwrap();
        let header = entry.header().clone();
        assert!(header.as_ustar().is_some(), "a ustar header");
        let mut data = String::new();
        entry.read_to_string(&mut data).unwrap();
        let record = format!(
            "{:?} {:o} mtime={} uid={} gid={} user={:?} group={:?}",
            header.entry_type(),
            header.mode().unwrap(),
            header.mtime().unwrap(),
            header.uid().unwrap(),
            header.gid().unwrap(),
            header.username().unwrap().unwrap(),
            header.groupname().unwrap().unwrap(),
        );
        result.push((entry.path().unwrap().to_string_lossy().into_owned(), format!("{record} {data}")));
    }
    result
}

#[test]
fn the_tree_holds_the_files_of_the_platform_and_the_inventory_names_them() {
    let fixture = Fixture::new();
    fixture.run("darwin_aarch64", &fixture.tree_args()).assert_success();
    let tree = fixture.path("out/native");
    let files = tree_files(&tree);
    let want = BTreeMap::from([
        ("aarch64/libjnidispatch.jnilib".to_owned(), 0o644),
        ("aarch64/pty4j-unix-spawn-helper".to_owned(), if cfg!(unix) { 0o755 } else { 0o644 }),
    ]);
    assert_eq!(files, want);
    assert_eq!(fs::read(tree.join("aarch64/libjnidispatch.jnilib")).unwrap(), b"arm dispatch");

    let entries = filemeta::read(&fixture.path("native.metadata.json")).unwrap();
    let keys: Vec<&str> = entries.iter().map(|item| item.relative_path.as_str()).collect();
    // The root by the name of the directory, and every directory and file below it. No jar.
    assert_eq!(
        keys,
        [
            "native",
            "native/aarch64",
            "native/aarch64/libjnidispatch.jnilib",
            "native/aarch64/pty4j-unix-spawn-helper",
        ]
    );
    assert_eq!(entries[0].entry_type, EntryType::Directory);
    assert_eq!(entries[1].entry_type, EntryType::Directory);
    let library = &entries[2];
    let expected = filemeta::inspect(&tree.join("aarch64/libjnidispatch.jnilib"), &library.relative_path).unwrap();
    assert_eq!(*library, expected);
    assert!(library.mode == 0o644 && !library.executable);
    let helper = &entries[3];
    assert!(helper.mode == 0o755 && helper.executable, "{helper:?}");
}

#[test]
fn a_platform_without_a_native_gives_an_empty_tree_and_an_empty_archive() {
    let fixture = Fixture::new();
    let mut extra = fixture.tree_args();
    extra.extend(fixture.archive_args());
    fixture.run("linux_aarch64", &extra).assert_success();
    assert!(tree_files(&fixture.path("out/native")).is_empty());
    let entries = filemeta::read(&fixture.path("native.metadata.json")).unwrap();
    let keys: Vec<(&str, EntryType)> = entries.iter().map(|item| (item.relative_path.as_str(), item.entry_type)).collect();
    assert_eq!(keys, [("native", EntryType::Directory)]);
    assert_eq!(archive_entries(&fixture.path("native.tar")), []);
    // Two zero blocks end an empty archive.
    assert_eq!(fs::read(fixture.path("native.tar")).unwrap(), vec![0; 1024]);
}

#[test]
fn the_archive_holds_regular_files_in_path_order_with_fixed_headers() {
    let fixture = Fixture::new();
    fixture.run("all", &fixture.archive_args()).assert_success();
    let entries = archive_entries(&fixture.path("native.tar"));
    let fixed = "mtime=0 uid=0 gid=0 user=\"\" group=\"\"";
    assert_eq!(
        entries,
        [
            (
                "aarch64/libjnidispatch.jnilib".to_owned(),
                format!("Regular 644 {fixed} arm dispatch")
            ),
            (
                "aarch64/pty4j-unix-spawn-helper".to_owned(),
                format!("Regular 755 {fixed} an executable")
            ),
            ("amd64/jnidispatch.dll".to_owned(), format!("Regular 644 {fixed} windows dispatch")),
            (
                "amd64/libjnidispatch.jnilib".to_owned(),
                format!("Regular 644 {fixed} intel dispatch")
            ),
            ("amd64/libjnidispatch.so".to_owned(), format!("Regular 644 {fixed} linux dispatch")),
        ]
    );
    // The archive and the tree of one platform hold the same files with the same modes.
    let mut extra = fixture.tree_args();
    extra.push(fixture.arg("--archive", "darwin.tar"));
    fixture.run("darwin_aarch64", &extra).assert_success();
    let archived: Vec<String> = archive_entries(&fixture.path("darwin.tar"))
        .into_iter()
        .map(|(path, _)| path)
        .collect();
    let tree: Vec<String> = tree_files(&fixture.path("out/native")).into_keys().collect();
    assert_eq!(archived, tree);
}

#[test]
fn the_skip_rules_must_cover_every_native_entry() {
    let fixture = Fixture::new();
    let rules = fixture.path("skipped.txt");
    fs::write(
        &rules,
        "com/sun/jna/darwin-aarch64/\ncom/sun/jna/darwin-x86-64/libjnidispatch.jnilib\n\ncom/sun/jna/win32-x86-64/jnidispatch.dll\n",
    )
    .unwrap();
    let mut extra = fixture.archive_args();
    extra.push(fixture.arg("--skipped-file", "skipped.txt"));
    fixture.run("linux_x64", &extra).assert_error(&format!(
        "{}: no skip rule covers the native entries com/sun/jna/linux-x86-64/libjnidispatch.so",
        fixture.path("jna-5.14.0.jar").display()
    ));
    assert!(!fixture.path("native.tar").exists(), "a refused run wrote the archive");
    fs::write(&rules, "com/sun/jna/\n").unwrap();
    fixture.run("linux_x64", &extra).assert_success();
}

#[test]
fn the_tool_refuses_a_tree_that_holds_an_entry() {
    let fixture = Fixture::new();
    fs::create_dir_all(fixture.path("out/native")).unwrap();
    fs::write(fixture.path("out/native/zeta"), b"stale").unwrap();
    fs::write(fixture.path("out/native/stale"), b"stale").unwrap();
    fixture
        .run("darwin_aarch64", &fixture.tree_args())
        .assert_error("is not empty: stale");
    assert!(!fixture.path("native.metadata.json").exists());
}

#[test]
fn the_tool_refuses_what_it_cannot_act_on() {
    let fixture = Fixture::new();
    write_jar(&fixture.path("bar-1.0.jar"), &[("com/bar/Bar.class", b"class")]);
    write_jar(&fixture.path("foo-6.0.jar"), &[("com/x/linux-x86-64/../../evil.so", b"escapes")]);
    let tree = fixture.tree_args();
    let archive = fixture.archive_args();
    for (case, platform, extra, message) in [
        ("no output", "linux_x64", vec![], "at least one output is required"),
        ("a tree alone", "linux_x64", vec![tree[0].clone()], "required together"),
        ("a metadata file alone", "linux_x64", vec![tree[1].clone()], "required together"),
        (
            "an unknown platform",
            "macos_x64",
            archive.clone(),
            "\"macos_x64\" is not a host platform",
        ),
        (
            "an output that is the library",
            "linux_x64",
            vec![fixture.arg("--archive", "jna-5.14.0.jar")],
            "is an input",
        ),
        (
            "an output named twice",
            "linux_x64",
            vec![tree[0].clone(), fixture.arg("--metadata-file", "out/native")],
            "is named twice",
        ),
        (
            "an unknown option",
            "linux_x64",
            vec!["--native-tree=x".to_owned()],
            "unknown option",
        ),
    ] {
        let outcome = fixture.run(platform, &extra);
        testkit::require_case_error(case, if outcome.code == 0 { Ok(()) } else { Err(outcome.errors) }, message);
    }
    for (case, jar, lib, message) in [
        (
            "another library",
            "jna-5.14.0.jar",
            "pty4j",
            "the jar is of the library \"jna\", not of the native library \"pty4j\"",
        ),
        ("a library without a native", "bar-1.0.jar", "bar", "holds no native entry"),
        ("an unsafe native path", "foo-6.0.jar", "foo", "unsafe entry name"),
    ] {
        let outcome = testkit::run_tool(
            run,
            &[
                fixture.arg("--library", jar),
                format!("--native-lib={lib}"),
                "--platform=linux_x64".to_owned(),
                archive[0].clone(),
            ],
        );
        testkit::require_case_error(case, if outcome.code == 0 { Ok(()) } else { Err(outcome.errors) }, message);
    }
}

/// The tree, the inventory and the archive do not depend on the umask. Each directory that the tool creates gets the
/// mode 0755, as the inventory records it. So the test runs itself again in a child process under each umask.
#[cfg(unix)]
#[test]
fn the_outputs_do_not_depend_on_the_umask() {
    let Some(setup) = testkit::rerun_under_shell_with_equal_output(
        "tests::the_outputs_do_not_depend_on_the_umask",
        &["umask 022", "umask 002", "umask 077"],
    ) else {
        return;
    };
    let fixture = Fixture::new();
    let mut extra = fixture.tree_args();
    extra.extend(fixture.archive_args());
    fixture.run("darwin_aarch64", &extra).assert_success();
    for relative in ["out", "out/native", "out/native/aarch64"] {
        let mode = testkit::permission_bits(&fs::metadata(fixture.path(relative)).unwrap());
        assert!(mode == 0o755, "{relative}: the mode is {mode:o}, not 755 under `{setup}`");
    }
    let mut bytes = fs::read(fixture.path("native.metadata.json")).unwrap();
    bytes.extend(fs::read(fixture.path("native.tar")).unwrap());
    testkit::report_child_output(&bytes);
}
