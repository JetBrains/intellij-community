// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use super::{MAX_LINES, excess_lines, is_test_file};
use std::path::Path;

#[test]
fn a_tests_file_and_each_file_under_a_tests_directory_are_test_files() {
    assert!(is_test_file(Path::new("crates/a/src/model/tests.rs")));
    assert!(is_test_file(Path::new("crates/a/src/model/tests/topic.rs")));
    assert!(is_test_file(Path::new("crates/a/src/model/tests/support/part.rs")));
    assert!(is_test_file(Path::new("crates/a/tests/cli.rs")));
    assert!(is_test_file(Path::new("crates/a/tests/cli/main.rs")));
}

#[test]
fn a_source_file_and_a_file_of_another_language_are_not_test_files() {
    assert!(!is_test_file(Path::new("crates/a/src/model.rs")));
    assert!(!is_test_file(Path::new("crates/a/src/tests_of_model.rs")));
    assert!(!is_test_file(Path::new("src/tests/Model.kt")));
    assert!(!is_test_file(Path::new("crates/a/tests/data.json")));
}

#[test]
fn a_file_of_the_limit_passes_and_one_line_more_fails() {
    let at_limit = "line\n".repeat(MAX_LINES);
    assert_eq!(excess_lines(&at_limit), None);
    let over = at_limit + "line";
    assert_eq!(excess_lines(&over), Some(MAX_LINES + 1));
}
