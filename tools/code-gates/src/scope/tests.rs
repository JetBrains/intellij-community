// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use super::{Scope, glob, normalize};
use crate::facts::Facts;
use std::fs;
use std::path::{Path, PathBuf};

#[test]
fn a_glob_matches_the_paths_that_a_pattern_excludes() {
    let cases = [
        ("**/node_modules/**", "a/node_modules/x.ts", true),
        ("**/node_modules/**", "node_modules/x.ts", true),
        ("**/node_modules/**", "a/node_modulesx/y.ts", false),
        ("**/*Icons.java", "a/b/AirIcons.java", true),
        ("**/*Icons.java", "a/b/Icons.kt", false),
        (
            "plugins/air/junie/server/api/src/**/rpc/**",
            "plugins/air/junie/server/api/src/x/rpc/A.kt",
            true,
        ),
        (
            "plugins/air/junie/server/api/src/**/rpc/**",
            "other/junie/server/api/src/rpc/A.kt",
            false,
        ),
        ("docs/?.md", "docs/a.md", true),
    ];
    for (pattern, path, matches) in cases {
        assert_eq!(glob(pattern).expect("a glob").is_match(path), matches, "{pattern} against {path}");
    }
}

#[test]
fn normalize_applies_each_parent_step() {
    assert_eq!(
        normalize(Path::new("/r/_main/build/rust-tools/./../../tools/bt")),
        PathBuf::from("/r/_main/tools/bt")
    );
}

fn facts(json: &str) -> Facts {
    Facts::parse(json).expect("facts")
}

#[test]
fn the_arguments_name_each_directory_each_pattern_and_the_glob_of_each_language() {
    let scope = Scope::of(
        Path::new("/c/build/rust-tools"),
        &facts(r#"{"duplicateScopes": ["../../tools/bt", ".", "!**/testdata/**"], "duplicateLanguages": ["rust"]}"#),
    )
    .expect("a scope");
    assert_eq!(
        scope.args(),
        [
            "--scope",
            "/c/tools/bt/",
            "--scope",
            "/c/build/rust-tools/",
            "--scope",
            "!**/testdata/**",
            "--scope",
            "*.rs",
            "--lang",
            "rust"
        ]
    );
    assert_eq!(scope.closure(Path::new("/c")), "tools/bt/,build/rust-tools/");
}

#[test]
fn an_unknown_language_or_a_scope_without_a_directory_fails() {
    let error = Scope::of(Path::new("/c/a"), &facts(r#"{"duplicateLanguages": ["cobol"]}"#)).expect_err("an unknown language");
    assert_eq!(error.to_string(), "the runner knows no extensions of the language cobol");
    let error = Scope::of(Path::new("/c/a"), &facts(r#"{"duplicateScopes": ["!**/gen/**"]}"#)).expect_err("no directory");
    assert_eq!(error.to_string(), "the duplicateScopes of /c/a name no directory");
}

/// A checkout without an index has only untracked files, so the fixture needs no `git`. The scope directory is below
/// the root of the checkout.
#[test]
fn the_files_have_a_language_and_no_ignored_hidden_skipped_or_excluded_part() {
    let dir = tempfile::tempdir().expect("a directory");
    let checkout = dir.path();
    fs::create_dir(checkout.join(".git")).expect("a git directory");
    fs::write(checkout.join(".git/HEAD"), "ref: refs/heads/main\n").expect("a HEAD file");
    for (file, text) in [
        ("tool/src/a.rs", "fn x() {}"),
        ("tool/src/b.kt", "fun x() {}"),
        ("tool/generated/c.rs", "fn x() {}"),
        ("tool/.gitignore", "generated/\n"),
        ("tool/.hidden/d.rs", "fn x() {}"),
        ("tool/node_modules/e.rs", "fn x() {}"),
        ("tool/src/gen/f.rs", "fn x() {}"),
        ("other/g.rs", "fn x() {}"),
    ] {
        let path = checkout.join(file);
        fs::create_dir_all(path.parent().expect("a parent")).expect("a directory");
        fs::write(path, text).expect("a file");
    }
    let root = checkout.join("tool");
    let scope = Scope::of(
        &root,
        &facts(r#"{"duplicateScopes": [".", "!**/gen/**"], "duplicateLanguages": ["rust"]}"#),
    )
    .expect("a scope");
    assert_eq!(scope.files(checkout).expect("the files"), [root.join("src/a.rs")]);
}
