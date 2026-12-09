// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::ffi::OsString;

use tar::EntryType;
use testkit::{TempDir, read_text, require_absent, write_file};

use crate::extract::tests::write_tarball;
use crate::{relative_directory, run};

fn run_with(args: &[String]) -> (u8, String) {
    let mut errors = Vec::new();
    let code = run(args.iter().map(OsString::from), &mut errors);
    (code, String::from_utf8(errors).unwrap())
}

#[test]
fn each_package_of_the_manifest_goes_into_its_directory() {
    let temp = TempDir::new();
    let first = temp.path().join("first.tgz");
    let second = temp.path().join("second.tgz");
    write_tarball(
        &first,
        &[
            ("package/index.js", EntryType::Regular, "first"),
            ("package/README.md", EntryType::Regular, ""),
        ],
    );
    write_tarball(&second, &[("package/index.js", EntryType::Regular, "second")]);
    let manifest = temp.path().join("manifest.json");
    let manifest_text = serde_json::json!({
        "packages": [
            {"directory": ".aspect_rules_js/a@1.0.0/node_modules/a", "tarball": first, "exclude": ["*.md"]},
            {"directory": ".aspect_rules_js/@s+b@2.0.0/node_modules/@s/b", "tarball": second, "exclude": []},
        ]
    });
    write_file(&manifest, manifest_text.to_string());
    let output = temp.path().join("node_modules");

    let (code, errors) = run_with(&[
        format!("--manifest={}", manifest.display()),
        format!("--output={}", output.display()),
    ]);

    assert_eq!((code, errors.as_str()), (0, ""));
    let first_directory = output.join(".aspect_rules_js").join("a@1.0.0").join("node_modules").join("a");
    assert_eq!(read_text(first_directory.join("index.js")), "first");
    require_absent(first_directory.join("README.md"));
    let second_directory = output
        .join(".aspect_rules_js")
        .join("@s+b@2.0.0")
        .join("node_modules")
        .join("@s")
        .join("b");
    assert_eq!(read_text(second_directory.join("index.js")), "second");
}

#[test]
fn an_unknown_field_of_the_manifest_is_refused() {
    let temp = TempDir::new();
    let manifest = temp.path().join("manifest.json");
    write_file(&manifest, r#"{"packages": [], "links": []}"#);
    let (code, errors) = run_with(&[
        format!("--manifest={}", manifest.display()),
        format!("--output={}", temp.path().display()),
    ]);
    assert_eq!(code, 1);
    assert!(errors.starts_with("ERROR: cannot parse "), "{errors}");
    assert!(errors.contains("unknown field `links`"), "{errors}");
}

#[test]
fn a_directory_outside_the_output_is_refused() {
    for text in ["", "/a", "a/../b", "a//b", "./a", "a\\b", "c:a"] {
        let error = relative_directory(text).unwrap_err();
        assert_eq!(
            format!("{error:#}"),
            format!("the directory must be a relative slash path without `.`, `..`, `\\` or `:`, but got \"{text}\""),
        );
    }
}
