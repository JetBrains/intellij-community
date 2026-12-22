// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The selection of the signing candidates of a pool, and the signing of the candidates, through `run`.

use std::fs::{self, File};
use std::io::Write as _;
use std::path::Path;

use testkit::TempDir;
use testkit::native::{MH_DYLIB, MH_EXECUTE, MH_OBJECT, MachOSignature, mac_signature, mach_o, pe, windows_signature};
use zip::ZipWriter;
use zip::write::SimpleFileOptions;

use crate::run;
#[cfg(unix)]
use crate::test_support::{fake_client, options_text};

fn write_jar(path: &Path, entries: &[(&str, &[u8])]) {
    let mut writer = ZipWriter::new(File::create(path).unwrap());
    for (name, data) in entries {
        writer.start_file(*name, SimpleFileOptions::default()).unwrap();
        writer.write_all(data).unwrap();
    }
    writer.finish().unwrap();
}

fn write(path: &Path, data: &[u8]) {
    fs::create_dir_all(path.parent().unwrap()).unwrap();
    fs::write(path, data).unwrap();
}

fn entries(zip: &Path) -> Vec<(String, Vec<u8>)> {
    let jar = jarpack::Jar::open(zip).unwrap();
    jar.entries()
        .map(|entry| (entry.name.to_owned(), jar.data(&entry).unwrap().into_owned()))
        .collect()
}

/// The pool `p`: two loose files and a jar by file lines, and a tree.
struct Pool {
    dir: TempDir,
    helper: Vec<u8>,
    dll: Vec<u8>,
    exe: Vec<u8>,
}

impl Pool {
    fn new() -> Self {
        let dir = TempDir::new();
        let root = dir.path().join("pool");
        let helper = mach_o(MH_EXECUTE, &MachOSignature::AdHoc);
        let dll = pe(None);
        let exe = {
            let mut exe = pe(None);
            exe.extend(b"another file");
            exe
        };
        write(&root.join("p/bin/helper"), &helper);
        write(
            &root.join("p/bin/libsigned.dylib"),
            &mach_o(MH_DYLIB, &MachOSignature::Cms(&mac_signature())),
        );
        write(&root.join("p/bin/object.o"), &mach_o(MH_OBJECT, &MachOSignature::None));
        fs::create_dir_all(root.join("p/lib")).unwrap();
        let mut inner = Vec::new();
        {
            let mut writer = ZipWriter::new(std::io::Cursor::new(&mut inner));
            writer.start_file("nested.dll", SimpleFileOptions::default()).unwrap();
            writer.write_all(&pe(None)).unwrap();
            writer.finish().unwrap();
        }
        write_jar(
            &root.join("p/lib/x.jar"),
            &[
                ("org/X.class", &mach_o(MH_DYLIB, &MachOSignature::AdHoc)),
                ("win/a.dll", &dll),
                ("win/signed.dll", &pe(Some(&windows_signature()))),
                ("linux/liba.so", b"\x7fELF linux"),
                ("inner.jar", &inner),
            ],
        );
        write(&root.join("tree/tools/tool.exe"), &exe);
        write(&root.join("tree/tools/copy/helper"), &helper);
        write(&root.join("tree/readme.txt"), b"text");
        fs::write(
            root.join("pool.context-plugins.txt"),
            "p/bin/helper\tp/bin/helper\n\
             p/bin/libsigned.dylib\tp/bin/libsigned.dylib\n\
             p/bin/object.o\tp/bin/object.o\n\
             p/helpers/\ttree/\n\
             p/lib/x.jar\tp/lib/x.jar\n",
        )
        .unwrap();
        Self { dir, helper, dll, exe }
    }

    fn select(&self) -> testkit::Run {
        testkit::run_tool(
            run,
            &[
                format!("--pool={}", self.dir.join("pool/pool.context-plugins.txt")),
                format!("--candidates={}", self.dir.join("candidates.zip")),
                format!("--candidate-index={}", self.dir.join("candidates.tsv")),
            ],
        )
    }
}

fn content_name(data: &[u8], name: &str) -> String {
    use sha2::Digest as _;
    use std::fmt::Write as _;
    let hex = sha2::Sha256::digest(data).iter().fold(String::with_capacity(64), |mut text, byte| {
        let _ = write!(text, "{byte:02x}");
        text
    });
    format!("{hex}/{name}")
}

