// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use testkit::testdata;

use crate::spec::parse;
use crate::tree_files;

/// A spec over `package.rpm` of `testdata`, which gives `usr/share/doc/README` with `hello`.
fn spec(files: &str, patches: &str) -> crate::spec::Spec {
    parse(
        format!(
            r#"{{
  "packagesUrl": "https://example.com/centos-{{arch}}/{{file}}",
  "packages": [{{"name": "package", "arch": "noarch", "files": {files}}}],
  "patches": {patches},
  "loadOrder": {{"directory": "lib", "excludeExtensions": ["hmac"], "file": "lib-load-order", "limitedFile": "lib-load-order-limited", "limited": []}}
}}"#
        )
        .as_bytes(),
    )
    .unwrap()
}

fn read(name: &str) -> anyhow::Result<Vec<u8>> {
    assert_eq!(name, "package.noarch.rpm");
    Ok(std::fs::read(testdata("package.rpm"))?)
}

#[test]
fn a_package_gives_its_files_at_each_target() {
    let spec = spec(
        r#"[{"source": "usr/share/doc/README", "targets": ["doc/README", "doc/copy"]}]"#,
        "[]",
    );
    let files = tree_files(&spec, "x86_64", read).unwrap();
    assert_eq!(files["doc/README"], b"hello\n");
    assert_eq!(files["doc/copy"], b"hello\n");
    assert_eq!(files["lib-load-order"], b"");
    assert_eq!(files["lib-load-order-limited"], b"");
}

#[test]
fn a_directory_source_keeps_the_paths_below_it() {
    let spec = spec(r#"[{"source": "usr/share/", "targets": ["share"]}]"#, "[]");
    let files = tree_files(&spec, "aarch64", read).unwrap();
    assert_eq!(files["share/doc/README"], b"hello\n");
    let excluded = parse(
        br#"{"packagesUrl": "u", "packages": [{"name": "package", "arch": "noarch", "files": [{"source": "usr/share/", "targets": ["share"], "excludes": ["usr/share/doc/README"]}]}],
             "loadOrder": {"directory": "lib", "file": "a", "limitedFile": "b", "limited": []}}"#,
    )
    .unwrap();
    assert_eq!(
        tree_files(&excluded, "aarch64", read).unwrap_err().root_cause().to_string(),
        "Archive miss entry(ies): usr/share/"
    );
}

#[test]
fn a_patch_replaces_the_first_occurrence_of_each_text() {
    let spec = spec(
        r#"[{"source": "usr/share/doc/README", "targets": ["README"]}]"#,
        r#"[{"file": "README", "replacements": [{"from": "l", "to": "L"}, {"from": "o", "to": ""}]}]"#,
    );
    assert_eq!(tree_files(&spec, "x86_64", read).unwrap()["README"], b"heLl\n");
    let missing = parse(
        br#"{"packagesUrl": "u", "packages": [{"name": "package", "arch": "noarch", "files": [{"source": "usr/share/doc/README", "targets": ["README"]}]}],
             "patches": [{"file": "README", "replacements": [{"from": "absent", "to": ""}]}],
             "loadOrder": {"directory": "lib", "file": "a", "limitedFile": "b", "limited": []}}"#,
    )
    .unwrap();
    assert_eq!(
        tree_files(&missing, "x86_64", read).unwrap_err().to_string(),
        "Unable to find search string in README: absent"
    );
}

#[test]
fn a_missing_source_fails() {
    let spec = spec(r#"[{"source": "usr/lib64/libz.so.1", "targets": ["lib/libz.so.1"]}]"#, "[]");
    assert_eq!(
        tree_files(&spec, "x86_64", read).unwrap_err().root_cause().to_string(),
        "Archive miss entry(ies): usr/lib64/libz.so.1"
    );
}
