// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use super::{Scope, normalize};
use crate::facts::Facts;
use std::path::{Path, PathBuf};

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