/// Each unsigned native file of the pool is a candidate once, under the name of its content, and the index names each
/// pool path. A signed file, a Mach-O object, a Linux file, a class and an entry of a jar inside a jar are no candidate.
#[test]
fn the_candidates_are_the_unsigned_native_files_of_the_pool() {
    let pool = Pool::new();
    pool.select().assert_success();

    let helper = content_name(&pool.helper, "helper");
    let dll = content_name(&pool.dll, "a.dll");
    let exe = content_name(&pool.exe, "tool.exe");
    assert_eq!(
        fs::read_to_string(pool.dir.path().join("candidates.tsv")).unwrap(),
        format!(
            "p/bin/helper\t{helper}\n\
             p/helpers/tools/copy/helper\t{helper}\n\
             p/helpers/tools/tool.exe\t{exe}\n\
             p/lib/x.jar!/win/a.dll\t{dll}\n"
        )
    );
    let mut expected = vec![(helper, pool.helper.clone()), (dll, pool.dll.clone()), (exe, pool.exe.clone())];
    expected.sort();
    assert_eq!(entries(&pool.dir.path().join("candidates.zip")), expected);
}

/// A Windows file of a framework is no candidate, and a Mach-O binary of a framework is one.
#[test]
fn the_windows_files_of_a_framework_are_no_candidates() {
    let pool = Pool::new();
    let framework = pool.dir.path().join("pool/tree/Python.framework");
    write(&framework.join("lib/t64.exe"), &pool.exe);
    write(&framework.join("lib/tool.dll"), &pool.dll);
    write(&framework.join("Python"), &pool.helper);
    pool.select().assert_success();

    let index = fs::read_to_string(pool.dir.path().join("candidates.tsv")).unwrap();
    let selected: Vec<&str> = index
        .lines()
        .filter_map(|line| line.split_once('\t'))
        .map(|(path, _)| path)
        .filter(|path| path.contains(".framework/"))
        .collect();
    assert_eq!(selected, ["p/helpers/Python.framework/Python"]);
}

/// The signing of the candidates signs each one, and the check accepts the signed overlay with its list.
#[cfg(unix)]
#[test]
fn the_overlay_of_the_candidates_holds_each_signed_candidate() {
    let pool = Pool::new();
    pool.select().assert_success();
    let dir = pool.dir.path();
    fs::write(dir.join("entitlements.xml"), "<plist/>\n").unwrap();
    fs::write(dir.join("options.txt"), options_text(&dir.join("entitlements.xml"))).unwrap();
    fs::write(
        dir.join("credentials"),
        "SERVICE_ACCOUNT_NAME=intellij\nSERVICE_ACCOUNT_TOKEN=token\n",
    )
    .unwrap();
    fake_client(dir, false);
    testkit::run_tool(
        run,
        &[
            format!("--candidates={}", pool.dir.join("candidates.zip")),
            format!("--overlay={}", pool.dir.join("signed.zip")),
            format!("--sign-client={}", pool.dir.join("codesign-client")),
            format!("--sign-options={}", pool.dir.join("options.txt")),
            format!("--sign-credentials={}", pool.dir.join("credentials")),
            format!("--signed-files={}", pool.dir.join("signed.txt")),
        ],
    )
    .assert_success();

    let candidates = entries(&dir.join("candidates.zip"));
    let signed = entries(&dir.join("signed.zip"));
    let expected: Vec<(String, Vec<u8>)> = candidates
        .iter()
        .map(|(name, data)| {
            let mut data = data.clone();
            data.extend(b" signed");
            (name.clone(), data)
        })
        .collect();
    assert_eq!(signed, expected);
    let names: String = candidates.iter().map(|(name, _)| format!("{name}\n")).collect();
    assert_eq!(fs::read_to_string(dir.join("signed.txt")).unwrap(), names);
}

#[test]
fn the_pool_options_are_checked() {
    let pool = Pool::new();
    testkit::run_tool(
        run,
        &[
            format!("--pool={}", pool.dir.join("pool/pool.context-plugins.txt")),
            format!("--candidates={}", pool.dir.join("candidates.zip")),
        ],
    )
    .assert_error("--candidate-index");
    testkit::run_tool(
        run,
        &[
            format!("--pool={}", pool.dir.join("pool/pool.context-plugins.txt")),
            format!("--candidates={}", pool.dir.join("same")),
            format!("--candidate-index={}", pool.dir.join("same")),
        ],
    )
    .assert_error("named twice");
    testkit::run_tool(
        run,
        &[
            format!("--library={}", pool.dir.join("pool/p/lib/x.jar")),
            format!("--candidates={}", pool.dir.join("candidates.zip")),
            format!("--overlay={}", pool.dir.join("signed.zip")),
        ],
    )
    .assert_error("--overlay needs one input");
}

#[test]
fn a_tree_line_must_end_both_parts_with_a_slash() {
    let pool = Pool::new();
    fs::write(pool.dir.path().join("pool/pool.context-plugins.txt"), "p/helpers/\ttree\n").unwrap();
    pool.select().assert_error("a tree line ends both");
}
